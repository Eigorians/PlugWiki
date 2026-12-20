package com.eastcompany.eastsub.plugWiki.core

import org.slf4j.Logger
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * リソースパック 1 つ（zip）。**読むだけで、書き込まない**（元のリソースパックには手を付けない）。
 * 読むたびに開いて閉じる（開いたままにすると、Windows ではサーバー側で zip を差し替えられなくなるため）。
 */
internal class PackSource(val path: Path) {
    /** 表示用の名前 */
    val name: String get() = path.name

    /** パックの中のファイルを読む（`assets/casino/items/chip.json` など）。無ければ null */
    fun read(rel: String): ByteArray? = ZipFile(path.toFile()).use { z ->
        val e = z.getEntry(rel) ?: return null
        z.getInputStream(e).use { it.readBytes() }
    }

    /** 指定の形に合うファイルを、zip を 1 回開くだけでまとめて読む（パスと中身） */
    fun readAll(match: (String) -> Boolean): List<Pair<String, ByteArray>> = ZipFile(path.toFile()).use { z ->
        z.entries().asSequence().filter { !it.isDirectory && match(it.name) }
            .map { e -> e.name to z.getInputStream(e).use { it.readBytes() } }.toList()
    }

    /** `assets/` の下のファイルの一覧（相対パス） */
    fun list(): List<String> = ZipFile(path.toFile()).use { z ->
        z.entries().asSequence().filter { !it.isDirectory && it.name.startsWith("assets/") }.map { it.name }.toList()
    }

    /** 中身が変わったかを見分けるための値（大きさと更新日時から作る。中身は読まない） */
    fun fingerprint(): String = "zip:${path}:${Files.size(path)}:${path.getLastModifiedTime().toMillis()}"

    companion object {
        /**
         * 指定のフォルダの中の `.zip` を名前順に探す（指定が zip そのものなら、それ 1 つ）。
         * 展開したフォルダや、下のフォルダの中は読まない。シンボリックリンクはたどる。
         */
        fun scan(dir: Path): List<PackSource> {
            if (dir.isRegularFile() && dir.extension.equals("zip", true)) return listOf(PackSource(dir))
            if (!dir.isDirectory()) return emptyList()
            return dir.listDirectoryEntries().filter { it.isRegularFile() && it.extension.equals("zip", true) }
                .sortedBy { it.name.lowercase() }.map(::PackSource)
        }
    }
}

/**
 * リソースパックのアイテム（`assets/<名前空間>/items/<ID>.json`）を絵文字にする。
 *
 * - 絵文字の名前は `<名前空間>.<ID>`（`casino:chips/red` → `:casino.chips.red:`）。minecraft の名前空間は、ゲームの絵文字のまま（パックで変えない）
 * - 見た目を `custom_model_data` の文字（`strings`）で分けているアイテムは、分けた先ごとにも絵文字を作る:
 *   `<名前空間>.<ID>.<when の文字>`（`minecraft:name_tag` の `app_chat` → `:minecraft.name_tag.app_chat:`）。
 *   ゲームのアイテムを上書きしたもの（minecraft の名前空間）でも、分けた先の分は作る
 * - 起動時は別のスレッドで、名前の一覧を作ってから全部の絵を用意する（保存した絵があれば描かない）。終わったら [onReady] を呼ぶ
 * - 絵は描いたら `cacheDir` に保存し、次からはそれを使う
 * - 保存場所はパックの中身から作った値ごとに分けるので、パックが変わったら描き直す（古い絵は消す）
 * - 読むのは zip だけ。同じアイテムが複数のパックにあるときは、先に見つかったパック（設定の上のフォルダ、フォルダの中は名前順）を使う
 */
class ResourcePackEmoji(
    private val dirs: List<Path>,
    cacheDir: Path,
    private val log: Logger,
    /** ゲームの画像やモデル（親モデル `block/block` など）を探す */
    private val vanilla: () -> McTextures? = { null },
    /** 名前の一覧と絵の用意が済んだとき（別のスレッドから呼ぶ） */
    private val onReady: (ResourcePackEmoji) -> Unit = {},
) {
    private val cacheRoot: Path = cacheDir.toAbsolutePath().normalize()

    /** [case] は custom_model_data の文字で分けた先（無ければアイテムのふだんの見た目） */
    private class Entry(val pack: PackSource, val namespace: String, val id: String, val case: String? = null)

    @Volatile
    private var packs: List<PackSource> = emptyList()

    @Volatile
    private var index: Map<String, Entry> = emptyMap()

    @Volatile
    private var cacheKey: String = ""

    private var thread: Thread? = null
    private val renderLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    /** 描けなかったアイテム（絵文字にしない） */
    private val failed: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    val isReady: Boolean get() = cacheKey.isNotEmpty()
    val packCount: Int get() = packs.size

    /** 読んだリソースパックの名前（zip やフォルダの名前） */
    fun packNames(): List<String> = packs.map { it.name }

    /** 使える絵文字か（描けなかったものは文字のまま出す） */
    fun has(name: String): Boolean = name in index && name !in failed
    fun names(): List<String> = index.keys.filter { it !in failed }.sorted()
    fun failedNames(): List<String> = failed.sorted()

    /** 起動時: 別のスレッドで名前の一覧だけ作る（Web サーバーの起動を待たせない） */
    fun start() {
        if (dirs.isEmpty()) return
        thread = Thread({
            try {
                scan()
                // 親モデルやゲームの画像を使うので、ゲームの画像の取得（初回だけ）が済むまで待つ（最大 10 分）
                vanilla()?.let { v -> repeat(1200) { if (!v.isReady) Thread.sleep(500) } }
                prepareAll()
                if (!Thread.currentThread().isInterrupted) onReady(this)
            } catch (e: InterruptedException) {
                // 止められた
            } catch (e: Exception) {
                log.warn("リソースパックを読めませんでした", e)
            }
        }, "PlugWiki-ResourcePacks").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    fun stop() {
        thread?.interrupt()
        thread = null
    }

    internal fun scan() {
        val found = dirs.flatMap { d ->
            // 読む場所のフォルダが無ければ作る（zip を入れる場所。中のリソースパックには書き込まない）
            if (!d.exists() && !d.extension.equals("zip", true)) {
                runCatching { Files.createDirectories(d) }.onFailure { log.warn("フォルダを作れませんでした: {}", d, it) }
            }
            runCatching { PackSource.scan(d) }.getOrElse { log.warn("リソースパックのフォルダを読めませんでした: {}", d, it); emptyList() }
        }
        val map = LinkedHashMap<String, Entry>()
        // 分けた先の絵文字は、本物のアイテムの名前とぶつかったら本物を優先するので、後で足す
        val cases = LinkedHashMap<String, Entry>()
        val prints = ArrayList<String>()
        for (pack in found) {
            try {
                prints += pack.fingerprint()
                for ((rel, bytes) in pack.readAll { ITEM.matches(it) }) {
                    val (ns, id) = ITEM.matchEntire(rel)!!.destructured
                    val base = "$ns.${id.replace('/', '.')}"
                    if (ns != "minecraft" && EmojiName.matches(base)) map.putIfAbsent(base, Entry(pack, ns, id))
                    val whens = runCatching { ItemModelRenderer.customModelDataCases(bytes) }.getOrDefault(emptyList())
                    for (w in whens) {
                        val name = "$base.$w"
                        if (EmojiName.matches(name)) cases.putIfAbsent(name, Entry(pack, ns, id, w))
                    }
                }
            } catch (e: Exception) {
                log.warn("リソースパックを読めませんでした: {}", pack.path, e)
            }
        }
        cases.forEach { (k, v) -> map.putIfAbsent(k, v) }
        packs = found
        failed.clear()
        index = map
        cacheKey = sha("v${ItemModelRenderer.VERSION}|" + prints.joinToString("|"))
        cleanOldCaches()
        log.info("リソースパック {} 個から、絵文字を {} 個使えます", found.size, map.size)
    }

    /** 全部の絵を用意する（保存した絵があるものは描かない。描けないものを見つけておく） */
    internal fun prepareAll() {
        val started = System.nanoTime()
        var drawn = 0
        for (name in index.keys) {
            if (Thread.currentThread().isInterrupted) return
            val before = renderedFile(name)?.exists() == true
            if (file(name) != null && !before) drawn++
        }
        if (drawn > 0) log.info("リソースパックの絵文字を {} 個描きました（{} ms）", drawn, (System.nanoTime() - started) / 1_000_000)
        if (failed.isNotEmpty()) log.info("リソースパックのアイテムのうち {} 個は描けませんでした（文字のまま表示します）", failed.size)
    }

    private fun renderedFile(name: String): Path? =
        if (cacheKey.isEmpty()) null else cacheRoot.resolve("$cacheKey-${vanilla()?.resolvedVersion ?: "none"}").resolve("$name.png")

    /**
     * 絵文字の画像（png）。初めてなら描いて保存する。描けなければ null。
     * 保存先は、パックの中身とゲームの版ごとに分ける。
     */
    fun file(name: String): Path? {
        val entry = index[name] ?: return null
        val dir = cacheRoot.resolve("$cacheKey-${vanilla()?.resolvedVersion ?: "none"}")
        val target = dir.resolve("$name.png")
        if (target.exists()) return target
        val miss = dir.resolve("$name.none")
        if (miss.exists()) { failed += name; return null }
        synchronized(renderLocks.computeIfAbsent(name) { Any() }) {
            if (target.exists()) return target
            val img = try {
                ItemModelRenderer(Lookup()).render(entry.namespace, entry.id, entry.case)
            } catch (e: Exception) {
                log.debug("リソースパックのアイテムを描けませんでした: {}", name, e)
                null
            }
            Files.createDirectories(dir)
            if (img == null) {
                Files.writeString(miss, "") // 描けなかったことも覚えておく（毎回やり直さない）
                failed += name
                return null
            }
            val tmp = Files.createTempFile(dir, ".emoji-", ".png")
            try {
                javax.imageio.ImageIO.write(img, "png", tmp.toFile())
                Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } finally {
                Files.deleteIfExists(tmp)
            }
            return target
        }
    }

    /** パックが変わって使わなくなった絵を消す（自分の保存場所だけ。リソースパックには触らない） */
    private fun cleanOldCaches() {
        if (!cacheRoot.isDirectory()) return
        cacheRoot.listDirectoryEntries().filter { it.isDirectory() && !it.name.startsWith(cacheKey) }.forEach { old ->
            runCatching { Files.walk(old).use { s -> s.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) } }
        }
    }

    /** モデルや画像を、パック（上から順）→ ゲーム本体の順に探す */
    private inner class Lookup : ItemModelRenderer.Assets {
        private val packs = this@ResourcePackEmoji.packs
        private val cache = HashMap<String, ByteArray?>()

        private fun fromPacks(rel: String): ByteArray? = cache.getOrPut(rel) {
            packs.firstNotNullOfOrNull { runCatching { it.read(rel) }.getOrNull() }
        }

        override fun itemDefinition(ns: String, id: String): ByteArray? = fromPacks("assets/$ns/items/$id.json")

        override fun model(ns: String, path: String): ByteArray? =
            fromPacks("assets/$ns/models/$path.json")
                ?: if (ns == "minecraft") vanilla()?.vanillaFile("models/$path.json")?.let(Files::readAllBytes) else null

        override fun texture(ns: String, path: String): ByteArray? =
            fromPacks("assets/$ns/textures/$path.png")
                ?: if (ns == "minecraft") vanilla()?.vanillaFile("$path.png")?.let(Files::readAllBytes) else null
    }

    companion object {
        private val ITEM = Regex("""assets/([a-z0-9_.\-]+)/items/([a-z0-9_.\-/]+)\.json""")

        /** 絵文字の名前（`:名前:` の中）に使える形 */
        val EmojiName = Regex("""[a-z0-9_\-]+(?:\.[a-z0-9_\-]+)+""")

        private fun sha(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
            .take(8).joinToString("") { "%02x".format(it) }
    }
}

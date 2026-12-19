package com.eastcompany.eastsub.plugWiki.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * 画像の一時置き場。ゲーム内で `/plugwiki image <名前> <URL>` を実行すると、サーバーがその URL から画像を取って
 * `<置き場>/<プレイヤー>/<名前>.png` に置く。編集画面ではここから画像を選んで貼り、下書きを反映（apply）したときに、
 * 使った画像だけを本保存する。
 *
 * 画像を入れられるのはマイクラにログインした人だけなので、だれが入れたかが残り、荒らしや画像置き場としての悪用を防げる。
 * 一定時間たった画像は消える。
 */
class ImageInbox(
    dir: Path,
    private val maxBytes: Long,
    private val ttl: Duration = Duration.ofHours(24),
    private val maxTotal: Int = 200,
    private val maxPerPlayer: Int = 20,
) {
    val dir: Path = dir.toAbsolutePath().normalize()
    private val indexFile = this.dir.resolve("index.json")
    private val lock = Any()
    private val entries: MutableList<Entry> = load()

    /**
     * @property player 入れたプレイヤー（フォルダ名）
     * @property name 入れた人が付けた名前。本保存のファイル名にも使う
     */
    data class Entry(val player: String, val name: String, val ext: String, val at: Instant, val source: String, val until: Instant) {
        /** 編集画面に貼った画像（許可のある人にしか見せない） */
        val pasted: Boolean get() = source == PASTED

        /** 置き場の中の相対パス（`Steve/ボール.png`） */
        val key: String get() = "$player/$name.$ext"
        val fileName: String get() = "$name.$ext"
        val url: String get() = PREFIX + PagePaths.encodePath(key)
    }

    val ttlHours: Long get() = ttl.toHours()

    fun list(now: Instant = Instant.now()): List<Entry> = synchronized(lock) {
        expire(now)
        entries.sortedByDescending { it.at }
    }

    /** @param key `Steve/ボール.png`（URL の `/inbox/` より後ろをデコードしたもの） */
    fun get(key: String, now: Instant = Instant.now()): Entry? = synchronized(lock) {
        expire(now)
        entries.firstOrNull { it.key == key }
    }

    fun read(e: Entry): ByteArray? = fileOf(e).takeIf { it.exists() }?.let(Files::readAllBytes)

    /**
     * 画像を置く。同じ人が同じ名前で入れたら置き換える。
     * @throws IllegalArgumentException 名前が不正・画像でない・大きすぎる・置き場がいっぱいのとき（メッセージは利用者向け）
     */
    fun add(data: ByteArray, player: String, name: String, source: String, now: Instant = Instant.now(), life: Duration = ttl): Entry {
        val folder = cleanPlayer(player)
        val clean = cleanName(name) ?: throw IllegalArgumentException("名前に使える文字がありません: $name")
        require(data.size <= maxBytes) { "画像が大きすぎます（上限 ${maxBytes / 1024 / 1024} MB）" }
        val type = FileStore.ImageType.entries.firstOrNull { it.matches(data) }
            ?: throw IllegalArgumentException("画像ではありません（png / jpg / gif / webp だけ）")
        synchronized(lock) {
            expire(now)
            entries.filter { it.player == folder && it.name == clean }.forEach(::remove)
            require(entries.count { it.player == folder } < maxPerPlayer) {
                "一時置き場の画像が多すぎます（1 人 $maxPerPlayer 枚まで。使わなかった画像はしばらくすると消えます）"
            }
            // 全体の上限を超えたら、古いものから消す
            while (entries.size >= maxTotal) remove(entries.minBy { it.at })
            val e = Entry(folder, clean, type.extensions.first(), now, source, now.plus(life))
            val file = fileOf(e)
            file.parent.createDirectories()
            Files.write(file, data)
            entries += e
            save()
            return e
        }
    }

    /** 下書きで使っている画像は、下書きが消えるまで残す（短くはしない） */
    fun extend(keys: Collection<String>, until: Instant) = synchronized(lock) {
        var changed = false
        entries.replaceAll { e -> if (e.key in keys && e.until < until) e.copy(until = until).also { changed = true } else e }
        if (changed) save()
    }

    /** 本保存した画像を置き場から消す */
    fun delete(e: Entry) = synchronized(lock) {
        remove(e)
        save()
    }

    private fun fileOf(e: Entry): Path = dir.resolve(e.player).resolve(e.fileName)

    private fun remove(e: Entry) {
        entries.remove(e)
        Files.deleteIfExists(fileOf(e))
        runCatching { Files.deleteIfExists(dir.resolve(e.player)) } // 空になったフォルダだけ消える
    }

    private fun expire(now: Instant) {
        val old = entries.filter { it.until <= now }
        if (old.isEmpty()) return
        old.forEach(::remove)
        save()
    }

    private fun load(): MutableList<Entry> {
        if (!indexFile.exists()) return mutableListOf()
        return runCatching {
            Json.parseToJsonElement(indexFile.readText()).jsonArray.map {
                val o = it.jsonObject
                Entry(
                    o["player"]!!.jsonPrimitive.content, o["name"]!!.jsonPrimitive.content, o["ext"]!!.jsonPrimitive.content,
                    Instant.parse(o["at"]!!.jsonPrimitive.content), o["source"]?.jsonPrimitive?.content.orEmpty(),
                    o["until"]?.jsonPrimitive?.content?.let(Instant::parse) ?: Instant.parse(o["at"]!!.jsonPrimitive.content).plus(ttl),
                )
            }.filter { fileOf(it).exists() }.toMutableList()
        }.getOrElse { mutableListOf() }
    }

    private fun save() {
        dir.createDirectories()
        val json = buildJsonArray {
            entries.forEach { e ->
                addJsonObject {
                    put("player", e.player); put("name", e.name); put("ext", e.ext)
                    put("at", e.at.toString()); put("source", e.source); put("until", e.until.toString())
                }
            }
        }
        val tmp = Files.createTempFile(dir, ".index-", ".tmp")
        try {
            tmp.writeText(json.toString())
            Files.move(tmp, indexFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    companion object {
        /** 一時置き場の画像の URL（編集画面とプレビューで使う。apply すると /files/ に置き換わる） */
        const val PREFIX = "/inbox/"

        /** 編集画面に貼った画像の source */
        const val PASTED = "paste"

        private val BAD = Regex("""[\\/:*?"<>|#%&{}\[\]()!^~`'.\s\u0000-\u001f]+""")

        /** 画像の名前。ファイル名に使えない文字は _ にする（日本語は使える）。空になったら null */
        fun cleanName(raw: String?): String? = raw
            ?.replace(BAD, "_")
            ?.trim('_', '-')
            ?.take(40)
            ?.takeIf { it.isNotEmpty() }

        /** プレイヤーのフォルダ名（マイクラの名前は英数字と _ だけだが、念のため同じように整える） */
        fun cleanPlayer(raw: String): String = cleanName(raw) ?: "不明"

        /** 本文の中の一時画像の参照（`/inbox/Steve/%E3%83%9C.png`）。グループ 1 がエンコードされたままのキー */
        val REFERENCE = Regex("""/inbox/([^\s()"'<>]+?\.(?:png|jpg|gif|webp))""")
    }
}

/**
 * URL から画像を取ってくる。サーバー内部（localhost や LAN）への問い合わせに使われないよう、
 * https だけ・公開アドレスだけを受け付け、転送（リダイレクト）も 1 回ずつ確かめる。
 */
class ImageFetcher(private val maxBytes: Long, private val allowPrivate: Boolean = false) {
    private val http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    /** @throws IllegalArgumentException 取れなかったとき（メッセージは利用者向け） */
    fun fetch(url: String): ByteArray {
        var uri = runCatching { URI(url.trim()) }.getOrNull() ?: throw IllegalArgumentException("URL が正しくありません")
        repeat(MAX_REDIRECTS + 1) {
            check(uri)
            val req = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(20))
                .header("User-Agent", "PlugWiki/1.0 (image import)")
                .header("Accept", "image/png,image/jpeg,image/gif,image/webp")
                .GET().build()
            val res = try {
                http.send(req, HttpResponse.BodyHandlers.ofInputStream())
            } catch (e: Exception) {
                throw IllegalArgumentException("画像を取得できませんでした: ${e.javaClass.simpleName}")
            }
            when (res.statusCode()) {
                in 300..399 -> {
                    res.body().close()
                    val location = res.headers().firstValue("Location").orElse(null)
                        ?: throw IllegalArgumentException("転送先が分かりません")
                    uri = uri.resolve(location)
                }
                200 -> return res.body().use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        require(out.size() <= maxBytes) { "画像が大きすぎます（上限 ${maxBytes / 1024 / 1024} MB）" }
                    }
                    out.toByteArray()
                }
                else -> {
                    res.body().close()
                    throw IllegalArgumentException("画像を取得できませんでした（HTTP ${res.statusCode()}）")
                }
            }
        }
        throw IllegalArgumentException("転送が多すぎます")
    }

    private fun check(uri: URI) {
        require(uri.scheme.equals("https", true) || (allowPrivate && uri.scheme.equals("http", true))) {
            "https の URL だけ使えます（例: https://i.imgur.com/xxxx.png）"
        }
        val host = uri.host ?: throw IllegalArgumentException("URL が正しくありません")
        if (allowPrivate) return
        val addresses = runCatching { InetAddress.getAllByName(host) }.getOrNull()
            ?: throw IllegalArgumentException("$host が見つかりません")
        require(addresses.none(::isPrivate)) { "サーバー内部や LAN のアドレスからは取得できません" }
    }

    companion object {
        private const val MAX_REDIRECTS = 3

        /** localhost・LAN・リンクローカルなど、外から見えないアドレス */
        fun isPrivate(a: InetAddress): Boolean = a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress ||
            a.isSiteLocalAddress || a.isMulticastAddress ||
            (a is Inet6Address && (a.address[0].toInt() and 0xFE) == 0xFC) || // fc00::/7（ユニークローカル）
            (a is Inet4Address && (a.address[0].toInt() and 0xFF) == 100 && (a.address[1].toInt() and 0xC0) == 64) // 100.64.0.0/10
    }
}

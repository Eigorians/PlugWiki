package com.eastcompany.eastsub.plugWiki.paper

import com.eastcompany.eastsub.plugWiki.core.PagePaths
import com.eastcompany.eastsub.plugWiki.core.RecipeList
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Keyed
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.server.ServerLoadEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.RecipeChoice
import org.bukkit.inventory.ShapedRecipe
import org.bukkit.inventory.ShapelessRecipe

/**
 * プラグインが足した作業台のレシピ（名前空間が minecraft 以外）を、Wiki の「レシピ一覧」（recipes）に載せる。
 * 全プラグインの読み込みが終わったとき（ServerLoadEvent）と、その後は 5 分ごとに見て、変わっていれば送り直す。
 */
class RecipePublisher(private val plugin: PlugWikiPaper) : Listener {
    @Volatile
    private var last: String? = null

    fun start() {
        plugin.server.pluginManager.registerEvents(this, plugin)
        plugin.server.scheduler.runTaskTimer(plugin, Runnable { publish() }, 20L * 60 * 5, 20L * 60 * 5)
    }

    @EventHandler
    fun onServerLoad(e: ServerLoadEvent) = publish()

    /** レシピはメインスレッドで読み、送るのは裏で（中継モードではネットワーク越し） */
    fun publish() {
        val md = try {
            RecipeList.page(collect())
        } catch (e: Exception) {
            plugin.slF4JLogger.warn("レシピを読めませんでした", e)
            return
        }
        if (md == last) return
        last = md
        plugin.server.scheduler.runTaskAsynchronously(plugin, Runnable {
            try {
                // 同じ中身でも送る（Wiki はこのサーバーが書いたと覚え、優先度を比べる。中身が同じなら書き込みはしない）
                plugin.wiki.putPage(PagePaths.RECIPES, md)
            } catch (e: Exception) {
                last = null
                plugin.slF4JLogger.warn("レシピ一覧のページを送れませんでした: {}", e.message)
            }
        })
    }

    private fun collect(): List<RecipeList.Recipe> {
        val out = ArrayList<RecipeList.Recipe>()
        val it = plugin.server.recipeIterator()
        while (it.hasNext()) {
            val r = it.next() ?: continue
            val key = (r as? Keyed)?.key ?: continue
            if (key.namespace == "minecraft") continue
            val grid: List<List<RecipeList.Item?>> = when (r) {
                is ShapedRecipe -> r.shape.map { line -> line.map { c -> r.choiceMap[c]?.let(::choice) } }
                is ShapelessRecipe -> r.choiceList.map(::choice).chunked(3)
                else -> continue // かまどなどは載せない
            }
            val padded = (grid + List(3) { emptyList() }).take(3).map { row -> List(3) { row.getOrNull(it) } }
            out += RecipeList.Recipe(key.namespace, key.key, padded, item(r.result), shapeless = r is ShapelessRecipe)
        }
        return out
    }

    /** 材料の候補が複数（板材のどれでも など）なら、最初の 1 つに「など」を付ける */
    private fun choice(c: RecipeChoice?): RecipeList.Item? = when (c) {
        is RecipeChoice.MaterialChoice -> c.choices.firstOrNull()?.let { m ->
            RecipeList.Item(m.key.key, label = if (c.choices.size > 1) "${m.key.key} など" else null)
        }
        is RecipeChoice.ExactChoice -> c.choices.firstOrNull()?.let { item(it).copy(count = 1) }
        else -> null
    }

    /**
     * 独自モデル（item_model）があればリソースパックの絵文字の名前、名前が付いていればその名前。
     * custom_model_data の文字があれば、それで分けた見た目の名前（`minecraft.name_tag.app_chat`。パックに無ければ Wiki がふだんの絵にする）
     */
    private fun item(stack: ItemStack): RecipeList.Item {
        val meta = if (stack.hasItemMeta()) stack.itemMeta else null
        val model = meta?.takeIf { it.hasItemModel() }?.itemModel
        val case = meta?.takeIf { it.hasCustomModelDataComponent() }?.customModelDataComponent?.strings?.firstOrNull()
            ?.takeIf { CASE.matches(it) }
        val key = model ?: stack.type.key
        val name = when {
            case != null -> "${key.namespace}.${key.key.replace('/', '.')}.$case"
            key.namespace != "minecraft" -> "${key.namespace}.${key.key.replace('/', '.')}"
            else -> key.key
        }
        val label = when {
            meta == null -> null
            meta.hasDisplayName() -> meta.displayName()
            meta.hasItemName() -> meta.itemName()
            else -> null
        }?.let { PlainTextComponentSerializer.plainText().serialize(it) }
        return RecipeList.Item(name, stack.amount, label)
    }

    private companion object {
        /** 絵文字の名前に使える custom_model_data の文字 */
        val CASE = Regex("""[a-z0-9_\-]+(?:\.[a-z0-9_\-]+)*""")
    }
}

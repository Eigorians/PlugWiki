package com.eastcompany.eastsub.plugWiki.paper

import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.CommandSourceStack
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration

/**
 * /plugwiki          … Wiki の URL を表示（誰でも）
 * /plugwiki status   … 起動状態とページ数（plugwiki.admin）
 * /plugwiki reload   … config.yml を読み直して再起動（plugwiki.admin）
 * /plugwiki apply <番号> … Web で書いた下書きを、自分の名前でページに反映（plugwiki.edit）
 * /plugwiki revert <プレイヤー> [時間] [confirm] … その人が Web で書いた編集をまとめて戻す（plugwiki.admin。confirm なしは確認だけ）
 * /plugwiki image   … 編集画面に画像をコピー＆ペーストできるようにするリンクを出す（plugwiki.edit）
 * /plugwiki image <名前> <URL> … URL の画像を一時置き場に入れる。編集画面の「画像を貼る」で選べる（plugwiki.edit）
 */
class PlugWikiCommand(private val plugin: PlugWikiPaper) : BasicCommand {

    override fun execute(source: CommandSourceStack, args: Array<String>) {
        val sender = source.sender
        when (args.firstOrNull()?.lowercase()) {
            null -> {
                val url = plugin.wiki.publicBaseUrl + "/"
                sender.sendMessage(
                    Component.text("Wiki: ", NamedTextColor.GRAY).append(
                        Component.text(url, NamedTextColor.AQUA)
                            .decorate(TextDecoration.UNDERLINED)
                            .clickEvent(ClickEvent.openUrl(url)),
                    ),
                )
            }

            "status" -> {
                if (!sender.hasPermission(ADMIN)) return noPermission(source)
                sender.sendMessage(Component.text("PlugWiki: " + plugin.wiki.statusLine(), NamedTextColor.GREEN))
            }

            "reload" -> {
                if (!sender.hasPermission(ADMIN)) return noPermission(source)
                sender.sendMessage(Component.text("PlugWiki を再読み込みしています…", NamedTextColor.GRAY))
                plugin.reloadWiki {
                    val ok = plugin.wiki.isRunning
                    sender.sendMessage(
                        if (ok) Component.text("再読み込みしました: " + plugin.wiki.statusLine(), NamedTextColor.GREEN)
                        else Component.text("Web サーバーを起動できませんでした。コンソールを確認してください", NamedTextColor.RED),
                    )
                }
            }

            "apply" -> {
                if (!sender.hasPermission(EDIT)) return noPermission(source)
                val code = args.getOrNull(1) ?: return sender.sendMessage(
                    Component.text("使い方: /plugwiki apply <番号>（Wiki の編集画面で下書きを保存すると番号が出ます）", NamedTextColor.RED),
                )
                plugin.applyDraft(code, sender.name) { r ->
                    var msg = Component.text(r.message, if (r.ok) NamedTextColor.GREEN else NamedTextColor.RED)
                    r.url?.let { url ->
                        msg = msg.append(Component.text(" [開く]", NamedTextColor.AQUA).clickEvent(ClickEvent.openUrl(url)))
                    }
                    sender.sendMessage(msg)
                }
            }

            "revert" -> {
                if (!sender.hasPermission(ADMIN)) return noPermission(source)
                val player = args.getOrNull(1) ?: return sender.sendMessage(
                    Component.text("使い方: /plugwiki revert <プレイヤー> [時間（省くと 24）] [confirm]（confirm なしは、何を戻すかの確認だけ）", NamedTextColor.RED),
                )
                val hours = args.getOrNull(2)?.takeUnless { it.equals("confirm", true) }?.toLongOrNull()?.coerceIn(1, 24 * 30) ?: 24
                val apply = args.drop(2).any { it.equals("confirm", true) }
                plugin.revertPlayer(player, hours, sender.name, apply) { r ->
                    val lines = plugin.wiki.revertLines(r)
                    sender.sendMessage(Component.text(lines.first(), if (r.ok) NamedTextColor.GREEN else NamedTextColor.RED))
                    lines.drop(1).forEach { sender.sendMessage(Component.text(it, NamedTextColor.GRAY)) }
                    if (r.ok && !apply && r.items.any { it.action != com.eastcompany.eastsub.plugWiki.core.PlugWikiCore.RevertAction.SKIP }) {
                        val cmd = "/plugwiki revert $player $hours confirm"
                        sender.sendMessage(
                            Component.text("実行するには ", NamedTextColor.YELLOW)
                                .append(Component.text(cmd, NamedTextColor.AQUA).decorate(TextDecoration.UNDERLINED).clickEvent(ClickEvent.suggestCommand(cmd)))
                                .append(Component.text("（クリックで入力欄に入ります）", NamedTextColor.YELLOW)),
                        )
                    }
                }
            }

            "image" -> {
                if (!sender.hasPermission(EDIT)) return noPermission(source)
                if (args.size == 1) {
                    if (sender !is org.bukkit.entity.Player) return sender.sendMessage(Component.text("ゲーム内のプレイヤーだけが使えます", NamedTextColor.RED))
                    plugin.issueImageLink(sender.name) { r ->
                        var msg = Component.text(r.message, if (r.ok) NamedTextColor.GREEN else NamedTextColor.RED)
                        r.url?.let { u ->
                            msg = msg.append(
                                Component.text(" [ここを開く]", NamedTextColor.AQUA).decorate(TextDecoration.UNDERLINED)
                                    .clickEvent(ClickEvent.openUrl(u)),
                            )
                        }
                        sender.sendMessage(msg)
                    }
                    return
                }
                val name = args.getOrNull(1)
                val url = args.getOrNull(2)
                if (name == null || url == null || args.size > 3) return sender.sendMessage(
                    Component.text("使い方: /plugwiki image（編集画面に画像を貼れるようにする）か /plugwiki image <名前> <URL>（URL は imgur などの画像の直リンク）", NamedTextColor.RED),
                )
                sender.sendMessage(Component.text("画像を取得しています…", NamedTextColor.GRAY))
                plugin.addImage(name, url, sender.name) { r ->
                    var msg = Component.text(r.message, if (r.ok) NamedTextColor.GREEN else NamedTextColor.RED)
                    r.url?.let { u ->
                        msg = msg.append(Component.text(" [見る]", NamedTextColor.AQUA).clickEvent(ClickEvent.openUrl(u)))
                    }
                    sender.sendMessage(msg)
                }
            }

            else -> sender.sendMessage(Component.text("使い方: /plugwiki [status|reload|apply <番号>|image|revert <プレイヤー>]", NamedTextColor.RED))
        }
    }

    override fun suggest(source: CommandSourceStack, args: Array<String>): Collection<String> {
        if (args.size > 1) return emptyList()
        val prefix = args.firstOrNull().orEmpty().lowercase()
        val subs = buildList {
            if (source.sender.hasPermission(ADMIN)) addAll(listOf("status", "reload", "revert"))
            if (source.sender.hasPermission(EDIT)) addAll(listOf("apply", "image"))
        }
        return subs.filter { it.startsWith(prefix) }
    }

    private fun noPermission(source: CommandSourceStack) {
        source.sender.sendMessage(Component.text("権限がありません", NamedTextColor.RED))
    }

    private companion object {
        const val ADMIN = "plugwiki.admin"
        const val EDIT = "plugwiki.edit"
    }
}

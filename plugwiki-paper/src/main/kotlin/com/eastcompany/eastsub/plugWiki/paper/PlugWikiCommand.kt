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
 * /plugwiki downloads … 配っている zip（putDownload で置かれたもの）と、どこから配っているか（plugwiki.admin）
 * /plugwiki reload   … config.yml を読み直して再起動（plugwiki.admin）
 * /plugwiki remote <status|reload|restart|update|rollback> … メインの Wiki が独立サーバーなら、状態を見る・読み直す・起動し直す・最新のリリースに替える・1 つ前に戻す（plugwiki.admin）
 * /plugwiki edit    … Web で編集できるようにするリンクを出す。開いたブラウザーで、保存がそのまま自分の名前で反映される（plugwiki.edit）
 * /plugwiki revert <プレイヤー> [時間] [confirm] … その人が Web で書いた編集をまとめて戻す（plugwiki.admin。confirm なしは確認だけ）
 * /plugwiki logout <プレイヤー> … その人の Web で編集する許可を全部やめる（plugwiki.admin）
 * /plugwiki image   … /plugwiki edit と同じ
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

            "downloads" -> {
                if (!sender.hasPermission(ADMIN)) return noPermission(source)
                val sync = args.getOrNull(1).equals("sync", true)
                if (sync) sender.sendMessage(Component.text("GitHub を確かめています…", NamedTextColor.GRAY))
                plugin.downloadReport(sync) { lines ->
                    lines.forEachIndexed { i, l ->
                        var msg = Component.text(l.text, if (!l.ok) NamedTextColor.RED else if (i == 0) NamedTextColor.GREEN else NamedTextColor.GRAY)
                        l.url?.let { u -> msg = msg.append(Component.text(" [ダウンロード]", NamedTextColor.AQUA).clickEvent(ClickEvent.openUrl(u))) }
                        sender.sendMessage(msg)
                    }
                }
            }

            "remote" -> {
                if (!sender.hasPermission(ADMIN)) return noPermission(source)
                val action = args.getOrNull(1)?.lowercase().orEmpty().ifEmpty { "status" }
                if (action != "status") sender.sendMessage(Component.text("メインの Wiki に頼んでいます…", NamedTextColor.GRAY))
                plugin.remoteReport(action) { lines ->
                    lines.forEach { l -> sender.sendMessage(Component.text(l.text, if (l.ok) NamedTextColor.GRAY else NamedTextColor.RED)) }
                }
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

            "edit" -> {
                if (!sender.hasPermission(EDIT)) return noPermission(source)
                issueEditLink(sender)
            }

            "apply" -> sender.sendMessage(
                Component.text("下書きの反映（apply）は要らなくなりました。/wiki edit のリンクを開くと、Web で保存した内容がそのまま反映されます", NamedTextColor.YELLOW),
            )

            "logout" -> {
                if (!sender.hasPermission(ADMIN)) return noPermission(source)
                val player = args.getOrNull(1) ?: return sender.sendMessage(
                    Component.text("使い方: /plugwiki logout <プレイヤー>（その人の Web で編集する許可を全部やめる）", NamedTextColor.RED),
                )
                plugin.logoutPlayer(player, sender.name) { r ->
                    sender.sendMessage(Component.text(r.message, if (r.ok) NamedTextColor.GREEN else NamedTextColor.RED))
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
                if (args.size == 1) return issueEditLink(sender)
                val name = args.getOrNull(1)
                val url = args.getOrNull(2)
                if (name == null || url == null || args.size > 3) return sender.sendMessage(
                    Component.text("使い方: /plugwiki image <名前> <URL>（URL は imgur などの画像の直リンク）。編集画面へのコピー＆ペーストは /wiki edit のリンクを開くとできます", NamedTextColor.RED),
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

            else -> sender.sendMessage(Component.text("使い方: /plugwiki [edit|image <名前> <URL>|status|downloads [sync]|reload|remote <status|reload|restart|update|rollback>|revert <プレイヤー>|logout <プレイヤー>]", NamedTextColor.RED))
        }
    }

    /** Web で編集する許可のリンクを、クリックできる形でチャットに出す */
    private fun issueEditLink(sender: org.bukkit.command.CommandSender) {
        if (sender !is org.bukkit.entity.Player) return sender.sendMessage(Component.text("ゲーム内のプレイヤーだけが使えます", NamedTextColor.RED))
        plugin.issueEditLink(sender.name) { r ->
            var msg = Component.text(r.message, if (r.ok) NamedTextColor.GREEN else NamedTextColor.RED)
            r.url?.let { u ->
                msg = msg.append(
                    Component.text(" [ここを開く]", NamedTextColor.AQUA).decorate(TextDecoration.UNDERLINED)
                        .clickEvent(ClickEvent.openUrl(u)),
                )
            }
            sender.sendMessage(msg)
        }
    }

    override fun suggest(source: CommandSourceStack, args: Array<String>): Collection<String> {
        if (args.size == 2 && args[0].equals("downloads", true) && source.sender.hasPermission(ADMIN)) {
            return listOf("sync").filter { it.startsWith(args[1].lowercase()) }
        }
        if (args.size == 2 && args[0].equals("remote", true) && source.sender.hasPermission(ADMIN)) {
            return com.eastcompany.eastsub.plugWiki.core.RemoteAdmin.ACTIONS.filter { it.startsWith(args[1].lowercase()) }
        }
        if (args.size > 1) return emptyList()
        val prefix = args.firstOrNull().orEmpty().lowercase()
        val subs = buildList {
            if (source.sender.hasPermission(EDIT)) addAll(listOf("edit", "image"))
            if (source.sender.hasPermission(ADMIN)) addAll(listOf("status", "downloads", "reload", "remote", "revert", "logout"))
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

package com.eastcompany.eastsub.plugWiki.velocity

import com.velocitypowered.api.command.SimpleCommand
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration

/**
 * Paper 版の /plugwiki と区別するため、プロキシでは /vwiki。
 * /vwiki          … Wiki の URL を表示（誰でも）
 * /vwiki status   … 起動状態とページ数（plugwiki.admin）
 * /vwiki reload   … config.yml を読み直して再起動（plugwiki.admin）
 * /vwiki apply <番号> … Web で書いた下書きを、自分の名前でページに反映（plugwiki.edit）
 * /vwiki revert <プレイヤー> [時間] [confirm] … その人が Web で書いた編集をまとめて戻す（plugwiki.admin。confirm なしは確認だけ）
 * /vwiki image  … 編集画面に画像をコピー＆ペーストできるようにするリンクを出す（plugwiki.edit）
 * /vwiki image <名前> <URL> … URL の画像を一時置き場に入れる（plugwiki.edit）
 */
class PlugWikiCommand(private val plugin: PlugWikiVelocity) : SimpleCommand {

    override fun execute(invocation: SimpleCommand.Invocation) {
        val sender = invocation.source()
        val args = invocation.arguments()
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
                if (!sender.hasPermission(ADMIN)) return sender.sendMessage(NO_PERMISSION)
                sender.sendMessage(Component.text("PlugWiki: " + plugin.wiki.statusLine(), NamedTextColor.GREEN))
            }

            "reload" -> {
                if (!sender.hasPermission(ADMIN)) return sender.sendMessage(NO_PERMISSION)
                sender.sendMessage(Component.text("PlugWiki を再読み込みしています…", NamedTextColor.GRAY))
                plugin.reloadWiki {
                    sender.sendMessage(
                        if (plugin.wiki.isRunning) Component.text("再読み込みしました: " + plugin.wiki.statusLine(), NamedTextColor.GREEN)
                        else Component.text("Web サーバーを起動できませんでした。コンソールを確認してください", NamedTextColor.RED),
                    )
                }
            }

            "apply" -> {
                if (sender.getPermissionValue(EDIT) == com.velocitypowered.api.permission.Tristate.FALSE) return sender.sendMessage(NO_PERMISSION)
                val code = args.getOrNull(1) ?: return sender.sendMessage(
                    Component.text("使い方: /vwiki apply <番号>（Wiki の編集画面で下書きを保存すると番号が出ます）", NamedTextColor.RED),
                )
                val name = (sender as? com.velocitypowered.api.proxy.Player)?.username ?: "CONSOLE"
                plugin.applyDraft(code, name) { r ->
                    var msg = Component.text(r.message, if (r.ok) NamedTextColor.GREEN else NamedTextColor.RED)
                    r.url?.let { url ->
                        msg = msg.append(Component.text(" [開く]", NamedTextColor.AQUA).clickEvent(ClickEvent.openUrl(url)))
                    }
                    sender.sendMessage(msg)
                }
            }

            "revert" -> {
                if (!sender.hasPermission(ADMIN)) return sender.sendMessage(NO_PERMISSION)
                val player = args.getOrNull(1) ?: return sender.sendMessage(
                    Component.text("使い方: /vwiki revert <プレイヤー> [時間（省くと 24）] [confirm]（confirm なしは、何を戻すかの確認だけ）", NamedTextColor.RED),
                )
                val hours = args.getOrNull(2)?.takeUnless { it.equals("confirm", true) }?.toLongOrNull()?.coerceIn(1, 24 * 30) ?: 24
                val apply = args.drop(2).any { it.equals("confirm", true) }
                val by = (sender as? com.velocitypowered.api.proxy.Player)?.username ?: "CONSOLE"
                plugin.revertPlayer(player, hours, by, apply) { r ->
                    val lines = plugin.wiki.revertLines(r)
                    sender.sendMessage(Component.text(lines.first(), if (r.ok) NamedTextColor.GREEN else NamedTextColor.RED))
                    lines.drop(1).forEach { sender.sendMessage(Component.text(it, NamedTextColor.GRAY)) }
                    if (r.ok && !apply && r.items.any { it.action != com.eastcompany.eastsub.plugWiki.core.PlugWikiCore.RevertAction.SKIP }) {
                        val cmd = "/vwiki revert $player $hours confirm"
                        sender.sendMessage(
                            Component.text("実行するには ", NamedTextColor.YELLOW)
                                .append(Component.text(cmd, NamedTextColor.AQUA).clickEvent(ClickEvent.suggestCommand(cmd)))
                                .append(Component.text("（クリックで入力欄に入ります）", NamedTextColor.YELLOW)),
                        )
                    }
                }
            }

            "image" -> {
                if (sender.getPermissionValue(EDIT) == com.velocitypowered.api.permission.Tristate.FALSE) return sender.sendMessage(NO_PERMISSION)
                if (args.size == 1) {
                    val player = sender as? com.velocitypowered.api.proxy.Player
                        ?: return sender.sendMessage(Component.text("ゲーム内のプレイヤーだけが使えます", NamedTextColor.RED))
                    plugin.issueImageLink(player.username) { r ->
                        var msg = Component.text(r.message, if (r.ok) NamedTextColor.GREEN else NamedTextColor.RED)
                        r.url?.let { u ->
                            msg = msg.append(
                                Component.text(" [ここを開く]", NamedTextColor.AQUA)
                                    .decorate(net.kyori.adventure.text.format.TextDecoration.UNDERLINED)
                                    .clickEvent(ClickEvent.openUrl(u)),
                            )
                        }
                        sender.sendMessage(msg)
                    }
                    return
                }
                val imageName = args.getOrNull(1)
                val url = args.getOrNull(2)
                if (imageName == null || url == null || args.size > 3) return sender.sendMessage(
                    Component.text("使い方: /vwiki image（編集画面に画像を貼れるようにする）か /vwiki image <名前> <URL>（URL は imgur などの画像の直リンク）", NamedTextColor.RED),
                )
                val name = (sender as? com.velocitypowered.api.proxy.Player)?.username ?: "CONSOLE"
                sender.sendMessage(Component.text("画像を取得しています…", NamedTextColor.GRAY))
                plugin.addImage(imageName, url, name) { r ->
                    var msg = Component.text(r.message, if (r.ok) NamedTextColor.GREEN else NamedTextColor.RED)
                    r.url?.let { u ->
                        msg = msg.append(Component.text(" [見る]", NamedTextColor.AQUA).clickEvent(ClickEvent.openUrl(u)))
                    }
                    sender.sendMessage(msg)
                }
            }

            else -> sender.sendMessage(Component.text("使い方: /vwiki [status|reload|apply <番号>|image|revert <プレイヤー>]", NamedTextColor.RED))
        }
    }

    override fun suggest(invocation: SimpleCommand.Invocation): List<String> {
        val args = invocation.arguments()
        if (args.size > 1) return emptyList()
        val prefix = args.firstOrNull().orEmpty().lowercase()
        val src = invocation.source()
        val subs = buildList {
            if (src.hasPermission(ADMIN)) addAll(listOf("status", "reload", "revert"))
            // Velocity には default: true の仕組みが無いので、権限の設定が無い人（UNDEFINED）も使える
            if (src.getPermissionValue(EDIT) != com.velocitypowered.api.permission.Tristate.FALSE) addAll(listOf("apply", "image"))
        }
        return subs.filter { it.startsWith(prefix) }
    }

    private companion object {
        const val ADMIN = "plugwiki.admin"
        const val EDIT = "plugwiki.edit"
        val NO_PERMISSION = Component.text("権限がありません", NamedTextColor.RED)
    }
}

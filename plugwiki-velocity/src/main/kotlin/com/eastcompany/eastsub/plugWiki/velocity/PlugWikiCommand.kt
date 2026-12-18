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

            "image" -> {
                if (sender.getPermissionValue(EDIT) == com.velocitypowered.api.permission.Tristate.FALSE) return sender.sendMessage(NO_PERMISSION)
                val imageName = args.getOrNull(1)
                val url = args.getOrNull(2)
                if (imageName == null || url == null || args.size > 3) return sender.sendMessage(
                    Component.text("使い方: /vwiki image <名前> <URL>（URL は imgur などの画像の直リンク https://i.imgur.com/xxxx.png）", NamedTextColor.RED),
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

            else -> sender.sendMessage(Component.text("使い方: /vwiki [status|reload|apply <番号>|image <名前> <URL>]", NamedTextColor.RED))
        }
    }

    override fun suggest(invocation: SimpleCommand.Invocation): List<String> {
        val args = invocation.arguments()
        if (args.size > 1) return emptyList()
        val prefix = args.firstOrNull().orEmpty().lowercase()
        val src = invocation.source()
        val subs = buildList {
            if (src.hasPermission(ADMIN)) addAll(listOf("status", "reload"))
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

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

            else -> sender.sendMessage(Component.text("使い方: /vwiki [status|reload]", NamedTextColor.RED))
        }
    }

    override fun suggest(invocation: SimpleCommand.Invocation): List<String> {
        val args = invocation.arguments()
        if (args.size > 1 || !invocation.source().hasPermission(ADMIN)) return emptyList()
        val prefix = args.firstOrNull().orEmpty().lowercase()
        return listOf("status", "reload").filter { it.startsWith(prefix) }
    }

    private companion object {
        const val ADMIN = "plugwiki.admin"
        val NO_PERMISSION = Component.text("権限がありません", NamedTextColor.RED)
    }
}

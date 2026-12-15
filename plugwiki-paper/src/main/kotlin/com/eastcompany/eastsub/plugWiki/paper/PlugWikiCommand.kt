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
 */
class PlugWikiCommand(private val plugin: PlugWikiPaper) : BasicCommand {

    override fun execute(source: CommandSourceStack, args: Array<String>) {
        val sender = source.sender
        when (args.firstOrNull()?.lowercase()) {
            null -> {
                val url = plugin.wiki.config.baseUrl + "/"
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
                val w = plugin.wiki
                val state = if (w.isRunning) "起動中" else "停止中"
                sender.sendMessage(
                    Component.text(
                        "PlugWiki: $state / ${w.config.host}:${w.config.port} / ${w.listPages().size} ページ",
                        NamedTextColor.GREEN,
                    ),
                )
            }

            "reload" -> {
                if (!sender.hasPermission(ADMIN)) return noPermission(source)
                sender.sendMessage(Component.text("PlugWiki を再読み込みしています…", NamedTextColor.GRAY))
                plugin.reloadWiki {
                    val ok = plugin.wiki.isRunning
                    sender.sendMessage(
                        if (ok) Component.text("再読み込みしました: ${plugin.wiki.config.baseUrl}/", NamedTextColor.GREEN)
                        else Component.text("Web サーバーを起動できませんでした。コンソールを確認してください", NamedTextColor.RED),
                    )
                }
            }

            else -> sender.sendMessage(Component.text("使い方: /plugwiki [status|reload]", NamedTextColor.RED))
        }
    }

    override fun suggest(source: CommandSourceStack, args: Array<String>): Collection<String> {
        if (args.size > 1 || !source.sender.hasPermission(ADMIN)) return emptyList()
        val prefix = args.firstOrNull().orEmpty().lowercase()
        return listOf("status", "reload").filter { it.startsWith(prefix) }
    }

    private fun noPermission(source: CommandSourceStack) {
        source.sender.sendMessage(Component.text("権限がありません", NamedTextColor.RED))
    }

    private companion object {
        const val ADMIN = "plugwiki.admin"
    }
}

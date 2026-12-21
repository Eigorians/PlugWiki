package com.eastcompany.eastsub.plugWiki.core

/**
 * 独立サーバー（plugwiki-standalone）の管理。Paper / Velocity の `/plugwiki remote ...` から、中継モード経由で呼ばれる。
 * Paper / Velocity の中で動く PlugWiki には付けない（そちらは `/plugwiki reload` で足りる）。
 *
 * どれも、プレイヤーに見せる日本語の行を返す。できないときは [IllegalStateException]（理由をそのまま見せる）。
 */
interface RemoteAdmin {
    /** 版、動いている時間、メモリ、最新のリリースなど */
    fun status(): List<String>

    /** 設定を読み直して、Web サーバーを立ち上げ直す（プロセスは止めない） */
    fun reload(): List<String>

    /** プロセスを終わらせ、systemd などに起動し直してもらう */
    fun restart(): List<String>

    /** GitHub の最新のリリースの jar に入れ替えて、起動し直す */
    fun update(): List<String>

    /** 1 つ前の jar に戻して、起動し直す */
    fun rollback(): List<String>

    companion object {
        /** 呼べる操作（status は GET、ほかは POST） */
        val ACTIONS = listOf("status", "reload", "restart", "update", "rollback")

        const val NOT_STANDALONE = "この Wiki は Paper / Velocity の中で動いています。そのサーバーで /plugwiki reload（Velocity は /vwiki reload）を使ってください"
    }
}

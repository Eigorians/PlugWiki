plugins {
    kotlin("jvm")
}

val ktorVersion = "3.6.2"

// /download/plugwiki-api.jar で配るために、API の jar をリソースに同梱する
val apiJar: Configuration by configurations.creating {
    isTransitive = false
}
val commonmarkVersion = "0.33.0"

dependencies {
    api(project(":plugwiki-api"))
    // ロガーはプラットフォーム側（Paper / Velocity は同梱済み）から渡す
    api("org.slf4j:slf4j-api:2.0.17")

    implementation("io.ktor:ktor-server-cio:$ktorVersion")
    implementation("io.ktor:ktor-server-html-builder:$ktorVersion")
    // プラグインの画面（/app/）の WebSocket と、中継のサーバーからの線
    implementation("io.ktor:ktor-server-websockets:$ktorVersion")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

    implementation("org.jsoup:jsoup:1.24.1")
    implementation("org.commonmark:commonmark:$commonmarkVersion")
    implementation("org.commonmark:commonmark-ext-gfm-tables:$commonmarkVersion")
    implementation("org.commonmark:commonmark-ext-gfm-strikethrough:$commonmarkVersion")
    implementation("org.commonmark:commonmark-ext-autolink:$commonmarkVersion")

    apiJar(project(":plugwiki-api"))

    testImplementation(kotlin("test"))
    testImplementation("io.ktor:ktor-server-test-host:$ktorVersion")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    jvmToolchain(25)
}

tasks.processResources {
    // jar の版（AI に貼る文で、GitHub の指示書を同じ版のタグから取らせるのに使う）
    val ver = project.version.toString()
    inputs.property("version", ver)
    filesMatching("plugwiki/build.properties") { filter { it.replace("@version@", ver) } }
    from(apiJar) {
        into("plugwiki")
        rename { "plugwiki-api.jar" }
    }
    // /download/PlugWikiClient.java で配る（各プラグインにコピーして使う送信用の 1 ファイル）
    from(rootProject.file("plugwiki-client/src/main/java/com/eastcompany/eastsub/plugWiki/client/PlugWikiClient.java")) {
        into("plugwiki")
    }
}

tasks.test {
    useJUnitPlatform()
}

// 各プラグインにソースのままコピーして使う PlugWikiClient.java。
// ここではコンパイルが通ることを確かめるだけで、jar は配らない（/download/PlugWikiClient.java で配る）
plugins {
    java
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.+")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
}

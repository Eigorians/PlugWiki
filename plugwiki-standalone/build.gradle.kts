plugins {
    kotlin("jvm")
    application
}

dependencies {
    implementation(project(":plugwiki-core"))
    runtimeOnly("org.slf4j:slf4j-simple:2.0.17")
}

kotlin {
    jvmToolchain(25)
}

application {
    mainClass.set("com.eastcompany.eastsub.plugWiki.standalone.MainKt")
    // 既定の上限（起動スクリプトに入る）。JAVA_OPTS で上書きできる（例: JAVA_OPTS="-Xmx2g"）
    //   -Xmx1g                     … メモリは 1GB まで
    //   -XX:ActiveProcessorCount=2 … CPU は 2 コア分として動く（裏の処理やガベージコレクションのスレッド数もこれに合わせる）
    applicationDefaultJvmArgs = listOf("-Xmx1g", "-XX:ActiveProcessorCount=2")
}

// ./gradlew :plugwiki-standalone:run → run/standalone/ にデータを作って起動
tasks.named<JavaExec>("run") {
    val dir = rootProject.layout.projectDirectory.dir("run/standalone").asFile
    workingDir = dir
    doFirst { dir.mkdirs() }
}

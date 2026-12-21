plugins {
    kotlin("jvm")
    application
    id("com.gradleup.shadow")
}

dependencies {
    implementation(project(":plugwiki-core"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    // ログ: 画面と logs/latest.log の両方に書く（設定は src/main/resources/logback.xml）
    runtimeOnly("ch.qos.logback:logback-classic:1.5.18")

    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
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

tasks {
    // 1 つにまとめた jar（PlugWiki-Standalone.jar）。リリースに上げ、/plugwiki remote update で入れ替える
    shadowJar {
        archiveBaseName.set("PlugWiki-Standalone")
        archiveClassifier.set("")
        archiveVersion.set("")
        mergeServiceFiles()
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
        manifest {
            attributes(
                "Main-Class" to "com.eastcompany.eastsub.plugWiki.standalone.MainKt",
                "Implementation-Title" to "PlugWiki-Standalone",
                "Implementation-Version" to project.version.toString(),
            )
        }
    }

    test {
        useJUnitPlatform()
    }

    // ./gradlew :plugwiki-standalone:run → run/standalone/ にデータを作って起動
    named<JavaExec>("run") {
        val dir = rootProject.layout.projectDirectory.dir("run/standalone").asFile
        workingDir = dir
        doFirst { dir.mkdirs() }
    }
}

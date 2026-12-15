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
}

// ./gradlew :plugwiki-standalone:run → run/standalone/ にデータを作って起動
tasks.named<JavaExec>("run") {
    val dir = rootProject.layout.projectDirectory.dir("run/standalone").asFile
    workingDir = dir
    doFirst { dir.mkdirs() }
}

plugins {
    kotlin("jvm")
    id("com.gradleup.shadow")
    id("xyz.jpenilla.run-paper")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.+")
    implementation(project(":plugwiki-core"))
}

kotlin {
    jvmToolchain(25)
}

tasks {
    shadowJar {
        archiveBaseName.set("PlugWiki")
        archiveClassifier.set("")
        mergeServiceFiles()
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
        // SLF4J は Paper 本体が提供するので同梱しない
        dependencies {
            exclude(dependency("org.slf4j:.*"))
        }
    }

    // 依存を含まない jar は紛らわしいので作らない（使うのは PlugWiki-x.y.jar）
    jar {
        enabled = false
    }

    build {
        dependsOn(shadowJar)
    }

    runServer {
        minecraftVersion("26.3")
        jvmArgs("-Xms2G", "-Xmx2G")
    }

    processResources {
        val props = mapOf("version" to version)
        inputs.properties(props)
        filesMatching("paper-plugin.yml") {
            expand(props)
        }
    }
}

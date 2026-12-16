plugins {
    kotlin("jvm")
    id("com.gradleup.shadow")
    id("xyz.jpenilla.run-velocity")
}

dependencies {
    compileOnly("com.velocitypowered:velocity-api:4.4.1")
    implementation(project(":plugwiki-core"))
}

kotlin {
    jvmToolchain(25)
}

tasks {
    shadowJar {
        archiveBaseName.set("PlugWiki-Velocity")
        archiveClassifier.set("")
        mergeServiceFiles()
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
        // SLF4J は Velocity 本体が提供するので同梱しない
        dependencies {
            exclude(dependency("org.slf4j:.*"))
        }
    }

    jar {
        enabled = false
    }

    build {
        dependsOn(shadowJar)
    }

    runVelocity {
        velocityVersion("4.4.1")
    }

    processResources {
        val props = mapOf("version" to version)
        inputs.properties(props)
        filesMatching("velocity-plugin.json") {
            expand(props)
        }
    }
}

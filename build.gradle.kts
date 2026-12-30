plugins {
    `java-library`
    `maven-publish`
    id("io.papermc.paperweight.userdev") version "2.0.0-beta.24"
    id("xyz.jpenilla.run-paper") version "3.2.0"
}

group = "dev.minebahn"
version = "1.0.0"

repositories {
    mavenCentral()
}

// Checks that run on a real server. They form a plugin of their own, so nothing of them is in the released jar.
val probe: SourceSet by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output + sourceSets.main.get().compileClasspath
}

dependencies {
    paperweight.paperDevBundle("26.3.build.278-stable")
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

// The package on GitHub. The release workflow provides the variables, so this also works in a fork.
publishing {
    publications.register<MavenPublication>("plugin") {
        from(components["java"])
        pom {
            name = "Minebahn"
            description = "Paper plugin that connects villages with roads during world generation."
            url = "https://github.com/lieuwestra/minebahn"
            licenses {
                license {
                    name = "MIT"
                    url = "https://opensource.org/license/mit"
                }
            }
        }
    }
    repositories.maven {
        name = "GitHub"
        url = uri("https://maven.pkg.github.com/" + (System.getenv("GITHUB_REPOSITORY") ?: "lieuwestra/minebahn"))
        credentials {
            username = System.getenv("GITHUB_ACTOR")
            password = System.getenv("GITHUB_TOKEN")
        }
    }
}

tasks {
    withType<JavaCompile> {
        options.encoding = "UTF-8"
        options.release = 25
    }
    // The same source gives the same jar, byte for byte.
    withType<AbstractArchiveTask> {
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }
    processResources {
        val version = project.version
        inputs.property("version", version)
        filesMatching("plugin.yml") { expand("version" to version) }
    }
    val probeJar by registering(Jar::class) {
        archiveBaseName = "minebahn-probe"
        from(probe.output)
    }
    jar {
        from("LICENSE")
    }
    assemble {
        dependsOn(probeJar)
    }
    test {
        useJUnitPlatform()
        systemProperty("junit.jupiter.execution.parallel.enabled", "true")
        systemProperty("junit.jupiter.execution.parallel.mode.default", "concurrent")
    }
    runServer {
        minecraftVersion("26.3")
    }
}

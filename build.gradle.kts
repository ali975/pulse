plugins {
    id("net.fabricmc.fabric-loom") apply false
}

allprojects {
    group = "dev.pulse"
    version = providers.gradleProperty("pulse_version").get()

    repositories {
        mavenCentral()
    }
}

subprojects {
    plugins.withType<JavaPlugin> {
        extensions.configure<JavaPluginExtension> {
            toolchain.languageVersion.set(JavaLanguageVersion.of(25))
        }
        dependencies {
            add("testImplementation", "org.junit.jupiter:junit-jupiter:5.13.4")
            add("testRuntimeOnly", "org.junit.platform:junit-platform-launcher:1.13.4")
        }
        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
        }
        tasks.withType<JavaCompile>().configureEach {
            options.encoding = "UTF-8"
            options.release.set(25)
            options.compilerArgs.addAll(listOf("-Xlint:all", "-Xlint:-serial", "-Xlint:-processing", "-Xlint:-options", "-Xlint:-classfile"))
        }
    }
}

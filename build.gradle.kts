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
        tasks.withType<JavaCompile>().configureEach {
            options.encoding = "UTF-8"
            options.release.set(25)
            options.compilerArgs.addAll(listOf("-Xlint:all", "-Xlint:-serial", "-Xlint:-processing", "-Xlint:-options", "-Xlint:-classfile"))
        }
    }
}

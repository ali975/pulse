import net.fabricmc.loom.task.RunGameTask

plugins {
    id("net.fabricmc.fabric-loom")
    java
}

base.archivesName.set("pulse-core")

dependencies {
    minecraft("com.mojang:minecraft:${property("minecraft_version")}")
    implementation("net.fabricmc:fabric-loader:${property("loader_version")}")
    implementation("net.fabricmc.fabric-api:fabric-api:${property("fabric_api_version")}")
}

val coreVersion = project.version.toString()
tasks.processResources {
    inputs.property("version", coreVersion)
    filesMatching("fabric.mod.json") {
        expand("version" to coreVersion)
    }
}

listOf(":agent", ":testmods:mixintest", ":testmods:blocktest", ":testmods:entitytest").forEach { evaluationDependsOn(it) }

val agentJar = project(":agent").tasks.named<Jar>("jar")
val testModJars = listOf("mixintest", "blocktest", "entitytest").map { project(":testmods:$it").tasks.named<Jar>("jar") }

loom {
    runs {
        named("client") {
            vmArgs("-XX:+AllowEnhancedClassRedefinition", "-Xmx3G")
        }
        named("server") {
            runDir("run-server")
            vmArgs("-XX:+AllowEnhancedClassRedefinition")
        }
        // A second server with a different mod set, for switching tests (port set in run-server-b/server.properties).
        register("serverB") {
            server()
            runDir("run-server-b")
            vmArgs("-XX:+AllowEnhancedClassRedefinition")
        }
        // Compatibility scan server: tools/compat-scan.ps1 fills run-server-scan/mods with one mod at a time.
        register("serverScan") {
            server()
            runDir("run-server-scan")
            vmArgs("-XX:+AllowEnhancedClassRedefinition")
        }
    }
}

// Test mods are NOT on the dev classpath: the client receives them at runtime, the server loads them from mods/.
val stageTestMods = tasks.register<Copy>("stageTestMods") {
    group = "pulse"
    testModJars.forEach { from(it) }
    into(layout.projectDirectory.dir("run-server/mods"))
}
val stageTestModsB = tasks.register<Copy>("stageTestModsB") {
    group = "pulse"
    testModJars.forEach { from(it) }
    into(layout.projectDirectory.dir("run-server-b/mods"))
}
tasks.matching { it.name == "runServerB" }.configureEach { dependsOn(stageTestModsB) }

tasks.withType<RunGameTask>().configureEach {
    dependsOn(agentJar, stageTestMods)
    javaLauncher.set(javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(25))
        vendor.set(JvmVendorSpec.JETBRAINS)
    })
    val agentFile = agentJar.flatMap { it.archiveFile }
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-javaagent:" + agentFile.get().asFile.absolutePath) })
    val extra = providers.gradleProperty("pulseArgs").orNull
    if (extra != null) jvmArgs(extra.split(' ').filter { it.isNotBlank() })
    val programArgs = providers.gradleProperty("pulseProgramArgs").orNull
    if (programArgs != null) args(programArgs.split(' ').filter { it.isNotBlank() })
}

plugins {
    java
}

repositories {
    maven("https://maven.fabricmc.net/") { name = "Fabric" }
}

val bundledFabricApi = configurations.create("bundledFabricApi") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}

dependencies {
    add(bundledFabricApi.name, "net.fabricmc.fabric-api:fabric-api:${project.property("fabric_api_version")}")
}

evaluationDependsOn(":agent")
evaluationDependsOn(":core")
val agentJar = project(":agent").tasks.named<Jar>("jar")
val coreJar = project(":core").tasks.named<Jar>("jar")

// The installer itself runs on Java 17+, although the installed game uses JBR 25.
tasks.named<JavaCompile>("compileJava") {
    options.release.set(17)
}

// Bake the version literals from gradle.properties into the installer so profile ids, URLs, help text and the
// User-Agent can never drift from the jars the build bundles.
tasks.processResources {
    val props = mapOf(
        "pulse_version" to project.property("pulse_version"),
        "minecraft_version" to project.property("minecraft_version"),
        "loader_version" to project.property("loader_version"),
        "fabric_api_version" to project.property("fabric_api_version"),
    )
    inputs.properties(props)
    filesMatching("pulse-installer.properties") {
        expand(props)
    }
}

tasks.jar {
    archiveBaseName.set("pulse-installer")
    manifest {
        attributes(
            "Main-Class" to "dev.pulse.installer.PulseInstaller",
            "Implementation-Title" to "Pulse Installer",
            "Implementation-Version" to project.version
        )
    }
    dependsOn(agentJar, coreJar)
    from(agentJar) {
        into("pulse")
        rename { "pulse-agent.jar" }
    }
    from(coreJar) {
        into("pulse")
        rename { "pulse-core.jar" }
    }
    from({ bundledFabricApi.singleFile }) {
        into("pulse")
        rename { "fabric-api.jar" }
    }
}

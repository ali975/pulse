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

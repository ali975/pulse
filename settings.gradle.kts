pluginManagement {
    repositories {
        maven("https://maven.fabricmc.net/") { name = "Fabric" }
        gradlePluginPortal()
        mavenCentral()
    }
    plugins {
        id("net.fabricmc.fabric-loom") version "1.19.7"
    }
}

rootProject.name = "pulse"

include("agent")
include("core")
include("installer")
include("testmods:mixintest")
include("testmods:blocktest")
include("testmods:entitytest")

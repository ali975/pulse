plugins {
    id("net.fabricmc.fabric-loom")
    java
}

base.archivesName.set("pulse-entitytest")

dependencies {
    minecraft("com.mojang:minecraft:${property("minecraft_version")}")
    implementation("net.fabricmc:fabric-loader:${property("loader_version")}")
    implementation("net.fabricmc.fabric-api:fabric-api:${property("fabric_api_version")}")
}

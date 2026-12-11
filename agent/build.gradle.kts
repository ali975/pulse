plugins {
    java
}

tasks.jar {
    archiveBaseName.set("pulse-agent")
    manifest {
        attributes(
            "Premain-Class" to "dev.pulse.agent.PulseAgent",
            "Agent-Class" to "dev.pulse.agent.PulseAgent",
            "Can-Redefine-Classes" to "true",
            "Can-Retransform-Classes" to "true"
        )
    }
}

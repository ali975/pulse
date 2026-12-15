# Building from Source

## Requirements

- Java 25.
- The included Gradle wrapper.

TESTING.md records the build with JDK 25.0.4. The current game tests cover Windows x64; the installer supports Windows, Linux and macOS on x64 and ARM, but only Windows x64 was run in a real game.

## Build

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-25.0.4'
.\gradlew.bat build --warning-mode all
```

Artifacts:

- installer: `installer/build/libs/pulse-installer-0.2.0.jar`;
- core jar used by the tests: `core/build/libs/pulse-core-0.2.0.jar`.

TESTING.md records **BUILD SUCCESSFUL** and no compiler or Gradle deprecation warnings for this command. `./gradlew test` runs the JUnit 5 unit tests in `core` and `installer` (also part of `build`); `./gradlew test --rerun-tasks` forces a fresh run.

## Modules

| Module | What it does |
|---|---|
| `agent` | Publishes JVM `Instrumentation` before Fabric starts. |
| `core` | Live mod containers, mixin redefinition, registry session, entrypoints, client refresh, server manifest and secure join flow. |
| `installer` | Dependency-free Swing/CLI installer. Its jar embeds Pulse, the agent and the matching Fabric API. |
| `testmods` | Small mixin, block and entity mods used by the in-game integration harness. |

On Linux and macOS use `./gradlew build`.

## Development client and server

`build` works with any JDK 25. The development client and server (`runClient`, `runServer`, `runServerB`) need **JetBrains Runtime 25** for enhanced class redefinition. Download JBR 25.0.4 (the plain JBR, not JCEF) from JetBrains and tell Gradle where it is in your *user* Gradle properties (`~/.gradle/gradle.properties`, on Windows `%USERPROFILE%\.gradle\gradle.properties`), not in the project:

```properties
org.gradle.java.installations.paths=/path/to/jbr-25.0.4
```

`.\gradlew.bat :core:javaToolchains` should then list a "JetBrains JRE 25". Run directories (`core/run`, `core/run-server*`) are local-only and git-ignored; the dedicated servers need you to accept the Minecraft EULA in their `eula.txt` yourself.

Useful harness switches for `runClient` (pass with `-PpulseArgs="..."`): `-Dpulse.test.dir=<dir>` (reports and screenshots), `-Dpulse.test.hops=host:port,...` (visit servers one after another in one process), `-Dpulse.test.quit=true`. `-Dpulse.test.retries=<n> -Dpulse.test.retryAddress=host:port` reconnects after a configuration-phase failure (used to test rollback and retry). `-Dpulse.autoTrust=true` skips the consent screen and exists only for automated tests.

Game tests used Minecraft 26.3, Fabric Loader 0.20.1, Fabric API 0.169.0+26.3 and JetBrains Runtime 25.0.4 with `-XX:+AllowEnhancedClassRedefinition` and the Pulse agent.

On a checkout from git, the wrapper is executable on Linux/macOS (mode 100755) and `./gradlew build` works directly. CI (`.github/workflows/ci.yml`) builds, runs the unit tests, uploads the jars and exercises the real installer on Linux x64/arm64, macOS arm64 and Windows x64.

## Test harness

The test harness is an in-game integration harness:

- `testmods` supplies small synthetic mixin, block and entity mods.
- It runs a real client against a dedicated server, with no client restart.
- It captures logs, a join report and screenshots. In TESTING.md the artifacts are under `core/run/`, with reports such as `core/run/pulse-test-consent/report-join.txt` and screenshots under `screenshots/`.
- The consent test ran without `pulse.autoTrust`. Automated tests may use it, but it is not for real play.
- Real mod jars used in the tests came from the Modrinth CDN and were checked against the SHA-512 values from the Modrinth API before use.

The exact runs, numbers and remaining limits are recorded in TESTING.md. If you change the loader, run the scenarios relevant to your change and include the artifacts in your report.

## Contributing

See `CONTRIBUTING.md` for build, test and issue guidelines.

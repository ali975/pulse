# Contributing to Pulse

Pulse is an experimental project. Small, focused changes with clear test evidence are the easiest to review.

## Build

Java 25 and the included Gradle wrapper are required:

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-25.0.4'
.\gradlew.bat build --warning-mode all
```

The installer is produced at `installer/build/libs/pulse-installer-0.2.0.jar`. `build` also runs the JUnit 5 unit tests in `core/src/test` and `installer/src/test`; use `./gradlew test` for a quick test-only run.

## Test with the harness

- `testmods` contains small mixin, block and entity mods for the in-game integration harness.
- The harness runs a real client and a dedicated server. It captures logs, a join report and screenshots under `core/run/`; for example `core/run/pulse-test-consent/report-join.txt`.
- Test the join path, not only the build. A successful compile does not show that consent, downloading, mixin redefinition, registries or the client refresh work.
- Use exact versions in your report: Minecraft 26.3, Fabric Loader 0.20.1, Fabric API 0.169.0+26.3 and JetBrains Runtime 25.0.4 are the verified set.
- Never use `pulse.autoTrust` for real play. It exists for automated tests; the verified consent test ran without it.

If you add a compatibility case, include the mod name, exact version, log excerpt and what you observed in the game, not just that the client started.

## Code style

- Java 25.
- No new dependencies without discussion. Open an issue before adding one, and explain why the existing modules cannot do the job.
- Keep changes consistent with the surrounding module and avoid unrelated edits.

## Report issues with logs

Use the templates in `.github/ISSUE_TEMPLATE/`:

- `bug_report.md` for loader, installer or client/server problems;
- `mod_compatibility.md` for a mod that fails or behaves incorrectly.

Include Minecraft, Pulse, Fabric Loader and Fabric API versions, your operating system, exact steps, the full log and any crash report. For join problems, include the server's mod list and versions. Remove server addresses and other secrets before posting.

Security problems should not be posted publicly. Follow `SECURITY.md`.

## Pull requests

Describe what changed, why, and how you tested it. Mention any new limit or untested case rather than presenting it as covered. For user-visible changes, add an entry to `CHANGELOG.md` and update the relevant files (`README.md`, `TESTING.md`, `wiki/`).

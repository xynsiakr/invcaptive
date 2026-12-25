# Verification — InvCaptive 1.1.5

Date: 2026-12-25 (Asia/Seoul).

- `gradlew.bat clean build --no-daemon`: BUILD SUCCESSFUL.
- InventorySyncTest: 15 executed, 0 failures, 0 errors, 0 skipped.
- InvCaptivePluginTest: 34 executed, 0 failures, 0 errors, 0 skipped.
- Total: 49 executed and passed. Skipped/aborted tests now fail the Gradle test task.
- `git diff --check`: passed.
- Build targets Paper API 26.3.build.277-stable, Java 25, Kotlin 2.3.20.

These are MockBukkit unit/event regression tests, not a real networked Minecraft session. Event tests simulate the vanilla inventory mutation around callbacks. Two-client gameplay, exact packet/event ordering under the production plugin set, latency and TPS behavior remain unverified. See README.md for the acceptance checklist.

No production server was modified, no live inventory data was accessed, and no GitHub commit/push/PR was made. The source ZIP contains the local changes, build wrapper and tests.

Non-fatal test-tool warnings: MockBukkit/Byte Buddy uses a deprecated JVM Unsafe method; one test constructs a deprecated Paper event overload. These did not prevent execution.

# Pocket Agent

An Android app that lets Claude work on the files on your phone: read, search, create, edit and organise them,
run shell commands, search the web, and build small web apps you can pin to the home screen.
It is an independent app that uses the Claude API. It is not made by Anthropic.

## Build

Needs JDK 17+ and the Android SDK (platform 36).

    ./gradlew test            # unit tests
    ./gradlew assembleRelease # app/build/outputs/apk/release/app-release.apk

Release signing reads `keystore.properties` (storeFile, storePassword, keyAlias, keyPassword). Android only installs
an update over the app if it is signed with the same key, so back up `release.keystore` and `keystore.properties`
and keep them private. Raise `versionCode` in `app/build.gradle.kts` for each update.

The `e2e` build type is the same shrunk code pointed at a mock API on the host (`10.0.2.2:8765`) for emulator tests.
Start the mock with `python3 e2e/mock_api.py requests.log`.

## Code

| File | What it does |
|---|---|
| `Tools.kt` | File, search and shell tools; path checks |
| `Agent.kt` | Conversation loop, approvals, system prompt |
| `Store.kt` | Settings, encrypted API key, saved conversations |
| `MainActivity.kt` | Chat, approvals, settings |
| `PreviewActivity.kt` | Runs the web apps Claude makes |
| `AgentService.kt` | Keeps work going in the background |

If the working folder has an `AGENTS.md` or `CLAUDE.md`, new conversations include it as standing instructions.

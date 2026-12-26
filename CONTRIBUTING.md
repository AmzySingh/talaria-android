# Contributing to Talaria

Thank you for helping. This is a personal project looked after in spare time, so answers can take a while and not every idea will fit.

## Reporting a bug or suggesting something

Use the forms under **Issues**. Before you post a picture or a log, take out keys, addresses and private chats. Security problems go to [SECURITY.md](SECURITY.md), never into an issue.

## Changing the code

Small fixes can go straight to a pull request. For anything larger, open an issue first, so that you don't build something that can't be taken.

What fits: a clear gain for someone using their own Hermes agents from a phone. What doesn't: analytics, services in between the phone and the agent, or anything that makes it easier to approve a command without reading it.

### Set up

- JDK 17 and the Android SDK. The versions are in [app/build.gradle.kts](app/build.gradle.kts) and [gradle/libs.versions.toml](gradle/libs.versions.toml).
- Android Studio, or the command line with `JAVA_HOME` and `ANDROID_HOME` set. `scripts/env.sh` sets both, if you point `JAVA_HOME_17` and `ANDROID_SDK` at yours.

### Check your change

```sh
./gradlew :app:testDebugUnitTest                                # all tests (long)
./gradlew :app:testDebugUnitTest --tests '*ChatListTest'        # one class
./gradlew :app:lintDebug
./gradlew :app:recordRoborazziDebug --tests '*ScreenshotTest'   # draw screenshots again
```

- The tests need no phone and no agent. They run against `FakeHermes` (`app/src/test/java/app/talaria/fake/`), which speaks Hermes's real format and can drop the connection, restart or answer with errors.
- A fix comes with a test that fails without it.
- To show that something does *not* happen, let time pass with `Quiet.pass(ms)`, or `compose.quiet(ms)` with a screen up: it ends early once nothing is under way. `Thread.sleep` is for when the time itself is the point.
- If the behaviour changes, change [docs/SPEC.md](docs/SPEC.md) with it. For sending, [docs/SENDING.md](docs/SENDING.md) is the rule book.
- If a screen changes, draw its screenshot again and look at it.
- Text in the app is plain English: say what happened and what to do next.

### Finding your way

| Folder in `app/src/main/java/app/talaria/` | What is in it |
|---|---|
| `api/` | The Hermes client and its data |
| `run/` | Following a task: events, reconnecting, sending |
| `chat/`, `history/`, `markdown/`, `links/` | What a chat shows |
| `data/` | What is kept on the phone, and the encrypted keys |
| `notify/`, `home/` | Notifications, widget, tiles |
| `ui/` | The screens |

Numbers such as `#159` in the code and the docs come from the private tracker Talaria was first built with. They don't match issues here. "The owner" means the person using the app.

### Pull requests

Keep one change per pull request, and fill in the form. The checks must be green. Your contribution is taken under the [Apache License 2.0](LICENSE), like the rest. AI help is fine, as long as you have read, run and understood what you send.

## Releases (maintainer)

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`, and add the version to [CHANGELOG.md](CHANGELOG.md).
2. `./gradlew :app:assembleRelease`. The signing key stays outside the repo: the build reads `~/.config/talaria/signing.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`), or the file `TALARIA_SIGNING` names. Without it the APK is unsigned.
3. Run the [phone checks](docs/PHONE-CHECKS.md) on the release's pull request. All six must pass.
4. Make a GitHub release with the tag `vX.Y.Z` and attach the APK.

Always use the same key: with another one, people have to uninstall the app before they can update.

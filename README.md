<p align="center"><img src="docs/images/icon.svg" width="96" alt=""></p>
<h1 align="center">Talaria</h1>
<p align="center">A native Android app for your own <a href="https://github.com/NousResearch/hermes-agent">Hermes Agent</a>.<br>
Start long tasks from your phone, follow every step, and approve what needs a yes.</p>
<p align="center">
<a href="https://github.com/AmzySingh/talaria-android/actions/workflows/ci.yml"><img src="https://github.com/AmzySingh/talaria-android/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI"></a>
<a href="LICENSE"><img src="https://img.shields.io/badge/licence-Apache--2.0-blue" alt="Licence: Apache 2.0"></a>
<img src="https://img.shields.io/badge/Android-10%2B-3ddc84" alt="Android 10 or newer">
</p>

| Your chats | A finished task | An approval | Scheduled jobs |
|---|---|---|---|
| <img src="docs/screenshots/01-chat-list.png" width="200" alt="The chat list, with chats from two agents"> | <img src="docs/screenshots/02-chat-done.png" width="200" alt="A finished security check, with findings by severity"> | <img src="docs/screenshots/08-approval.png" width="200" alt="A card asking whether a command may run"> | <img src="docs/screenshots/23-scheduled.png" width="200" alt="Scheduled jobs and how each last run went"> |

Talaria is named after the winged sandals of Hermes. It is an independent, unofficial app, not made or endorsed by Nous Research.

## What it does

- **Several agents in one app.** Pick the agent and the model for each chat.
- **Built for long tasks.** Lose the connection and it picks up where it was. You see each step, the plan and the files changed. Helpers that work on after a reply are shown too, and their report comes into the chat.
- **You stay in charge.** Approve or deny commands, answer questions, add to a running task or stop it. A command can only be allowed once you have seen the end of it.
- **Tells you when it matters.** Notifications, a home-screen widget and Quick Settings tiles show what needs you.
- **Files.** Attach pictures, PDFs, Office documents, e-books and text files, or share them in from another app.
- **Scheduled jobs.** See, make, change, pause and run your agent's jobs, and read their results.
- **Made for reading.** Tables, code, sources with their real addresses, an outline for long replies, ten colour themes, and a two-pane layout on tablets.

The [user guide](docs/USER-GUIDE.md) covers all of it, and [docs/screenshots](docs/screenshots/) has more pictures.

## What you need

- A phone or tablet with Android 10 or newer.
- At least one [Hermes Agent](https://github.com/NousResearch/hermes-agent) of your own with its API server switched on. Talaria is tested with Hermes 1.0.0, 1.0.8 and 1.1.1.
- An HTTPS address for it that your phone can reach. [Tailscale](https://tailscale.com) with `tailscale serve` is the easy way, and keeps your agent off the public internet.

Talaria is only the app. It comes with no agent, model or account.

## Install

Talaria is not on the Play Store.

1. On your phone, open the [latest release](https://github.com/AmzySingh/talaria-android/releases/latest) and download the file ending in `.apk`.
2. Open it. Android asks to allow installs from your browser or Files app: allow it.
3. Tap **Install**.

To update, install the newer file over the old one. Your agents and keys stay.

<details>
<summary>Check that a download is genuine</summary>

Every release is signed with the same key. `apksigner verify --print-certs talaria-*.apk` should show this SHA-256:

```
9bb787968ee7a6b6a9a039681cd75e49575870f4757ec4e070b462be61c9f336
```
</details>

## Connect your agent

You need the agent's **address**, for example `https://agent.example.ts.net:8443`, and its **API key**: `API_SERVER_KEY` in the agent's environment, often in `~/.hermes/.env`.

1. Tap **Add your first agent**.
2. Enter the address, the key and a name.
3. Tap **Test connection**, then **Save**.

If it can't connect, check that Tailscale is on and that the address opens in your phone's browser.

## Privacy and security

- **No middleman.** The app talks only to the agents you add. No analytics, no ads, no crash reporting.
- **Your chats live on your agents.** The phone keeps your settings, a copy of recent chats, the pictures you sent (up to 100 MB), and what you make in the app.
- **Keys are encrypted** with a key held by the phone's own key store, and sent only to the agent they belong to.
- **HTTPS only** in released versions. Nothing goes into Android's cloud backup.
- **App lock** with your fingerprint or screen lock, if you want it.

> [!WARNING]
> An agent's API key can run commands on that agent's machine. Treat it like a password.

Found a security problem? Please report it privately: see [SECURITY.md](SECURITY.md).

## Build it yourself

You need JDK 17 and the Android SDK. Android Studio can open the folder as it is.

```sh
git clone https://github.com/AmzySingh/talaria-android.git
cd talaria-android
./gradlew :app:assembleDebug        # the app: app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest    # the tests: no phone or agent needed
```

It is Kotlin, Jetpack Compose and Material 3, with OkHttp and kotlinx.serialization. The tests run against a small fake Hermes that is part of the project. [CONTRIBUTING.md](CONTRIBUTING.md) has the rest.

## More to read

| | |
|---|---|
| [User guide](docs/USER-GUIDE.md) | Everything the app can do |
| [Changelog](CHANGELOG.md) | What changed in each version |
| [Specification](docs/SPEC.md) | How each part behaves, and the Hermes API it uses |
| [How sending works](docs/SENDING.md) | Why a message is never lost or sent twice |

## Contributing

Bug reports, ideas and small fixes are welcome. Please read [CONTRIBUTING.md](CONTRIBUTING.md) first. This is a personal project, so not every request will be taken on.

## Licence

[Apache License 2.0](LICENSE). The bundled fonts, Inter and JetBrains Mono, are under the SIL Open Font License ([docs/licenses](docs/licenses/)).

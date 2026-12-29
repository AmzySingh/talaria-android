# Talaria for agents

Android app (Kotlin, Compose, one module) for chatting with your own Hermes agents. A thin client: chats live on the agent, the phone keeps
settings, encrypted keys, a cache and unsent words. "The owner" is the person using the app.

## Read before you change
- **What a screen or feature must do** → its section of [docs/SPEC.md](docs/SPEC.md). Long: find it by heading (`grep -n '^#' docs/SPEC.md`), and change it with the behaviour.
- **Anything between tapping Send and the agent having it** (sending, queue, Undo, retry, adding words, answers) → [docs/SENDING.md](docs/SENDING.md), whole. It is the rule book.
- **Scripts on a real Android**, `scripts/phone-checks/` → [docs/PHONE-CHECKS.md](docs/PHONE-CHECKS.md).
- **Set-up, test commands, pull requests, releases** → [CONTRIBUTING.md](CONTRIBUTING.md).

## Safety rules
Each has tests; keep them true in every change.
- One message is sent once. If it isn't certain that it arrived, the app says so; it never says "not sent".
- An answer to an approval goes to the exact prompt that was on screen. Deny is one tap. Nothing is ever allowed from a notification.
- App lock covers content everywhere: screens, notifications, widget, tiles.
- Keys and saved text are encrypted. Release builds speak HTTPS only. Nothing goes to a third party.
- Agents differ in version: ask `/v1/capabilities`, never the version number or the agent's name.

## Where things are
Packages under `app/src/main/java/app/talaria/`:

| Looking for | Start at |
|---|---|
| What is created once and handed around | `AppGraph` (wiring only) |
| One open chat: opening, history, sending | `chat/ChatModel`; its parts have their own files beside it (`ChatChoice` the model picked, `SendPlan` what Send will do, `OwnWords` typed answers) |
| One task: send, follow, reconnect, finish, stop | `run/RunTracker`, with `RunFollower` (the event stream) and `RunReducer` (events → state, pure). `RunRegistry` holds them all |
| What a reply's saved rows become on screen | `history/Transcript` |
| Requests and their JSON | `api/HermesClient`, `api/Dto` |
| What is stored, and moving old data on | `data/AppStore` |
| Which notification is shown when | `notify/TaskNotices`; `notify/Notifier` builds them |
| The chat screen | `ui/chat/ChatScreen` → `Conversation` (the turns), `Composer` (the box), `AboveComposer` (cards over it), `ChatOverlay` (sheets) |
| Reading place while a reply grows | `ui/chat/ReadingPlace`, `ui/chat/ChatScroll` |
| Shared rows, switches, page tops | `ui/common/Widgets` |
| Colours | `ui/theme/Palette`, always through `T.name`: `PaletteTest` refuses a colour written in a screen |

## Tests
`app/src/test/java/app/talaria/` mirrors the packages. A class is named after its feature: look for the feature's class before you make a new one.
- A screen test extends `UiTest` (phone, compose rule, fake agents, `until`, `idle`). Read it first; add a helper there once a second class needs it.
- `has(text)` and `canReach(tag)` see what a person can reach; `drawn(text)` and `hasTag(tag)` also see what is covered. "Nothing shows behind the app lock" needs the first two.
- `FakeHermes` is the agent: a real local server that can drop the connection, restart, or refuse. New agent behaviour goes there, in Hermes's own wire format.
- Prove a rule once, as close to the code as you can: a pure function in a unit test, and one screen test that it is wired up.
- Something that must *not* happen: `Quiet.pass(ms)`. Something that must: `until { }`.
- Run the classes you touched (`--tests '*NameTest'`). The whole suite takes over half an hour on one machine: leave it to CI.

## Gotchas
- `testDebugUnitTest` retries a failed test twice, and CI fails when too many pass only on a retry (`scripts/flaky.py`): a flaky test is a failing one.
- `AppGraph` and `ChatModel` pass lambdas to parts made above what the lambdas use. Property order there is initialisation order.
- Test tags are used by tests and by the phone scripts: renaming one means `grep -rn` in `scripts/` too.
- New test classes are dealt to CI's parts by `scripts/ci/test-times.txt`; a class that isn't listed still runs.

## Style
- One job per file, named after it. Past about 500 lines, look for the second job.
- Lines up to 140 characters, one statement per line. Older code is denser: tidy what you touch, in the same change only if it stays easy to review.
- A comment says why (a race, an Android or Hermes quirk). What changed when belongs in git.
- Words on screen are plain English: what happened, and what to do next.

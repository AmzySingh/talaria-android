# How Talaria sends (1.6)

The one description of it. Code, tests (`SendFindingsTest`, `SendMachineTest`) and reviews go by this. What the agent does was proven in tests against a real Hermes.

## Four rules

1. **One owner.** Words and attachments belong to the box or to one message, never to both and never to neither: on screen and in storage. They change hands in one write (`Drafts.move`; from the queue to the next message: `replaceRun`).
2. **One key, one task.** A message has one key for its whole life. It goes out again only with that key, with the same content (the model, level and Fast too: only one that surely never left is tried again with what its chat shows by then, 1.12.5), to the same address, and only while the agent certainly still knows the key (24 h): 23 h after the first attempt that may have arrived, on the phone's running clock (sleep included). Looked at directly before every attempt. After a restart of the phone, or without that record, it counts as over. A changed clock changes nothing.
   - **Fresh-key exception — concurrent context compression (1.11.3, #181):** only when a freshly submitted run (never a restored run) reaches terminal `failed` with `Why.Compressing` and **zero** observed work, accepted steer, prompt, stop, or incomplete/truncated event history (`RunUi.cleanlyDeferred`), Talaria rotates to a fresh idempotency key after a calm backoff pause (6 retries over ~150 s) and resends the exact same message, quote, attachments, model, provider, effort, and instructions to the same agent address and session. Before any retry posts, exact attachment bytes are re-persisted to `AttachStore` so lost responses, manual same-key retries, and process restarts remain recoverable under Rules 2–4. Cancelling participates in the same `stopLock` acceptance handshake as Stop and persists stop + notice-suppression intent across failed-send recovery and restart: aborts before HTTP (including across `mayHaveLeft()`'s persist), or stops the admitted retry run once identified. Duplicate empty user rows strictly after a confirmed pre-send history boundary (persisted alongside deferral count across recovery/restart, failing open when the boundary cannot be proven) are collapsed to one logical turn without hiding legitimate repeated messages.
3. **"May have arrived" is one fact** (`RunTracker.posted`), saved before the first byte can leave, and taken back only by a certain refusal.
4. **Uncertain is never "Not sent".** "Not sent" only when it can't have arrived. Otherwise "May have arrived".

## Certain refusals of `POST /v1/runs`

Everything that isn't here may have arrived: any other status or code, a time out, a lost connection, an answer that can't be read. A status counts only with Hermes's own JSON error in it: something in between can send the same number.

| | |
|---|---|
| no connection made | refused, unknown host, no route |
| 400 | any code, or none |
| 401, 403 | any code |
| 404 | `session_not_found`, or none |
| 409 | `permission_denied`, `not_found` (the chat is gone) |
| 413 | any code |
| 429 | `rate_limit_exceeded` |
| 503 | `runtime_draining`, `gateway_draining` |

And only if no earlier attempt of the same message may have arrived.

## Undo send (1.8.22)

Per agent, off by default (the agent's screen). Send waits 5 s first, showing "Sending in N s · Undo". It isn't a state of a message: the words stay the box's (on screen, read-only, and in storage) until the wait is over, then the ordinary send runs, as if Send had been tapped then. Undo, leaving the chat, or the app being killed leave them in the box, unsent. If the box changed meanwhile (words shared into it; files aren't taken meanwhile, SPEC 7.16), nothing is sent and it says so. The wait is timed in real time.

## Removed, and Undo (0.0.6)

For three: the X on the waiting chip, and Dismiss on "Didn't reach the agent in time" and on "Not sent: the task didn't succeed". Not on "This may have been added to the task": those words may be with the agent.

- **Offered only for what storage has let go of**, and only for exactly those words: "Removed", with Undo, for 8 s. If the task had taken them first, nothing was removed: "It had already been sent." (or, kept back at its end, "Not sent, kept below: the task didn't succeed."). Sent, moved, put back or changed by another screen: the card shows what there is now. Not saved: they stay where they are, "Couldn't save. Try again."
- **Meanwhile they belong to nobody.** They are in no storage, only behind that Undo. Its time over, or the app killed: they are gone, as the owner asked, and never sent. So nothing takes that Undo away: another message with a button that comes meanwhile (a chat archived, a new title) is said without its button.
- **Undo puts them in that chat's message box**, after what is there, in one write, as "Take back and edit" does. Never back in the queue, never sent, never into the answer to a question. It goes by the chat, not by the screen: also after leaving it, and if a new chat got its id meanwhile. The chat or the agent is gone: nothing is written.
- **Never into a message on its way.** A send that waits for its own Undo is taken back first. One that is being saved is waited for, up to 3 s, and the words come into the emptied box after it. Longer, or it can't be saved: "Couldn't save. Try again.", and Undo stays, for 8 s more. A write that doesn't go through leaves the box as it was, with what was typed meanwhile: the words are never in the box and behind Undo at once.
- **Once.** A second tap does nothing. A second one removed within the 8 s joins the first ("2 messages removed"), and Undo brings all back in the order they were removed.

## A button of an answer card (0.0.4)

Only with "Answer cards" on in App settings; off, there are no buttons, and nothing below happens. (One thing is the same whatever the switches say: a block that holds only a suggestion, see [below](#a-suggestion-in-the-empty-box-005), is never shown.) A card (SPEC 7.5b) stands at the end of a reply. A tap on one of its buttons makes a message of the button's words, exactly as they are written there. What an agent writes can come from a page it read, so:

- **It always waits 5 s first**, whatever the agent's own Undo setting says: "4 s · Undo" in the button itself, in real time. Until then the words are only on the card: nothing is saved, and nothing has to be put back.
- **The box is not touched.** What is typed and attached there is neither sent nor changed, before, during and after.
- **It is a message of its own or nothing.** It never goes into a task and never waits behind one, also when that task got in at the last moment: then nothing is sent, and it says so.
- **Only while all of this is true**, looked at for the tap, all through the wait, and once more under the lock every message starts under: the switch is on; it is the newest reply of this chat, with the same words, finished and not stopped, failed or cut off, and in the agent's own history (one that only the phone kept is an offer the agent knows nothing of); the chat isn't a saved copy; no task runs, asks, is being sent or has something queued; no words wait that didn't reach the agent, were kept back or may have been added. If one of these ends during the wait: "Nothing was sent: the chat has moved on."
- **Taken back without a word**, as with Undo send: Undo, leaving the chat, the lock, Find, a sheet or another screen over the chat, the app put away or killed. The buttons can be tapped again.
- **Only while its Undo can be seen** (as with Undo send). Undo wholly out of sight, by scrolling or under the writing desk at its full size: taken back, "Not sent: Undo was out of sight." With part of it in sight it goes on. That is asked of the word "Undo" itself, not of the button around it: in large text it stands under the words, and these can still show without it. "Jump to latest" stays away while a card waits, so it can't lie on Undo. During the wait about a quarter of a second out of sight is let pass (the card can change rows), and about a second before it was first drawn; never at the end: the last look has to see it.
- **Undo works at once, always**: as the finger comes down on it, also straight after the tap and while the chat still glides after a flick. Lifting that finger presses nothing, though the button is there again under it. So a scroll that begins on Undo takes it back as well, without a word: the buttons can be tapped again. The half second a card has to stand still is only for a tap that sends.
- **One waits at a time.** Send in the box, or another button, does nothing meanwhile and says "A message is about to go. Undo it first." So does a button while the box waits for its own Undo. "Send again", "Send now" and the like take it back first, as they do with the box's.

Once the 5 s are over it is a message like any other, with one key and every rule here. "Not sent" or "May have arrived" is then said of it as of any, and its card counts as answered: the options are words, the one that was said has a tick. Nothing is stored for that: it is the owner's next message in the chat.

## A suggestion in the empty box (0.0.5)

Only with "Suggest what to type next" on in App settings, which has nothing to do with the cards' switch. The newest reply may bring a few words for the empty message box (SPEC 7.5b). **A suggestion never sends anything.** Space or a tap on "Space to use" makes the words the draft, if the box is still empty and the suggestion still stands at that moment; from then on they are the box's words like any others, and go only when Send is tapped, by every rule here. Until then they are only drawn: they are no draft, nothing is stored, and Send stays faded.

## A message: states

| State | Words | On screen | May go out | Kill |
|---|---|---|---|---|
| in the box | box | box | on Send | the box (typing is saved 0.3 s later) |
| being moved (Send tapped) | box, until the one write; then the message | the box; nobody sees a message yet | no | the box, or a message that has never left |
| saved, not posted | message | "Sending…" | yes, by itself | goes out by itself; if Stop was tapped: failed, certain, and a tap sends it (that Stop is over) |
| saved, and the chat's own model isn't known yet (1.12.1, #204: the chat was opened by its id alone, and written in before the agent's record of it was in; or queued there behind a task whose picked model the agent then refused for the chat; or the phone closed the app before the agent had answered a pick in it, 0.0.9: then also one that surely never left and is tried again, or was queued) | message | "Sending…" | once the agent has said the model (`GET /api/sessions/{id}`, tried as often as any send, 10 s each time, and its list of models if the phone has none, 10 s, for the provider: without it none is named); then as above, with that model, saved in the write before the first post so that a repeat is the same request. The agent names none, or has no record of the chat: the last-used model. No answer: failed, certain, and a retry asks again | asked again, then goes out by itself |
| posted, no answer | message | "Sending…" | same key, by itself | repeated with the key; too old: failed, uncertain |
| accepted, run id not saved | message | working | no | repeated with the key: the same run |
| accepted, saved | the agent | working | never | followed |
| failed, certain | message | "Not sent · Tap to retry", Put back | on tap | the same |
| failed, uncertain, key good | message | "May have arrived · Tap to try again" (done once), Put back (asks to check the chat) | on tap, same key | the same |
| failed, uncertain, key too old or address changed | message | "May have arrived. Check the chat.", Put back | never with this key | the same |
| waiting in the queue | the running task's record | chip; its X removes what it shows, not what is being queued behind it, once that is saved (can't be: it stays, "Couldn't save. Try again."), with [Undo](#removed-and-undo-006) | when the task ends, in one write | the same |
| "Didn't reach the agent in time" (`pending_steer`) | its own record, per chat, saved in the one write that ends the task (1.9.4), or with the hand-over to a queued message if that is written later; screens only read it, so words that couldn't be written (a full phone) aren't shown until they are: the task's record stays then, and the next start brings them back with it, and Dismiss takes away those words, not newer ones | the words, Send now, Dismiss (with [Undo](#removed-and-undo-006)) | only on Send now, and only once: it becomes a message in one write, and whoever comes second finds it gone or changed since | the same |
| Kept back: queued "If it succeeds" and the task didn't (1.10.1, #108) | in a map of their own (`held_v1`, by chat), saved in the one write that ends the task (after any kept back before), or, if the task had already ended when Send was tapped (the undo wait), in the one write that empties the box | "Not sent: the task didn't succeed", the words (a tap reads them all), Send now, Edit, Dismiss (with [Undo](#removed-and-undo-006)) | only on Send now, once, as above (after a task running by then, never into it); Send now and Edit take them only if they are still exactly what the card shows (more kept back since: the card shows it all, nothing moves); Edit moves them into the box in one write | the same |
| put back | box, in one write | box | on Send, as a new message | box or message, never both |

## A message: events

| Event | being moved | saved, not posted | posted, no answer | accepted |
|---|---|---|---|---|
| Send again, other screen | nothing: that box is gone | – | – | steers or queues |
| Send of the next words, same screen | they stay in the box until the write is done, then go after this message, in the same chat (queued behind its task); if it couldn't be saved, neither goes and both are in the box. Tapped again, the box goes as it is then; changed since the last tap, it stays and says so | queued behind its task | the same | steers or queues |
| another message doesn't reach its task while one still waits under "Didn't reach the agent in time" | – | – | – | both wait there, the older first. Send now takes them only if they are still exactly what the card shows: if more came since, nothing goes and the card shows it all |
| typing, Put back meanwhile | the box isn't the one that was sent: nothing is sent, nothing lost | – | – | – |
| Stop | – (there is nothing to stop yet) | failed, certain | repeated with the key until there is a run, then stopped; no answer: failed, uncertain | stopped |
| answer lost, time out, 408, 502, 504, any other 5xx, unknown 4xx, unreadable answer | – | becomes posted | repeated with the key; gives up: failed, uncertain | – |
| certain refusal | – | failed, certain | only if no earlier attempt may have arrived; otherwise failed, uncertain | – |
| 409 key conflict | – | – | failed, uncertain | – |
| phone asleep, or any pause, between two tries | – | – | age looked at again before the next | – |
| storage full | nothing moves, says so | not posted: failed, certain | goes on in memory | goes on in memory |
| storage full, then free, then a kill | box as it was | message as it was saved | repeated with the key | repeated with the key: the same run |
| new chat: another agent chosen | not possible until it is saved | – | – | – |
| new chat gets its id | – | only a message of the agent that is shown gives it to the chat | the same | the same |
| Stop and archive, with words in the queue | – | – | – | they come back to the box in one write first; if that fails, nothing is stopped |
| Put back or thrown away while a write of it is on its way | – | it waits for that write, then goes, with the finished task it was queued behind | the same | – |
| chat deleted, agent removed | words go | go | go | go |
| agent's address changed | – | failed, certain: on the owner's tap it goes to the new one | failed, uncertain | not followed, stopped or answered through the new address |
| 23 h, phone restarted | – | goes out (it has never left) | failed, uncertain | – |

## Every request the app makes

What a lost answer (or any answer that proves nothing) means, and what the screen then says. "Repeatable": doing it twice is doing it once.

| Request | If it was done and the answer is lost | What the app does | What it says |
|---|---|---|---|
| ask for the chat's own model before a send, `GET /api/sessions/{id}` | – | repeatable. Gives up: the message has never left | "Not sent" (true) |
| create chat, `POST /api/sessions` with our id | an empty chat exists | repeated with the id: `session_exists` = done. Gives up: the message has never left | "Not sent" (true). An empty chat can stay on the agent |
| lock model, `POST …/model` | locked | repeatable; every run names its model anyway | in a send: nothing. Picked by hand: the old model shows again and the error is told; the next message uses what is shown |
| start, `POST /v1/runs` | running | above | above |
| add to a running task, `POST …/steer` | the task has the words | **never repeated: no key** | "This may have been added to the task" (below) |
| stop, `POST …/stop` | stopping | repeatable: asked twice, a 409 `not_found` (not there yet) again for a moment; the status decides | "Couldn't reach … Try again."; the live line shows what is true |
| approval and question, `POST …/approval`, `…/clarify` | answered | names one prompt of one run: a second answer to it is refused, never taken for another | card stays, "Couldn't reach … Try again."; if it had arrived: "That was already answered". An own-words answer is kept |
| continue after a restart, `POST …/resolve-unknown` | resolved | names one admission: repeatable | "Couldn't reach …"; the status decides |
| job: pause, resume, run now | done | **never repeated**; Run now is held back for a while, from before it is sent | "may have been asked for"; the list is read again and decides (SPEC 7.12) |
| rename, pin, archive, unarchive, `PATCH` | done | repeatable (the HTTP layer may repeat it) | "Can't reach …"; the next refresh shows what is true. Archive: the row comes back until then |
| stop and archive | either half | archives only once the agent confirms the stop | says which half isn't confirmed |
| delete chat, `DELETE` | gone | repeatable: 404 = gone | "Can't reach …"; nothing is removed from the phone until the agent says it's gone |
| copy chat, `POST …/fork` | **a copy exists, and the original is marked ended** | never repeated by itself | says that a copy may have been made |
| push (parked) | – | repeatable | – |
| reading anything | – | repeatable | "Can't reach …" / "Showing saved …" |

## Adding words to a running task

No key and nothing to ask afterwards, so: **posted at most once**, never retried or repeated by the app, the HTTP layer or a restart, and never turned into a new message by itself. One state, part of the chat's own box record (`ChatDraft.additions`), so it changes hands in the same one write as everything else, and goes with the chat and the agent. One owner: `Drafts.add`.

| State | Words | On screen | Posted | Kill |
|---|---|---|---|---|
| in the box | box | box | no | the box |
| on its way: saved as an addition, then posted | addition | nothing yet | once | may have been added |
| added | the task, and the phone's list of added messages | a message in the chat, "Not read yet" until the agent has read it (SPEC §7.8) | never again by itself; only if the task ended and Hermes surely doesn't have it: "Didn't reach the agent in time. Send now?" | the same |
| refused for certain (list below), or no connection was ever made | box, in one write, before what was typed since | "Not added. Your text is back in the box." | never again by itself | box or addition |
| anything else | addition, until dismissed | under its task: "This may have been added to the task. Check its answer.", the words, Copy, Dismiss | never again | the same |

| Event | |
|---|---|
| storage full | nothing is posted, the words stay in the box |
| the box changed since the tap | nothing is posted |
| no run id yet, or "When it's done" / "If it succeeds" / "Add to what's waiting" chosen (WRITE-2: for these words and that task only; tapped as the task ends, it goes after whatever runs then, or by itself, never into a task) | the queue, in one write |
| over 65,536 characters (code points: Hermes cuts more without a word) | nothing is posted, the words stay in the box, the choice moves to "When it's done" |
| storage full after it was posted | stays as "may have been added", which is never wrong |
| the task ends between tap and post | what the agent answers decides; unclear: may have been added |
| Stop at the same moment | the two don't know of each other; the rules above hold |
| agent's address changed | not posted: back in the box |
| that task's own end reports `pending_steer` with exactly these words, and there is only one such addition to it | it didn't get there: the notice goes, the words are in "Didn't reach the agent in time" |
| the chat's history has these words, as whole lines, in a row Hermes marked as added, newer than the send (1.12.4) | it did get there: the notice goes, it is that message in the chat |
| the answer "accepted" comes after that end, which gave these words back, alone or with others | it didn't get there: no notice, the words are in "Didn't reach the agent in time", once |
| two of them unsure with the same words, the app closed before it had seen that end, or right then, or anything less clear | the notice stays |
| chat deleted, agent removed | goes |

Certain refusals of `POST …/steer`, only with Hermes's own JSON error: 400 `invalid_steer_input`; 401; 403; 404 `run_not_found`; 409 `run_not_accepting_steer`, `steer_not_accepted`, `permission_denied`; 413; 429 `rate_limit_exceeded`; 503 `runtime_draining`, `gateway_draining`.

## Attachments

They are part of the box (`ChatDraft.files`) and of the message (`ActiveRun.files`) like the words are, so they change hands in the same one write, and every rule above holds for them. Their bytes are beside, encrypted (SPEC 7.16). What is added:

| | |
|---|---|
| being read | belongs to an `Importer.Job`, which alone knows its draft (it moves along whenever the box does: a new chat gets its id, a left-over box is taken up). Until it's done, Send does nothing and another agent can't be chosen |
| attached | only once the box with it has been saved; it is being read until then. Not saved: it isn't attached, its bytes go, and it says so |
| taken off | only out of the box. What has gone with a message meanwhile stays that message's (also if another screen still shows it). Its bytes go (here, and when a chat or an agent is removed, after that is saved) when no box and no message refers to it, in storage or in the app, looked at while nothing can change hands |
| attached in a new chat | another agent can't be chosen until they're taken off |
| the box at the tap | words and attachments exactly as they were, or nothing happens |
| a task is running | not sent, added or queued: they stay in the box, and it says so (a task drops them without a word; the queue carries words only) |
| one is gone from the phone | nothing is sent, and it says which. In a message that was saved: certain if it has never left, else it may have arrived |
| 202 for a repeat | the run is looked up first: it can be one that was then refused. Not there: may have arrived |
| the bytes go (a picture's file is moved to the pictures kept for the chat instead, since 0.0.9: SPEC 7.16; whether that works changes nothing here) | once the run id is saved; if that couldn't be saved, when the task is over (also if a queued message takes its place); when it's thrown away; with the chat or the agent |
| leftovers of a kill | swept at the next start: what neither a draft nor a message refers to, both seen in one snapshot of the storage, and only what is older than that start. A draft or a message that can't be read (damaged, or saved by a newer version) keeps what it names in a `files` list; one that isn't JSON at all names nothing (1.9.4) |
| put back | they come along |

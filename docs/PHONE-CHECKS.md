# Phone checks

Checks on real Android, in an emulator, with a fake agent. Each script runs on Android 14 and Android 16 (`desk1110`, `sideways1125` and `colours17` on 14 only), starts on the release before, and updates to the new version (`settings002`, `backinfront1125`, `sideways1125`, `helpers1125` and `docs1123` are first installs). They run on GitHub's machines, side by side, only when asked, and take about an hour.

| Script | What it looks at |
|---|---|
| `send151` | Sending, also without a connection and on a full phone |
| `attach16` | Attachments |
| `approvals183` | Approvals: Deny, "Write it myself", needs you |
| `title002` | The chat's name at the top |
| `list1115` | The chat list, notices, and asking another agent |
| `approve1122` | Long approvals, missed ones, a restart |
| `ask1124` | Failed tasks, questions, and the message box |
| `signature1110` | The agents' marks, and sliding up from New chat |
| `chatlist1120` | The chat list: its menu, search, filters, and what waits, works or was missed on top |
| `write1125` | Writing: now or later, the large box, the model and thinking level |
| `reading1122` | Reading a long reply: where it opens, its steps, the outline, a table |
| `added1124` | A message added to a running task |
| `settings002` | The first agent's form, names of icons, a shared picture, Run now |
| `desk1110` | An approval pulled up over the chat (Android 14 only) |
| `format12` | A draft and a message on its way through an update, sources, archiving |
| `look003` | The look Lilac, reply cards, and the light on the message box's edge |
| `calm003` | The calmer new chat and chat list |
| `writingdesk1110` | The large message box, pulled up and down |
| `notify132` | A switch for each kind of notice, and Android's own choices kept through an update |
| `quick1120` | A new chat from the held app icon, and a question answered from its notice |
| `notices1123` | What a locked phone shows of a notice |
| `backinfront1125` | Back in the app, a notice goes and the chat is read |
| `cover0010` | App lock on: the card in the recent apps is empty, also straight from the app, and straight back all is as it was |
| `helpers1125` | Helpers that work on after the reply, also with the app closed |
| `sideways1125` | The phone on its side, with a helper out and words in the box (Android 14 only) |
| `jobs1123` | Scheduled jobs, Get more from Talaria, and what the widget and the tile open |
| `wings002` | The wing in the app and on the home screen, and an approval that comes gently |
| `widget1111` | The widget from the home screen's own list, and the tile, also with the app lock on |
| `share15` | Words shared from another app, the app lock, search, Tailscale off |
| `project1111` | Projects: two agents' chats, and words sent across |
| `colours17` | Every look, on a light and a dark phone, and no other colour at the start (Android 14 only for now) |
| `docs1123` | PDFs, Word and Excel, shared and picked |
| `next0010` | Next to read, Mark as read, a chat at work isn't deleted, "Still right", and what the release before left on the phone |
| `next0011` | A notice for each approval (also from before the update, and with the app closed by Android), Undo offered again, the large box down and up, hidden text in a sheet, Job results from a job, a reply as it is written, a tablet's width |
| `next0012` | Chats from Telegram and the terminal in the chat list: after an update, opened and back at the same height, held, copied, without a network, behind the app lock |
| `next0012b` | A file change in colour: left waiting through the update, Allow only at its end, another change under a resting finger, cut, several files; and the six small movements with Android's animations on, off, and cut short |

`scripts/phone-checks/list.txt` says which scripts run, and on which Android.

## Before a release

1. The release pull request must have its new `versionCode` and `versionName`, and be up to date with `main`.
2. Put the label `phone-checks` on it:

   ```sh
   gh pr edit <number> --add-label phone-checks
   ```

   For a branch without a pull request: `gh workflow run phone-checks.yml --ref <branch>`.
3. Wait for **phone checks result**. It is green only when every job of the list passed, and red when one failed, was cancelled or didn't run. Open it to see the version, the commit and the release it updated from.
4. A new commit is not checked by itself. Take the label off and put it on again:

   ```sh
   gh pr edit <number> --remove-label phone-checks && gh pr edit <number> --add-label phone-checks
   ```

5. Before publishing, see that what you release is what was checked. Both must give the same line, the *git tree* in the result:

   ```sh
   git rev-parse '<commit in the result>^{tree}'
   git rev-parse '<release commit>^{tree}'
   ```

It isn't a required check: nothing stops a merge without it.

## When it is red

- Open the red job. Its last line starts with `RESULT` and names the steps that failed. Screenshots, the script's words and, after a failure, the phone's log are under *Artifacts* on the run's page, each attempt by itself, for **1 day**. Copy them down first if you need them longer: `gh run download <run>`. A job that passed keeps none.
- Nothing is tried again by itself. The line `STOPPED outside the app` means the emulator or its network let the check down. Then *Re-run failed jobs* is fine, once: the result says it was a second attempt. It works for 1 day, while the builds are kept; after that, start afresh with the label. Write in the pull request why.
- `No release tag has a version code below …` means the version hasn't been raised yet.

## What it doesn't check

Both apps are test builds with a throwaway key, because the release key never comes to GitHub. So updating the really signed app still has to be tried on a phone.

Android 16 is never really turned sideways: that can crash it in this emulator. `approve1122` gives it a wide screen instead; `title002`, `look003` and `calm003` leave it out there, and `desk1110` and `sideways1125` run on Android 14 only.

`colours17` isn't in the list for Android 16 yet. There its recording also shows the app while it hides itself from pictures, and on a slow start it now and then caught a short dark moment between the start picture and the chat list. Once that is settled, add `36.1` to its line. Android 14 can't record that moment, so there it is left out, with a NOTE in the log.

## Changing a script

They are in `scripts/phone-checks/`, and this is the only copy that is kept up to date. Whoever changes a screen changes its script in the same pull request, and tries just that one on the branch:

```sh
gh workflow run phone-checks.yml --ref <branch> -f script=<name>
```

Its result is called **phone checks, one script only**: it says nothing about the others and doesn't stand for the whole set. The version must be higher than the last release's here too.

Some scripts use another one's helpers (`quick1120`, `notify132`, `notices1123`): after a change there, try those too (`grep -l "import .*<name>"`).

A new script goes into `list.txt`. It counts once it has passed twice in a row on each Android it runs on. No script loses a check just to turn green.

Everything here is public, the logs and screenshots of each run too: use made-up names only.

## It stays free

- **Standard machines only** (`ubuntu-latest`). They cost nothing for a public repository; larger ones always do.
- Files are kept for 1 day: the two builds, and the pictures and logs of a job that failed. A pass leaves only its short result.
- These checks read the build cache but never add to it.

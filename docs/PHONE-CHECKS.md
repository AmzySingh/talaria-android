# Phone checks

Three checks on real Android, in an emulator, with a fake agent: sending (`send151`), approvals (`approvals183`) and attachments (`attach16`). Each runs on Android 14 and Android 16, so there are six. They start on the release before, then update to the new version. They run on GitHub's machines, only when asked, and take about half an hour.

## Before a release

1. The release pull request must have its new `versionCode` and `versionName`, and be up to date with `main`.
2. Put the label `phone-checks` on it:

   ```sh
   gh pr edit <number> --add-label phone-checks
   ```

   For a branch without a pull request: `gh workflow run phone-checks.yml --ref <branch>` (once this workflow is on `main`).
3. Wait for **phone checks result**. It is green only when all six passed, and red when one failed, was cancelled or didn't run. Open it to see the version, the commit and the release it updated from.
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

- Open the red job. Its last line starts with `RESULT` and names the steps that failed. Screenshots, the script's words and, after a failure, the phone's log are under *Artifacts* on the run's page, for 7 days, each attempt by itself.
- Nothing is tried again by itself. The line `STOPPED outside the app` means the emulator or its network let the check down. Then *Re-run failed jobs* is fine, once: the result says it was a second attempt. It works for 3 days, while the builds are kept; after that, start afresh with the label. Write in the pull request why.
- `No release tag has a version code below …` means the version hasn't been raised yet.

## What it doesn't check

Both apps are test builds with a throwaway key, because the release key never comes to GitHub. So updating the really signed app still has to be tried on a phone.

## Changing a script

They are in `scripts/phone-checks/`. Everything here is public, the logs and screenshots of each run too: use made-up names only.

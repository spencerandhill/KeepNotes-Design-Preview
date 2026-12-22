# KeepNotes Design Preview 0.19 — quality review

This experimental Apache-2.0 fork of KeepNotes for Nextcloud is based on upstream 1.2.1
(commit 017df7ef0bfba410da1f50db2b006197470a6e2f).
The `design-preview` branch remains the working 0.18 version. The `quality-review`
branch builds a separate revision of the same preview application ID (`com.keepnc.preview`).
Use a test account or a few backed-up test notes for sync and conflict tests.

## Build and test

JDK 17, Android SDK 35. Run `./gradlew testDebugUnitTest assembleDebug`.
The Actions workflow also attempts Android lint, unsigned release build and real
Room migration instrumentation tests on an emulator. Review the actual workflow results.

## Behavior

- Four board styles, persistent search, favorites in a separate section.
- Tap the star on a card; after two seconds the native favorite is saved.
  Tap again before the timer commits to undo the pending change.
- Long-press and drag directly; changes are previewed and saved only on a valid drop.
- Automatic cards sort by creation time, never by last edit. Remembered positions
  in favorites and other notes are independent.
- Choose a note color inside its editor (preview, text and checklist), or from the overview.
- Tap preview text to enter editing. Leaving the editor saves only actual changes.
  Undo restores the entire session, and an interrupted session can be recovered as a draft.
- Synchronization uploads the entire Markdown file, fetching only changed note bodies
  after the first download. Local changes remain queued on failure.
- If the editable text has changed both locally and remotely, keep both versions.
  The local version is saved as a new note with the suffix "(conflict copy)".
  Colors, order and native favorite are reconciled separately when the remote text
  is unchanged. No speculative line-by-line text merge is attempted.

## V1 metadata

See `docs/notes-metadata-v1.md`. The HTML comment is part of the Markdown, not a sidecar
file. Only V1 is recognized; there is no legacy comment migration. Plain Markdown is
accepted. A read or unchanged sync does not add metadata to a file.

## Verification before public PRs

See `docs/quality-review.md` for the acceptance checklist and proposed split.

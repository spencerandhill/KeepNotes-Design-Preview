# Upstream pull-request preparation

Target repository: [maelst-dev/KeepNotes-for-Nextcloud](https://github.com/maelst-dev/KeepNotes-for-Nextcloud).
Target base: release 1.2.2, commit `65682c68b5481791f1424d56bab83249e3a6ff47`.
All branches in this document exist in the user's fork only. No upstream pull
request has been opened. Review the current upstream base again before submission.

## PR 1 — Download only changed note bodies during synchronization

- Source: [pr/incremental-sync](https://github.com/spencerandhill/KeepNotes-Design-Preview/tree/pr/incremental-sync)
- [Diff against 1.2.2](https://github.com/spencerandhill/KeepNotes-Design-Preview/compare/65682c68b5481791f1424d56bab83249e3a6ff47...pr/incremental-sync)
- [Independent CI](https://github.com/spencerandhill/KeepNotes-Design-Preview/actions/workflows/check-contribution.yml?query=branch%3Aci%2Fpr-incremental-sync)

### Suggested PR body

**Problem**

The existing sync downloads all note contents even when only a few notes changed.
This increases bandwidth and latency for larger note collections.

**Changes**

- Keep the initial bulk download for a fresh local cache.
- Fetch the complete note inventory without content; download only new or changed
  documents based on ETag and other exposed summary fields.
- Treat missing ETags conservatively and fetch those documents.
- Bound concurrent body requests; preserve dirty local notes and pending deletes.
- Report failed pushes/deletions as sync failures so the existing worker can retry.
- Validate the inventory and full note responses before applying removals or updates.

No V1 metadata, database schema, UI or app-version changes are included. This
contribution does not change the existing full-text conflict-resolution policy.

**Testing**

Run `./gradlew testDebugUnitTest assembleDebug`. Added tests cover unchanged
inventories, changed/new/deleted notes, download failures, and queued push errors.
A separate CI-only branch runs the same application and test sources without adding
preview build workflows to the actual PR. [CI run](https://github.com/spencerandhill/KeepNotes-Design-Preview/actions/runs/51000044179):
145 unit tests passed, zero failures, and debug APK built.
Real Nextcloud integration testing remains necessary.

**Disclosure**

Implementation and tests were developed with AI assistance, reviewed in the fork,
and must be reviewed by the submitting human author before submission.

## PR 2 — Clear search results before leaving the notes screen

- Source: [pr/search-back](https://github.com/spencerandhill/KeepNotes-Design-Preview/tree/pr/search-back)
- [Diff against 1.2.2](https://github.com/spencerandhill/KeepNotes-Design-Preview/compare/65682c68b5481791f1424d56bab83249e3a6ff47...pr/search-back)
- [Independent CI](https://github.com/spencerandhill/KeepNotes-Design-Preview/actions/workflows/check-contribution.yml?query=branch%3Aci%2Fpr-search-back)

### Suggested PR body

**Problem**

Using Android Back from the search results can leave the note screen instead of
returning to the previous overview.

**Changes**

- Back clears contextual selection first, then exits active search.
- Restore the prior drawer filter, not an unrelated category.
- Cancel pending debounced queries when clearing search so stale text cannot
  reappear after Back.
- Retain the existing upstream toolbar, duplicate-note action and card appearance.

**Testing**

Run `./gradlew testDebugUnitTest assembleDebug`. A view-model test checks selection,
search reset and restoration of the previous category. [CI run](https://github.com/spencerandhill/KeepNotes-Design-Preview/actions/runs/50999350667):
142 unit tests passed, zero failures, and debug APK built. The real system Back gesture
and toolbar collapse should also be checked on a device with and without the IME.

**Disclosure**

Implementation and tests were developed with AI assistance, reviewed in the fork,
and must be reviewed by the submitting human author before submission.

## Remaining review slices — not yet standalone PR branches

| Proposed contribution | Scope | Dependency / preparation needed |
| --- | --- | --- |
| Safe concurrent text changes | Durable edit fingerprint, conflict copy, error reporting, test cases | Build on PR 1; discuss conflict UX with maintainer. |
| Markdown metadata V1 | Leading HTML comment, independent color/order revisions, creation metadata, plain Markdown compatibility | Agree format and merge semantics. See notes-metadata-v1.md. |
| Board improvements | Card styles, permanent search UI, favorite sections and delayed star, drag/drop preview and persistent positions | V1 and search/back foundations. Keep layout visually distinct. |
| Editor improvements | Tap to edit, autosave actual changes, undo session, matched color and recovered drafts | Integrate upstream's new duplicate-note feature with autosave and V1. |

The full 0.19 preview was deliberately kept on the previous upstream base to avoid
changing the user's confirmed working 0.18 version in the middle of QA. Upstream
1.2.2 introduces duplicate-note functionality, new settings and an acknowledgments
screen. The remaining contributions must retain these features. In particular,
duplicating a V1 note must create a new origin/date and clear both placement
reservations rather than copy a logical position from the source note.

Do not submit the whole preview as a single PR. Do not send preview-specific app
IDs, app names, version codes, CI-only workflows or historical test version notes.
Preserve existing licenses and check the maintainer's current contribution rules.

## Known limitations and acceptance

See quality-review.md for the real-device test checklist. A conflict copy avoids
choosing an arbitrary winning text; it is not an automatic line-by-line merge.
The text fingerprint is kept in Room, not in the Markdown V1 header. The web client
must also implement safe concurrent update handling for conflicts where it writes last.

Read-only shared notes are still an important separate acceptance case: the preview
rejects server-side writes to read-only notes, retaining pending edits, but does not
yet disable every editing control in advance. Do not claim this is fully resolved.
Android lint warnings are retained in the CI report, including accessibility
warnings around the custom preview gesture, compatibility / dependency advice,
and existing RecyclerView notifications; evaluate them in the appropriate small
PR rather than suppress them globally. Test with TalkBack and large font sizes.


## Preview verification record

- [Runtime QA run](https://github.com/spencerandhill/KeepNotes-Design-Preview/actions/runs/50999754429):
  206 unit tests passed (zero failures); debug APK built; both Room migration tests passed on Android 15 emulator.
- [Final QA run](https://github.com/spencerandhill/KeepNotes-Design-Preview/actions/runs/51000177439):
  206 unit tests passed, zero failures; debug APK built; both Room migration tests
  passed on Android 15 emulator; Android lint passed with zero errors and 106
  non-fatal warnings; unsigned minified release APK built successfully.
- The previous full lint scan found one error (the preview-only brand-name translation)
  and 106 warnings. The error was corrected without hiding lint checks. The release
  APK was built unsigned/minified, with no signing credentials supplied.

## APK update caveat (preview only)

The two actual CI artifacts have different APK signing certificates (v2 signing
block SHA-256): 0.18 begins `c4f388b8`, 0.19 begins `44ad3f64`. Android requires a
matching signing key to install an update to the same application ID. The
instrumentation migration tests validate the database schema and data, not a
cross-signed APK update. Do not uninstall the current app until all pending notes
and unsaved drafts are backed up. For future preview builds, arrange a persistent
user-owned signing keystore and repository-specific Actions secrets, or use a
separate QA application ID for side-by-side testing. Never commit signing keys or
passwords to Git or send them through chat. The production upstream key remains
the maintainer's responsibility.

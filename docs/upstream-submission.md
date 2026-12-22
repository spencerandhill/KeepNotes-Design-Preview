# Upstream submission — single contribution

The goal is to integrate the improvements into KeepNotes for Nextcloud and stop
maintaining a separate test app. The contributor fork is only a staging area.

- Upstream: [maelst-dev/KeepNotes-for-Nextcloud](https://github.com/maelst-dev/KeepNotes-for-Nextcloud)
- Base: upstream 1.2.2, `65682c68b5481791f1424d56bab83249e3a6ff47`
- [Combined contribution](https://github.com/spencerandhill/KeepNotes-Design-Preview/tree/pr/notes-board)
- [Complete diff](https://github.com/spencerandhill/KeepNotes-Design-Preview/compare/65682c68b5481791f1424d56bab83249e3a6ff47...pr/notes-board)
- [Verification run](https://github.com/spencerandhill/KeepNotes-Design-Preview/actions/runs/51004502075)

GitHub's original repository currently reports `has_pull_requests: false`.
[Issue #22](https://github.com/maelst-dev/KeepNotes-for-Nextcloud/issues/22#issuecomment-7934573806)
shows that a branch shared through an issue can be considered for upstream integration.
The branch can be used as a PR head if pull requests are enabled later.

The contribution keeps the original app name, application ID, release version and
signing configuration. No preview workflow, application ID, signatory secrets,
test-only brand, or historic migration for experimental Markdown metadata is
included. The CI branch differs from the contribution only by a workflow file.

## Proposed issue / PR title

Contribution: note board improvements, portable Markdown metadata and incremental sync

## Proposed message

Hi! Thanks for creating and maintaining KeepNotes for Nextcloud. I've been using
the app with my own Nextcloud instance and have prepared a contribution based on
the current 1.2.2 code. My goal is to use these improvements in the official app,
not to maintain a separate fork.

Since pull requests are currently disabled, would you be interested in reviewing
and integrating the following branch?

- [Source branch](https://github.com/spencerandhill/KeepNotes-Design-Preview/tree/pr/notes-board)
- [Diff against 1.2.2](https://github.com/spencerandhill/KeepNotes-Design-Preview/compare/65682c68b5481791f1424d56bab83249e3a6ff47...pr/notes-board)
- [CI checks](https://github.com/spencerandhill/KeepNotes-Design-Preview/actions/runs/51004502075)

**Overview and interaction**

- Material card styles, per-note colors in the overview and editor, distinct
  favorites and other-notes sections, and a persistent search field. Back clears
  active search and restores the previous overview.
- Direct star toggle with a two-second undo window. Long-press drag-and-drop
  previews a proposed position; only a valid drop writes changes. Sorting
  otherwise uses the creation date rather than the modification date.
  Favorites and non-favorites have separate position reservations.
- Tapping Markdown preview enters the editor. Back saves actual changes
  offline-first, without prompting; Undo restores the pending editing session.
  Drafts remain available for recovery. The existing Duplicate action and its
  confirmation preference are preserved. Duplicates receive a new identity and
  creation metadata instead of inheriting the source note's position.

**Persistence and synchronization**

- Optional [V1 leading Markdown comment](https://github.com/spencerandhill/KeepNotes-Design-Preview/blob/pr/notes-board/docs/notes-metadata-v1.md)
  captures origin, creation/edit/order timestamps, color and logical placements.
  Ordinary Markdown remains supported; no bulk rewrite of existing notes.
- Use the Nextcloud inventory and ETags to fetch changed bodies only. Upload the
  full Markdown document, not a local-only sidecar.
- Conditional updates, independent metadata reconciliation, and a conflict copy
  when both clients have changed text. No guessed line-by-line text merge.
  Sync failures retain queued changes.

The branch was prepared with AI assistance, and the previous test build was used
on my Android device with real notes. This is a broader proposal; please feel free
to review its parts separately. I'm happy to adjust the metadata format and
interaction defaults to your preferences. In particular, replacing save
confirmation / the save button is intentional in this proposal; I understand
that you may prefer to retain the existing optional workflow.

**Validation and remaining limitations**

The [verification run](https://github.com/spencerandhill/KeepNotes-Design-Preview/actions/runs/51004502075)
completed successfully: 222 unit tests passed (0 failed, 0 skipped); both Room
database migration tests passed on an Android 15 emulator; debug and unsigned
minified release builds succeeded; Android lint reported 0 errors and 109 warnings.
The CI branch uses the exact contribution sources, with only a test workflow added. Real-server end-to-end testing
of concurrent updates, shared read-only notes, and accessibility/gesture behavior
is still needed. Read-only writes are rejected and queued locally, but the
proposal does not disable every read-only editing control in advance. The
Nextcloud Notes API does not provide atomic multi-note changes or a documented
conditional DELETE; an edit racing with deletion is not solved. If the server
accepts a create but the response is lost, a retry can produce a duplicate.
The Android-side checks cannot prove another client will preserve concurrent
edits when that client saves last.

Thanks for considering the contribution!

## Quality review performed on upstream 1.2.2

- The first integrated check found a regression in switching between note IDs in
  the editor. Corrected the argument identity handling without resetting a
  session after rotation or an in-place duplication.
- Unified the editor's local commit path for autosave and the existing explicit
  Duplicate action. After an in-place commit the editor adopts the actual saved
  snapshot (including remote updates retained during metadata-only edits).
- Reset a duplicate's creation metadata and order reservations; preserve its color.
- Retain the draft if a local deletion fails.
- Added regressions for a V1 duplicate, a metadata-only save while remote content
  changes, a conditional PUT rejected with HTTP 412, and rejected read-only writes.
- All translated XML files were parsed and checked for duplicate string keys.
- The previous preview-only branches were left unchanged.
- See the [CI reports](https://github.com/spencerandhill/KeepNotes-Design-Preview/actions/runs/51004502075)
  for the 109 lint warnings (including ClickableViewAccessibility, RecyclerView
  notifications, unused resources, dependency/compatibility advice). The build
  passes, but not every warning is resolved. No lint rules were disabled.

The app signing remains the responsibility of the original project. The
existing separately installed preview is not an update-compatible install of
the original app; ensure any local-only edits/drafts are backed up and synced
before switching. The debug CI APK is for testing only, not a production update.

# Quality review and pull-request preparation

Baseline: tested by the preview user, 0.18, commit 067ea39b768b82fbfce8d7a6fa0ad3d345db9f30.
No changes to the upstream repository are made during this review.

## Automated checks

- Re-run the existing unit suite and added conflict/retry/draft regressions.
- Build debug APK and unsigned minified release APK.
- Android lint, including accessibility and resource issues.
- Instrumented Room migration from schema 1 (upstream) and schema 2 (preview):
  preserve text, ETags, pending changes, deletions and optional creation date.

## Real-device / Nextcloud acceptance (not covered by unit tests)

Use disposable notes on a test account; back up real notes first.

- Fresh login and upgrade without loss of offline drafts. Reopen unchanged note,
  edit and undo, rotate, leave via system Back and toolbar Back.
- Color in all editor modes, dark/light, keyboard, large text, links and checklists.
- Search/Back, two-second favorite toggle/cancel, restore prior section positions.
- Drag preview, cancel outside board, drop, re-open, edit without changing order.
- First sync downloads all notes; subsequent unchanged sync downloads no note
  bodies, one externally changed ETag downloads just its document.
- Offline Android text edit + web color/order edit, then reconnect: both survive.
- Offline Android text edit + web text edit, then reconnect: original and conflict
  copy survive. Retry after network failure and verify no extra copy on normal retry.
- Verify Nextcloud Notes API 1.2+ If-Match/412 support, permissions/read-only shares,
  and behavior when another client removes a V1 comment.
- Run the same conflict scenario with web editor saving last. Android-side changes
  do not prove the web client resolves concurrent text safely.
- Explicit deletion remains a separate operation; the documented DELETE API has
  no conditional ETag parameter. An edit racing a deletion is not solved by this change.
- An ambiguous POST (server creates note but response is lost) cannot be proven
  idempotent by the Notes API; a duplicate is possible after retry.

## Proposed review sequence

1. **Incremental synchronization and error propagation** — independent of the
   board design. ETag index, safe cache refresh, queued write/deletion failures.
2. **Markdown document metadata + conflict safety** — V1 specification and tests,
   preserve ordinary Markdown, creation date and safe merging. Discuss format and
   conflict-copy behavior with maintainer before proposing persistence changes.
3. **Board improvements** — visually distinct Material board, search and Back,
   favorite sections, delayed star, per-note colors and persistent manual order.
4. **Editor interaction** — tap to edit, autosave actual changes, full undo,
   draft recovery and matching note colors.

These are proposed dependent review slices, not four already independent patches.
Remove preview-only application ID, debug manifest/resources, version suffix/code
and preview workflow/history from upstream submissions. Keep upstream production
version and existing license. Supply a clear AI-assisted-development disclosure
and maintainer-reproducible tests in the PR descriptions. Do not open PRs until
the author has reviewed the diff and approved the scope.

# Markdown metadata V1

Optional, leading HTML comment, followed by a blank line and the original Markdown:

```markdown
<!-- ncnotes:metadata v1
created-by=android
created-at=2026-12-22T09:00:00.000Z
modified-at=2026-12-22T09:10:00.000Z
reordered-at=2026-12-22T09:05:00.000Z
color=sky
color-at=2026-12-22T09:01:00.000Z
order-other=2@2026-12-22T09:05:00.000Z
order-favorite=auto
-->

Markdown body
```

- Dates are UTC ISO-8601 instants; writers emit millisecond precision. Unknown dates
  use `unknown`, not a guessed creation time. `created-date=YYYY-MM-DD` is a supported
  optional date-only source when an exact creation instant is unavailable.
- Origin is `android`, `web`, or `unknown`. Preserve the original value across edits.
- Color keys are independent of light/dark palette. `default` means theme default.
  `color-at` resolves competing color revisions.
- Order is separate for favorite and non-favorite sections. A placement is a
  zero-based logical slot followed by its revision timestamp. `auto` means no
  placement; `auto@timestamp` is a revisioned reset which must not resurrect on merge.
  Automatic notes sort by creation date descending. Android and web prefer the native
  Nextcloud file creation time when available, falling back to the V1 creation date
  (including date-only values). Unknown dates sort last with a stable server ID
  tie-break. Offline notes use their original V1 creation time until a file is created
  on the server. Cache native timestamps from the normal sync index, without
  downloading or rewriting unchanged Markdown bodies. Existing placements account for newer arrivals. Reordering
  updates the affected reservations; it does not edit the body.
- The native Nextcloud favorite field is authoritative for section membership.
- Preserve unknown valid V1 fields when rewriting. Reject malformed or unsupported
  metadata for automatic merging instead of stripping it. An ordinary document
  with no reserved prefix is plain Markdown. Never add a header on read alone.
- Upload the complete document. For independent color/order changes, use the
  freshest server document and conditional PUT to preserve remote body changes.
  Compare revisions per metadata field; timestamps depend on reasonable device clocks.
- Text edits store the base text fingerprint locally only. If the remote text
  changed independently, retain the server original and save a separate conflict
  copy. The fingerprint and local Room migration are not V1 format changes.
- The Notes API does not provide an atomic transaction across several files.
  Other Markdown editors may delete the comment; the Android app cannot prevent
  this. The web and Android clients must implement the same order and color rules.

Source: [Nextcloud Notes API v1](https://github.com/nextcloud/notes/blob/main/docs/api/v1.md).

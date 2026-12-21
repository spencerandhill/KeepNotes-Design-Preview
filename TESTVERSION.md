# KeepNotes Design Preview 0.15

Privater Testentwurf auf Basis von KeepNotes for Nextcloud 1.2.1, Upstream-Commit
`017df7ef0bfba410da1f50db2b006197470a6e2f`.
Quellprojekt: https://github.com/maelst-dev/KeepNotes-for-Nextcloud (Apache-2.0, siehe LICENSE).
Der Branch `design-preview` enthält die separate Preview-Paketkennung. GitHub Actions
baut die Debug-APK und führt die Unit-Tests aus. Ein neuer Debug-Schlüssel kann
eine Neuinstallation erfordern; vorher lokale Daten synchronisieren bzw. sichern.

## Verhalten

- Kachelansicht mit Farbauswahl über das Paletten-Symbol in der geöffneten Notiz
  (Vorschau, Text, Checkliste) und für ausgewählte Kacheln in der Übersicht.
- Favoriten stehen in einem getrennten Abschnitt oben. Beide Bereiche sind immer
  nach Erstellungsdatum absteigend sortiert. Text-, Farb- oder Kategorieänderungen
  ändern die Position nicht. Favoritenwechsel verschieben die Notiz nur zwischen
  den Abschnitten. Der Stern in der Übersicht hat weiterhin zwei Sekunden Undo.
- Kein manueller Sortiermodus, keine Board-Drag-and-drop-Vorschau, keine
  Positionsdialoge. Gedrückthalten wählt eine Notiz aus. Drag-and-drop einzelner
  Checklistenpunkte im Editor bleibt erhalten.
- Suche und Zurück-Geste sowie vollständige Markdown-Synchronisation bleiben erhalten.

## V1-Metadaten

```markdown
<!-- ncnotes:metadata v1
created-by=android
created-at=2026-12-19T10:00:00.000Z
modified-at=2026-12-21T18:00:00.000Z
color=sage
color-at=2026-12-21T18:00:00.000Z
-->

# Notiz
```

Der Header bleibt unsichtbar in Markdown-Renderern. Vorhandene historische
Erstellungsdaten werden genutzt, auch `created-date=YYYY-MM-DD` (Tagesgenauigkeit)
und die optionale Erstellungszeit der Notes-API. Nicht belegbare Erstellungsdaten
werden nicht erfunden: undatierte Notizen stehen hinter datierten, deterministisch
nach ID. Das Datei-Änderungsdatum ist kein Sortierkriterium. Neue Notizen speichern
die Erstellungszeit im Header. Farbänderungen bewahren Text, ursprüngliche
Erstellungszeit und das native Änderungsdatum. V3 oder ältere Formate werden nicht
mehr importiert.

Die drei entfallenen Positionsfelder (`order-other`, `order-favorite`, `reordered-at`)
werden einmalig bei schreibbaren V1-Dateien entfernt. Der vollständige sonstige
Inhalt und das Nextcloud-Änderungsdatum bleiben erhalten. ETag-Schutz verhindert
Überschreiben einer gleichzeitig geänderten Datei; fehlgeschlagene Bereinigungen
werden später erneut versucht. Schreibgeschützte Dateien bleiben unverändert,
ihre alten Positionsfelder werden ignoriert. Alte lokale Datenbank-Queue-Statuswerte
werden ohne Datenverlust auf die verbleibenden Farb-/Favoritenstatuswerte
umgestellt. Bekannte API-Erstellungszeiten werden lokal gespeichert.

## Synchronisation

Erstabruf vollständiger Dokumente; danach kompakter Index `exclude=content` und
ausschließlich neue / geänderte ETags bzw. die noch zu bereinigenden Dokumente.
Metadaten-only Änderungen bleiben konfliktgeschützt. Unbekannte Dateiformate
werden nicht automatisch überschrieben. Gleichzeitige Textbearbeitung auf mehreren
Geräten ist weiterhin kein allgemeiner Three-Way-Text-Merge.

## Praxisprüfung

Vor der Installation bitte lokale Änderungen synchronisieren und eine Sicherung
der Notizen anlegen. Mit Testdaten auf Android und Nextcloud prüfen:
Farbwahl in allen Editor-Modi, Offline-Farbänderung, Favoriten-Undo, Textänderung
ohne Positionswechsel, neue Notiz oben, Erstellungsdaten nach Neustart,
V1-Bereinigung mit unverändertem Datei-Änderungsdatum, Wiederholung des ETag-Abgleichs.

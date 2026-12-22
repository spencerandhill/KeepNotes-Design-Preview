# KeepNotes Design Preview 0.11

Experimenteller Designentwurf auf Basis von KeepNotes for Nextcloud 1.2.1, Upstream-Commit
`017df7ef0bfba410da1f50db2b006197470a6e2f` (17.12.2026).
Quellprojekt: https://github.com/maelst-dev/KeepNotes-for-Nextcloud (Apache-2.0, siehe LICENSE).
Dieses Projekt ist nicht mit dem offiziellen Entwickler verbunden. Der Status von APK-Build und Unit-Tests ist in GitHub Actions ersichtlich; Geräte- und Nextcloud-Integrationstests stehen noch aus.

## Bauen und installieren

- Android Studio (mit Android SDK Platform 35, Build Tools 35 und Java/JDK 17) installieren.
- ZIP entpacken und den entpackten Projektordner in Android Studio öffnen. Gradle-Synchronisierung zulassen.
- Windows: `gradlew.bat testDebugUnitTest assembleDebug` im Projektordner.
- Linux/macOS: `chmod +x gradlew && ./gradlew testDebugUnitTest assembleDebug`.
- Ausgabe: `app/build/outputs/apk/debug/app-debug.apk`. Das debug-signierte APK kann per USB/ADB installiert werden.
- Die Debug-App trägt die Kennung `com.keepnc.preview` und den Namen „KeepNotes Design Preview“; sie ist als separate App vorgesehen. Die Anmeldung erfolgt neu über Nextcloud Login Flow v2. Es wird kein `nc://login`-Handler registriert, damit die Original-App ihren Callback behält.
- Für erste Tests ein separates Nextcloud-Testkonto oder wenige Testnotizen verwenden. Die Testversion greift ansonsten auf dieselben serverseitigen Notizen zu wie die Original-App.
- Optional ist `.github/workflows/preview-apk.yml` enthalten: Die Pipeline baut auf GitHub Actions die Debug-APK und führt die Unit-Tests aus. Sie ist nicht lokal ausgeführt worden. Ein Push in den Branch `design-preview` oder ein manueller Workflow-Start löst sie aus.

## Verwendung

- Einstellungen → Darstellung → Kacheldesign: Weich (Standard), Kontur, Kompakt oder Klassisch.
- Im Drei-Punkte-Menü „Notizen auswählen“ wählen, Notizen markieren und in der Toolbar oder im Menü „Notizfarbe“ auswählen. In Suchergebnissen/Kategorien bleibt langes Antippen zur Auswahl verfügbar.
- Die sieben Farboptionen zeigen eine Vorschau in der aktuellen Hell-/Dunkel-Darstellung.
- Das Kacheldesign bleibt eine lokale App-Einstellung. **Notizfarben werden immer als Bestandteil des vollständigen Markdown-Dokuments synchronisiert**. Die Farbe wird aus dem letzten eigenständigen Kommentar `<!-- ncnotes:color=sage -->` gelesen und bei Standardfarbe entfernt. Die App blendet den Kommentar im Editor und in der Vorschau aus, behält ihn aber bei normalen Text-/Checklistenänderungen bei. Die Nextcloud-Instanz muss den Farbwert nicht interpretieren; sie speichert die Markdown-Datei. Andere Markdown-Clients können den Kommentar beim Speichern entfernen.
- Auch offline geänderte Farben werden im vollständigen Markdown in Room gespeichert und für die nächste Synchronisation vorgemerkt. Neue und anderweitig bearbeitete Notizen werden als vollständiger Inhalt mitsamt Farbe übertragen. Für reine Farbänderungen an bereits synchronisierten Notizen wird der aktuelle Serverinhalt gelesen und mit geändertem Kommentar als vollständiges `content`-Feld per If-Match geschrieben (Notes API 1.2). Bei Konflikten, fehlender Verbindung oder Schreibschutz bleibt die Änderung vorgemerkt und die App markiert sie als nicht synchronisiert. Die allgemeine Konfliktbehandlung für gleichzeitige Textänderungen stammt weiterhin aus dem Upstream-Projekt.
- Bei einem unvollständigen Markdown-Codeblock wird eine neue Farbspeicherung verweigert, weil der Metadaten-Kommentar sonst als Inhalt interpretiert werden könnte. Der bestehende Kommentar bleibt bei normalen Textänderungen erhalten; ein unvollständiger Codeblock kann ihn bis zur Korrektur sichtbar machen.
- Durch die neue permanente Suchleiste suchst du ohne zuvor ein Menüsymbol anzutippen. Die bestehende serverunabhängige Suche bleibt erhalten. Die Zurück-Geste leert eine aktive Suche und zeigt die vorherige Übersicht. Eine Mehrfachauswahl wird zuerst aufgehoben. Bei sichtbarer Android-Tastatur kann das System die erste Geste zum Schließen der Tastatur verwenden.
- Favoriten stehen in einem eigenen Abschnitt oberhalb der sonstigen Notizen (auch in Suchergebnissen und Kategorien). Bei zwei Abschnitten trennt eine durchgehende Linie mit zusätzlichem vertikalem Abstand die Gruppen; leere Abschnitte werden nicht angezeigt.
- Die Checklisten haben in modernen Stilen weniger vertikalen Textabstand, bei weiterhin mindestens 48 dp Zeilenhöhe.

- Bestehende Textnotizen öffnen weiterhin als Markdown-Vorschau. Ein Tipp auf Text oder die freie Inhaltsfläche öffnet den Editor mit Tastatur; die Cursorposition wird bestmöglich aus der Darstellung abgeleitet. Links und Checkbox-Symbole bleiben direkt bedienbar, Scrollen und lange Gesten starten den Editor nicht. Reine Checklisten bleiben inline bearbeitbar. Der separate Modus-Button entfällt; im Drei-Punkte-Menü ist „Vorschau“ weiterhin während der Textbearbeitung erreichbar.

- Jede Notizkachel zeigt rechts oben einen ausgefüllten oder konturierten, direkt antippbaren Favoritenstern. Ein Tipp wechselt zunächst nur den sichtbaren Stern. Nach zwei Sekunden wird der Status lokal gespeichert und in das native Nextcloud-Feld `favorite` synchronisiert. Ein erneuter Tipp vor der lokalen Übernahme verwirft den Vorgang ohne Schreibzugriff. Jede Notiz besitzt ein eigenes Rückgängig-Fenster. Der Timer läuft auch beim Wechsel der Ansicht weiter; wird der gesamte App-Prozess vor der lokalen Übernahme beendet, ist die noch unverbindliche Vorschau nicht gespeichert. Während vorgemerkter Favoritenänderungen ist die manuelle Sortierung kurz gesperrt; das Öffnen der betreffenden Notiz wartet ebenfalls auf die Übernahme, damit kein veralteter Favoritenstatus in den Editor gelangt. Die Kachel wird anhand ihrer neuen Gruppenzugehörigkeit und der bestehenden Sortierregeln einsortiert; das Änderungsdatum und die vollständigen Markdown-Kommentare bleiben erhalten. Offline bleibt die Änderung vorgemerkt. Der Stern in der Notiz selbst bleibt erhalten.

## Manuelle Sortierung

- In „Alle Notizen“ oder „Favoriten“ die Kachel direkt gedrückt halten und in derselben Geste auf den gewünschten Rasterplatz ziehen. Es gibt keinen dauerhaften Sortiermodus und keinen Sortierbutton mehr. Während des Ziehens rücken die Karten animiert auf ihre geplanten Plätze; ein hervorgehobener, transparenter Platzhalter zeigt die tatsächliche Zielposition. Am oberen/unteren Rand scrollt das Board automatisch. Nur beim Loslassen auf einem gültigen Ziel wird gespeichert. Abbruch, Zurück, Loslassen außerhalb des Boards oder ein Gruppenwechsel verwerfen die Vorschau. Ändert sich die Datenbasis während des Ziehens, wird der Vorgang abgebrochen, damit keine unangezeigte Reihenfolge gespeichert wird. Nach Loslassen oder Abbruch endet das Ziehen automatisch. Alternativ über „Notizen auswählen“ eine einzelne Kachel markieren und im Menü „Notizposition“ die nummerierte Position eingeben oder auf Datumssortierung zurücksetzen.
- Die Rasterreihen werden links nach rechts befüllt. Der Abschnitt „Sonstige Notizen“ beginnt weiterhin unter allen Favoriten.
- Nur manuell platzierte Notizen haben einen Order-Kommentar, z. B. `<!-- ncnotes:order=v1:o:1:101,102,103 -->`. `v1` ist die Formatversion, `o` = sonstige / `f` = Favoriten, `1` = zweiter Platz (nullbasiert), die Liste dahinter enthält beim Platzieren bekannte Nextcloud-Datei-IDs des Bereichs. Der Farbkommentar bleibt unabhängig erhalten.
- Unplatzierte Karten füllen freie Plätze absteigend nach Änderungsdatum, bei Gleichstand nach Server-ID. Neue Mitglieder geben Platz am Anfang frei; Bearbeitung einer bereits bekannten Note verschiebt feste Plätze nicht. Reorder über reservierte Plätze hinweg verdrängt keine andere feste Position. Bei Löschungen werden nicht mehr erreichbare Plätze begrenzt. Ein Favoritenwechsel lässt die Position in der alten Gruppe inaktiv, bis die Notiz zurückkehrt. Bei nur einer manuellen Position bleibt der bisherige v1-Kommentar erhalten. Wird eine Notiz in beiden Gruppen manuell platziert, enthält derselbe Kommentar beide unabhängigen Positionen, z. B. `<!-- ncnotes:order=v2:o:1:101,102,103.f:0:101,104 -->`. Das Zurücksetzen betrifft nur die aktuelle Gruppe. In der bisherigen Webinterface-Version und älteren Android-Previews muss v2 zusätzlich ausgewertet werden; v1 bleibt unverändert. Sind während der Abwesenheit der Notiz neue Mitglieder hinzugekommen, Plätze entfallen oder mit anderen festen Positionen belegt worden, gelten weiterhin die vorhandenen Regeln zur Auflösung dieser Platzkonflikte.
- Ein Verschieben ermittelt die Reservierungen auf dem vollständigen Board und aktualisiert betroffene Kommentare lokal in einer Room-Transaktion. Nach Neustart werden die Kommentare neu ausgewertet. Offline verschobene bereits synchronisierte Notizen bleiben für den nächsten Abgleich vorgemerkt. Neue Notizen müssen vor einer manuellen Platzierung einmal eine Server-ID erhalten; maximal 3000 Notizen im Bereich. Suchergebnisse und Kategorien zeigen die Reihenfolge des Gesamtboards, sind aber nicht direkt umsortierbar.
- Reine Farb- und Sortieränderungen werden mit If-Match, vollständigem Markdown-Inhalt und bisherigem Server-Änderungsdatum übertragen. Die normalen Notiztexte werden nicht umgeschrieben. Die Webinterface-Version v4 nutzt bislang separate Nextcloud-Präferenzen; für geräte- und klientübergreifende Sortierung muss sie das Kommentarformat ebenfalls auswerten.
- Bei einer Umordnung mit mehreren betroffenen Notizen können einzelne Serverupdates vorübergehend ausstehen; eine serverseitige Multi-Datei-Transaktion bietet die Notes API nicht. Andere Markdown-Editoren können die Kommentare beim Speichern entfernen.

## Testcheckliste vor einem Pull Request

1. App parallel zur Original-App installieren; getrennte App-Daten prüfen.
2. Mit Nextcloud-Testkonto verbinden, Notizen und Checklisten offline und online öffnen/bearbeiten/synchronisieren.
3. Alle vier Stile in Hell-, Dunkel- und Systemmodus prüfen (auch große Systemschrift, schmale Displays, leere Titel und lange Kategorien).
4. Einzelne und mehrere Notizen einfärben; als Standard zurücksetzen. Scrollen und Recycling kontrollieren.
5. App vollständig beenden und neu starten: Stil und Farbe müssen erhalten bleiben; Notiz bearbeiten/synchronisieren und erneut prüfen.
6. Suche nach Text, Zurück-Geste bei aktiver Suche (auch ohne Treffer), Löschen der Suche, Zurück aus Editor, Kategorien und Favoriten testen. Bei ungerader Favoritenanzahl bzw. unterschiedlich hohen Karten prüfen, dass der zweite Abschnitt erst unter allen Favoriten beginnt; Favoritenstatus ändern und die Einordnung prüfen.
7. Direkten Sternwechsel in beiden Richtungen (inklusive Favoritenansicht, Offline-Sync, Neustart), Mehrfachauswahl über das Menü, Löschdialog, Checklisten-Abhaken, Drag-and-drop der Checklistenpunkte und Einrückung prüfen.
8. Logout und Login: lokale Farbdaten dürfen nicht dem neuen Konto zugeordnet werden.
9. Eine bereits synchronisierte Testnotiz einfärben; Markdown-Datei am Server öffnen und genau einen Kommentar kontrollieren. Auf einem zweiten Gerät synchronisieren und dieselbe Farbe prüfen. Notiz in beiden Clients bearbeiten und überprüfen, ob der Kommentar erhalten bleibt. Standardfarbe wählen und kontrollieren, dass ausschließlich der Kommentar entfernt wird.
10. Bei einer manuellen Sortierung vor und nach dem Loslassen prüfen: Kacheln müssen beim Ziehen ihre geplanten Plätze anzeigen; Abbruch außerhalb der Gruppe bzw. über Zurück muss die ursprüngliche Reihenfolge und Markdown-Dateien unverändert lassen. Nach einem gültigen Drop prüfen, ob die sichtbare Vorschau mit der Reihenfolge nach dem Neustart übereinstimmt.
11. Im Flugmodus neue und vorhandene Notizen einfärben, App neu starten und danach online synchronisieren. Bei einer konkurrierenden Serveränderung soll der jüngste Servertext erhalten bleiben. Bei nicht auflösbaren Konflikten oder einer schreibgeschützten Freigabe bleibt die Farbe zur Synchronisation vorgemerkt.

Hinweis: GitHub Actions erzeugt standardmäßig einen temporären Debug-Schlüssel; spätere Debug-APKs können dadurch eine andere Signatur haben. Dann muss die Preview-App vor einer Neuinstallation ggf. deinstalliert werden (lokale Daten vorher sichern bzw. synchronisieren).

Die Android-Unit-Tests umfassen Persistenz-, Markdown-Roundtrip-, Offline-Farbänderungs- und konfliktgeschützte Metadaten-Tests. Der Build-Status der jeweiligen Version steht in GitHub Actions. Geräte- und Nextcloud-Integrationstests stehen aus.

Der Branch `design-preview` enthält auch die separate Preview-Paketkennung und CI-Konfiguration.

## 0.10 — internes Refactoring (keine neuen Funktionen)

- Gemeinsame, seiteneffektfreie Metadaten-Änderungen für Sortiervorschau und tatsächliches Speichern. Änderungsdatum, Text und unveränderte Felder bleiben erhalten.
- Die intern vorgemerkten Synchronisationsfelder werden als Menge modelliert. Alle bisherigen Room-Statusnamen bleiben exakt erhalten; keine Datenbankmigration.
- Die Favoriten-Warteschlange hat einen einzigen internen Eintrag pro Notiz (Job und Vorschau), aus dem der UI-Zustand abgeleitet wird.
- Sortiervorschau mit expliziten Zuständen für nicht speicherbare und speicherbare Ziele; die Kacheldarstellung unterscheidet aktives Ziehen und Speichern. Die Rasterposition wird aus den tatsächlichen Abschnittsüberschriften abgeleitet.
- Gemeinsame Kodierung der v1-/v2-Sortierabschnitte; keine Änderung am Markdown-Speicherformat.
- Die Synchronisationsphasen sowie Kachelbindung (Layout, Text, Status, Farben, Gesten) sind in benannte Funktionen aufgeteilt.
- Regressionstests für alle bestehenden Sync-Statuswerte und Übergänge, Metadaten-Änderungen, Favoriten-Undo und Abschnittspositionen ergänzt.

Bewusst nicht geändert, da es sich nicht mehr um reine Refactorings handeln würde: Konfliktentscheidungen bei gleichzeitigen Änderungen durch mehrere Clients, Lebensdauer noch nicht bestätigter Favoriten-Änderungen bei Prozessabbruch, Verhalten der Markdown-Vorschau bei komplexen Links und mögliche doppelte Titelbereinigung in der Kachel bei wiederholtem Titeltext. Die bisherigen Einschränkungen gelten weiter.

## 0.11 — gemeinsames Markdown-Metadatenformat v3

Diese Beschreibung ersetzt die bisherigen Angaben zum v1/v2-Speicherformat. Neue und migrierte Notizen erhalten am Anfang einen einzelnen HTML-Kommentar. Beispiel:

```markdown
<!-- ncnotes:metadata v3
created-by=android
created-at=2026-12-19T10:00:00.000Z
modified-at=2026-12-21T18:00:00.000Z
reordered-at=2026-12-21T18:30:00.000Z
color=sage
color-at=2026-12-21T18:00:00.000Z
order-other=1@2026-12-21T18:30:00.000Z
order-favorite=auto
-->

# Notiz
```

- UTC, Millisekunden. `created-by=android|web|unknown`; Altbestände ohne belegbare Herkunft/Erstellungszeit verwenden `unknown`, das Nextcloud-Änderungsdatum und vorhandene echte Erstellungsdaten werden übernommen. `created-at` ist unveränderlich, `modified-at` dokumentiert Text-/Titel-/Kategorieänderungen, `reordered-at` manuelle Positionsänderung/Reset. Die App übernimmt bekannte ISO-Zeitpunkte aus einfachem YAML-Frontmatter und das optionale API-Feld `created`. Historische reine Kalenderdaten werden zusätzlich als `created-date=YYYY-MM-DD` übernommen, ohne Uhrzeit oder Zeitzone zu erfinden.
- Beide Abschnitte haben unabhängige Reservierungen; `1@...` bezeichnet den zweiten Platz. `auto@...` ist ein zeitgestempelter Reset, `auto` bedeutet nie manuell platziert. Notizen mit einem bekannten Erstellungsdatum nach dem Platzierungszeitpunkt schaffen Raum am Anfang. Unbekannte Erstellungsdaten gelten als Altbestand; ältere Notizen, die den Favoritenstatus wechseln, gelten nicht mehr als neu erstellt. Neue Offline-Notizen können bereits sortiert werden.
- Alte v1/v2-Kommentare werden gelesen und aus den auf dem vollständigen Board aufgelösten Positionen migriert. Bei nur teilweise synchronisierten oder schreibgeschützten Altbeständen können mehrere Läufe erforderlich sein. Keine künstliche Erstellungs- oder Umsortierzeit für Altdaten. Unbekannte Formatversionen werden nicht automatisch überschrieben.
- Die Synchronisation übernimmt unabhängige Felder/Abschnitte, bei gleichzeitiger Änderung desselben Abschnitts entscheidet die jüngere Zeit, bei Gleichstand deterministisch der gespeicherte Wert. ETag-Schutz bei Updates. Inhaltliche Änderungen verwenden weiterhin die lokale Textversion; gleichzeitige Änderungen desselben Textkörpers sind kein allgemeiner Text-Merge. Zeitabweichungen zwischen offline arbeitenden Geräten können die zeitbasierte Reihenfolge beeinflussen.
- Migration erfolgt bei Synchronisation über vollständigen Markdown-Inhalt mit If-Match und unverändertem Nextcloud-Änderungsdatum. Bei Fehlern wird der alte Stand behalten und beim nächsten Sync erneut versucht. Vor dem Test mit realen Daten ein Backup erstellen. Ältere Clients erklären den neuen Kommentar nicht; normale Markdown-Renderer blenden ihn aus, manche externe Rich-Text-Editoren entfernen HTML-Kommentare.


## 0.12 — endgültiges Markdown-Format v1

- Das bisherige führende v3-Format heißt ab sofort v1; Felder, Bedeutung und Daten bleiben unverändert.
- Beim Sync werden gültige führende v3-Header vorübergehend mit If-Match umbenannt; exakt nur die Versionszahl, ohne Text, Farbe, Positionen, Zeitstempel oder Datei-Änderungsdatum zu verändern. Schreibgeschützte und gleichzeitig geänderte Dateien bleiben unverändert und werden gegebenenfalls beim nächsten Sync erneut versucht.
- Die alte Bestandsmigration, YAML-Datumserkennung und ID-Snapshots wurden entfernt. Dateien ohne Header bleiben beim reinen Lesen und Synchronisieren unverändert; App-Erstellung und tatsächliche Text-/Farb-/Positionsänderungen schreiben v1. Frühere Endkommentare gelten als normaler Markdown-Inhalt. Bereits vorhandene zusätzliche Felder wie created-date bleiben bei Bearbeitung erhalten.
- Wenn alle Geräte aktualisiert und synchronisiert wurden, kann die eng begrenzte v3-Umbenennung samt Lesealias wieder entfernt werden.
- Die Textkonfliktstrategie bleibt unverändert. Ein Three-Way-Merge wird getrennt geplant.


## 0.13 — inkrementelle Synchronisation anhand der Nextcloud-ETags

- Beim ersten Abgleich einer leeren lokalen Datenbank: ein gebündelter Komplettabruf. Bei vorhandenem Notizbestand: GET /notes?exclude=content mit vollständiger ID-/ETag-Liste; nur neue oder abweichende Dokumente werden vollständig geladen (bis zu sechs parallele Einzelabrufe). Ein fehlender ETag erfordert vorsichtshalber den erneuten Abruf der betreffenden Notiz. Es wird nicht nach Markdown-Zeitstempeln oder Datei-mtime allein gefiltert.
- Die alte v3-Umbenennung bleibt vorübergehend aktiv. Auch ein unveränderter, lokal bekannter v3-Header wird zur Umbenennung einmal geladen, sofern die Datei schreibbar ist. Kein erneuter Schreib-/Downloadvorgang für unverändertes v1 oder unverwaltetes Markdown.
- Bei Fehlern/fehlenden Inhalten bleibt der Cache erhalten. Eine unvollständige oder ungültige Inventarliste wird nicht als Löschung interpretiert; DELETE-Abgleich erst nach erfolgreichem Abruf. Lokale DIRTY-/PENDING_DELETE-Änderungen werden nicht durch einen asynchronen Download überschrieben. Atomare Room-Updates; keine Datenbank-Schemaänderung.
- ETag-Werte aus dem JSON werden als korrekt zitierte HTTP-If-Match-Header gesendet, wie Nextcloud Notes sie erwartet. Keine überflüssige Settings-Abfrage pro einzelner Metadatenänderung.
- Tests zählen vollständige Abrufe, Einzelabrufe und Schreibzugriffe; prüfen gleiche mtime mit neuem ETag, Neu-/Löschfälle, v3-Header, fehlende ETags, ungültige Antworten, parallele lokale Bearbeitung.


## 0.14 — Farbwahl im Notizeditor, nur V1

- Das Paletten-Symbol oben in einer geöffneten Notiz öffnet dieselbe Farbwahl wie die Mehrfachauswahl der Übersicht (Vorschau, Textbearbeitung und Checkliste).
- Bei vorhandenen Notizen speichert die Farbwahl ausschließlich die Metadaten; ungespeicherte Titel-/Textentwürfe bleiben unberührt. Offline bleibt die Farbe zur Synchronisation vorgemerkt. Neue Notizen können ihre Farbe vor dem ersten Speichern wählen; ein wiederhergestellter Entwurf enthält die Farbe.
- Nur das führende Markdown-Metadatenformat V1 wird gelesen und geschrieben. Die einmalige V3-Umbenennung und der Lesealias sind entfernt. Nicht versehentlich aktualisierte V3-Dateien werden nicht mehr automatisch angepasst. Der inkrementelle ETag-Abgleich bleibt erhalten.
- Regressionstests prüfen die Farbwahl an bestehenden Notizen, das Beibehalten von Entwürfen und Änderungsdatum, das Zurücksetzen, neue Notizen und das Ablehnen unbekannter Formate.


## 0.16 — manuelle Sortierung beibehalten, automatische Sortierung nach Erstellung

- V1 bleibt unverändert; die bestehenden Platzierungen, Drag-and-drop-Vorschau, Rückkehr zur vorherigen Favoritenposition und getrennte Abschnitte bleiben erhalten. Die zwischenzeitliche 0.15 wird ersetzt.
- Nicht manuell platzierte Notizen füllen freie Plätze absteigend nach Erstellungsdatum. Text-, Farb- und Änderungszeit-Updates verändern die Reihenfolge nicht. Neue Notizen werden wie bisher oben eingefügt.
- Das V1-Feld created-at hat Vorrang, dann ein erhaltenes created-date (nur für den Vergleich: UTC-Tagesbeginn), dann ein bekanntes API-Erstellungsdatum. Unbekannte Daten stehen am Ende, deterministisch nach ID; kein Rückgriff auf modified.
- Die nichtdestruktive Room-Schemaerweiterung speichert bekannte serverseitige Erstellungsdaten. Aus dem ETag-Index gelernte Daten erfordern keine erneuten Downloads; kein automatisches Umschreiben der Markdown-Dateien.


## 0.17 — automatisch speichern und sämtliche Editoränderungen rückgängig machen

- Beim Verlassen einer offenen Notiz (Zurück-Geste oder Toolbar-Pfeil) werden Änderungen lokal gespeichert und anschließend im Hintergrund synchronisiert. Die bisherige Speicherabfrage und ihre Einstellung entfallen.
- Der Undo-Pfeil ersetzt den Speicherbutton. Er setzt Text, Titel, Kategorie, Favorit, Farbe und Checklisten gemeinsam auf den Stand beim Öffnen zurück. Farben aus der Notizübersicht bleiben sofort speicherbar.
- Vorschau, Rotation und Wechsel in den Hintergrund bewahren den Entwurf, ohne den Undo-Ausgangspunkt zu verschieben. Ein lokaler Speicherfehler hält den Editor mit seinem Entwurf geöffnet.
- Reine Farb-/Favoritenänderungen bleiben Metadatenänderungen ohne geänderten Zeitstempel; der bestehende V1-Header und die Sortierpositionen bleiben erhalten.


## 0.18 — Notizfarbe im Editor

- Vorschau, Texteditor und interaktive Checklisten zeigen dieselbe Notizfarbe wie die Karten in der Übersicht, jeweils in der passenden hellen/dunklen Variante.
- Farbwechsel und vollständiges Rückgängigmachen wirken sofort auf den Editor, ohne den Entwurf vorzeitig zu speichern. Standardfarbe folgt wieder dem App-Theme.
- Checklistenfarbwechsel aktualisieren nur das Aussehen der Zeilen; Texte, Fokus und Cursor bleiben unangetastet. Toolbar und Aktionsbuttons bleiben im neutralen App-Theme.

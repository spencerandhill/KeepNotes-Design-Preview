# KeepNotes Design Preview 0.2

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
- Notiz im Board lange antippen, optional weitere markieren; in der Toolbar oder im Überlaufmenü „Notizfarbe“ auswählen.
- Die sieben Farboptionen zeigen eine Vorschau in der aktuellen Hell-/Dunkel-Darstellung.
- Standardmäßig bleiben Farben und Kacheldesign lokal in SharedPreferences. Beim Abmelden/Kontowechsel werden lokale Notizfarben entfernt.
- Optional: Einstellungen → Darstellung → **Notizfarben synchronisieren (experimentell)**. Die Farbe wird aus dem letzten eigenständigen Kommentar `<!-- ncnotes:color=sage -->` der Markdown-Datei gelesen. Der Kommentar erscheint nicht in der App-Vorschau bzw. im Editor und bleibt bei normalen Text-/Checklistenänderungen erhalten. Nur neue Farbauswahlen schreiben Metadaten; alte lokale Farben werden nicht automatisch exportiert. Bei Standardfarbe wird das Metadatum wieder entfernt. Andere Markdown-Clients können den Kommentar beim Speichern entfernen. Das muss mit dem jeweiligen Nextcloud-Rich-Text-Editor getestet werden.
- Synchrone Farbänderungen benötigen eine Verbindung, eine bereits synchronisierte, nicht leere, schreibbare Notiz und die Notes API 1.2 (ETag/If-Match). Die App fordert den neuesten Serverinhalt an und sendet nur `content` mit If-Match. Bei HTTP 412 oder sonstigem Fehler wird nicht ohne Prüfung weitergeschrieben. Lokale Farbänderungen sind auch offline verfügbar, wenn die Option deaktiviert ist.
- Bei einem unvollständigen Markdown-Codeblock wird eine neue Farbspeicherung verweigert, weil der Metadaten-Kommentar sonst als Inhalt interpretiert werden könnte. Der bestehende Kommentar bleibt bei normalen Textänderungen erhalten; ein unvollständiger Codeblock kann ihn bis zur Korrektur sichtbar machen.
- Durch die neue permanente Suchleiste suchst du ohne zuvor ein Menüsymbol anzutippen. Die bestehende serverunabhängige Suche bleibt erhalten.
- Die Checklisten haben in modernen Stilen weniger vertikalen Textabstand, bei weiterhin mindestens 48 dp Zeilenhöhe.

## Testcheckliste vor einem Pull Request

1. App parallel zur Original-App installieren; getrennte App-Daten prüfen.
2. Mit Nextcloud-Testkonto verbinden, Notizen und Checklisten offline und online öffnen/bearbeiten/synchronisieren.
3. Alle vier Stile in Hell-, Dunkel- und Systemmodus prüfen (auch große Systemschrift, schmale Displays, leere Titel und lange Kategorien).
4. Einzelne und mehrere Notizen einfärben; als Standard zurücksetzen. Scrollen und Recycling kontrollieren.
5. App vollständig beenden und neu starten: Stil und Farbe müssen erhalten bleiben; Notiz bearbeiten/synchronisieren und erneut prüfen.
6. Suche nach Text, Löschen der Suche, Zurück aus Editor, Kategorien und Favoriten testen.
7. Mehrfachauswahl, Löschdialog, Checklisten-Abhaken, Drag-and-drop der Checklistenpunkte und Einrückung prüfen.
8. Logout und Login: lokale Farbdaten dürfen nicht dem neuen Konto zugeordnet werden.
9. Experimentelle Farbsynchronisation einschalten, eine bereits synchronisierte Testnotiz einfärben; Markdown-Datei am Server öffnen und genau einen Kommentar kontrollieren. Auf einem zweiten Gerät synchronisieren und dieselbe Farbe prüfen. Notiz in beiden Clients bearbeiten und überprüfen, ob der Kommentar erhalten bleibt. Standardfarbe wählen und kontrollieren, dass ausschließlich der Kommentar entfernt wird.
10. Bei Flugmodus, schreibgeschützter Freigabe und einer konkurrierenden Serveränderung muss eine Farbänderung sicher abgelehnt werden.

Hinweis: GitHub Actions erzeugt standardmäßig einen temporären Debug-Schlüssel; spätere Debug-APKs können dadurch eine andere Signatur haben. Dann muss die Preview-App vor einer Neuinstallation ggf. deinstalliert werden (lokale Daten vorher sichern bzw. synchronisieren).

Die Android-Unit-Tests wurden um Persistenz-, Markdown-Roundtrip- und konfliktgeschützte Metadaten-Tests erweitert. Android-Build und Funktionstests waren in der Arbeitsumgebung nicht möglich (kein Android-SDK und der Gradle-Download ist gesperrt). Die statische Prüfung prüft XML, Ressourcenverweise und Farbkontraste; sie ersetzt keine Geräteprüfung.

Der separate Upstream-Patch `KeepNotes-Design-v0.2.patch` enthält nur die Designänderungen und keine Preview-Paketkennung oder CI-Konfiguration. Er ist für den genannten Upstream-Commit erstellt.

# MyBeautifulGit-chan

**Ein Git-Client im Terminal-Stil, der seine Arbeit zeigt.**

MyBeautifulGit-chan ist eine Desktop-Git-GUI mit Kotlin Multiplatform und Compose Multiplatform.
Die Regel ist einfach: Wenn Git es kann, soll die App es auch können — mit dem exakten Befehl,
den Folgen und einem Weg zurück.

Die Oberfläche sieht aus wie ein schwarzes CRT-Terminal mit phosphorgrünem Monospace-Text.
Gefährliche Aktionen werden nicht durch künstliche Regeln versteckt. Sie werden erklärt,
vorab gezeigt und, wo möglich, gesichert.

> **Status:** `v1.1.0`. Desktop ist die Hauptplattform; Android ist für eine spätere Version
> geplant. Die Version 1.1 ergänzt GitHub-/GitLab-Konten, Multi-Target-Publish und die
> deutsche Oberfläche. APIs können sich zwischen Minor-Versionen noch ändern.

Die [englische README](./README.md) bleibt die Referenz für alle Details. Diese Datei ist die
deutsche Fassung.

## Inhalt

- [Warum ein weiterer Git-Client?](#warum-ein-weiterer-git-client)
- [Funktionen](#funktionen)
- [Plattformen](#plattformen)
- [Technik](#technik)
- [Voraussetzungen](#voraussetzungen)
- [Erste Schritte](#erste-schritte)
- [Bauen und testen](#bauen-und-testen)
- [Pakete](#pakete)
- [Projektstruktur](#projektstruktur)
- [Konfiguration und lokale Daten](#konfiguration-und-lokale-daten)
- [Sicherheit](#sicherheit)
- [Roadmap](#roadmap)
- [Dokumentation](#dokumentation)
- [Lizenz](#lizenz)

## Warum ein weiterer Git-Client?

Viele Git-GUIs sind vereinfachte Hüllen oder eine undurchsichtige Sammlung von Knöpfen.
Dieses Projekt macht das Gegenteil:

- **Ganz Git.** History-Rewrites, Force-Push, `filter-repo` und das Löschen von Remote-Branches
  oder Tags sind normale Aktionen, kein verstecktes Terminal-Wissen. Für alles andere gibt es
  die Befehlskonsole.
- **Keine versteckte Semantik.** Jede Aktion entspricht einem echten Git-Befehl. Der Befehl wird
  vor und nach der Aktion angezeigt und kann in ein Terminal kopiert werden.
- **Warnungen statt Bevormundung.** Eine destruktive Aktion wird nicht durch eine Regel blockiert.
  Die App erklärt, was passiert, was unerreichbar wird und wie man es zurückholt.
- **Undo, wo es möglich ist.** Rewrites legen Backup-Refs an, Reset behält die alte Spitze, und
  die letzten Aktionen bieten einen Weg über das Reflog.
- **Lokal zuerst.** Keine Telemetrie. Einstellungen und Zugangsdaten bleiben auf dem Rechner.

## Funktionen

### Repository-Arbeitsbereich

- Repository öffnen, Remote klonen oder mit `git init -b` neu anlegen.
- Mehrere Repository-Tabs mit eigenen Controllern und Hintergrundaktionen. Tabs und der aktive
  Tab werden beim nächsten Start aus einer privaten `session.properties` wiederhergestellt;
  fehlende Ordner werden übersprungen.
- Letzte Repositories auf dem Startbildschirm, im Ordner-Dialog und in der Befehlspalette.
  Ordner lassen sich per Drag-and-drop als neuer Tab öffnen.
- System-Git über `PATH` und übliche Installationsorte, mit echtem `git --version`-Check und
  einem Installations-/Update-Bildschirm für Windows, macOS und Linux.
- Terminal-Ordnerauswahl mit Laufwerken, letzten Ordnern, versteckten Ordnern und Erkennung von
  `.git`- und Bare-Repositories. Wahlweise der native Systemdialog; die Wahl wird gespeichert.
- Status, gestagte/nicht gestagte/konfliktbehaftete/unversionierte/ignorierte Dateien, Branches,
  Remotes, Tags, Worktrees, Submodule und unfertige Aktionen an einem Ort.
- Automatische Aktualisierung bei Änderungen an `.git` und am Working Tree, mit kurzer Verzögerung
  und manuellem Refresh.

### History und Inspektion

- Commit-History mit Metadaten und einem Graphen aus echten Parents: farbige Spuren,
  Merge-Markierungen und einklappbare Nebenäste. Kein geparster ASCII-Graph.
- Filter nach Branch/Ref, Autor, Pfad, Zeitraum, Nachricht und Pickaxe (`-S`), inklusive
  „nur meine“ und „nur aktueller Branch“.
- Commit-Inspektor mit Signaturstatus (`%G?`, `%GS`, `%GK`), First-Parent-Diff für Merges und
  `--numstat` pro Datei.
- Dateihistorie (`git log --follow`), Blame pro Zeile mit Sprung zum Commit und `git grep`.
- Reflog-Browser mit Wiederherstellen, Reset und Branch-Erzeugung aus Reflog-Einträgen.
- Bisect-Tab mit good/bad/skip, optionalem Testbefehl, Timeout und rohem `BISECT_LOG`.

### Änderungen, Diffs und Commits

- Ganze Dateien, Hunks oder einzelne hinzugefügte/entfernte Zeilen stagen und unstagen.
  Teil-Patches werden aus dem aktuellen Index gebaut und mit `git apply --cached` angewendet.
- Unified- und Side-by-side-Diffs mit Wort-Hervorhebung, Whitespace-/Case-Filtern und leichter
  Syntaxhervorhebung für übliche Sprachen.
- Binärdateien mit alten/neuen Größen; Bild-Diffs nebeneinander oder als Overlay mit
  Deckkraft-Regler.
- Harte Limits für große Text- und Bildvorschauen mit klarer „zu groß“-Meldung statt einer
  eingefrorenen Oberfläche.
- Merge-Editor mit base/ours/theirs aus dem Index, Auswahl pro Zeile, „ours/theirs übernehmen“,
  Bearbeitung der ganzen Datei, Entwurf speichern und danach normal stagen.
- Commit, Amend und signierte Commits; Autor-/Committer-Overrides; `--no-verify`;
  Commit-Vorlagen; `--fixup` und `--squash` für letzte Commits.
- Fehlgeschlagene Commits behalten den exakten Befehl und bieten `RETRY`.
- Optionale KI-Commit-Nachrichten über einen OpenAI-kompatiblen Endpoint. `GENERATE` füllt nur
  das Nachrichtenfeld, zeigt Endpoint und Payload-Größe vor dem Senden und kann neu erzeugen oder
  den vorherigen Entwurf wiederherstellen. Standard ist nur der gestagte Diff; `WORKTREE` kann
  zusätzlich nicht gestagte und unversionierte Textdateien einbeziehen. `.env`-, Schlüssel- und
  Binärdateien werden übersprungen, offensichtliche Secrets redigiert und der Diff begrenzt.
  Lokales HTTP ist ein expliziter Modus für Ollama/LM Studio; externe Endpoints brauchen HTTPS.
  Der API-Key liegt in einem getrennten verschlüsselten Speicher.
- Verwerfen für Dateien, Hunks und Zeilen, optional mit Stash- oder Patch-Backup.
- Stash mit `-u`, `-a`, `--staged` (wenn unterstützt), Teilauswahl, apply/pop/drop und
  `git stash branch`.
- Rerere: preimage/postimage anzeigen, `rerere.enabled` schalten und `rr-cache` leeren, ohne
  Commits, Refs oder Worktrees zu ändern.
- Patch-Ablauf: `format-patch` in einen Ordner oder eine Mailbox mit Cover Letter, Nummerierung,
  Sign-off, Binärpatches und eigenem Subject-Präfix; Mailbox prüfen, `apply --check`,
  `apply --3way` oder `am`.

### History umschreiben und wiederherstellen

- Interaktiver Rebase-Editor mit Drag-and-drop für `pick`, `reword`, `edit`, `squash`, `fixup`,
  `drop`, `exec`, `break`, `label`, `reset` und `merge`. Pläne kommen aus einem echten
  `git rebase -i --rebase-merges`.
- Das restliche Todo während eines gestoppten Rebase über `git rebase --edit-todo` bearbeiten.
- Commit umformulieren, amenden und splitten; Nachfahren werden per Cherry-pick neu angewendet.
- Eine committete Änderung über vier explizite Wege löschen: interaktives `drop`, Hard-Reset auf
  den Parent, `revert` oder `filter-repo` über alle lokalen Refs.
- Aktionen zum Umschreiben: benachbarte Commits tauschen, `rebase --onto`, einen Bereich
  verschieben und einen Bereich squashen. Merge-Commits werden abgelehnt, wenn die Aktion
  mehrdeutig wäre.
- Vor einem Rewrite entsteht eine Backup-Ref unter `refs/mybeautifulgit/backups/...`; die letzten
  Aktionen bieten Undo. Sind inzwischen lokale Änderungen entstanden, werden sie vorher gestasht.
- Einheitlicher `HISTORY`-Tab: Das Journal zeichnet jede Aktion mit Zeit, exaktem Git-Befehl und
  Ergebnis auf. Rewrites und Resets werden über Backup-Refs rückgängig gemacht, Commits über
  einen Soft-Reset, Checkout stellt die vorherige Ref wieder her. Undo/Redo wirken nur auf die
  neueste umkehrbare Aktion, prüfen Branch und HEAD und markieren nicht umkehrbare Aktionen
  (zum Beispiel Push) klar.
- Lange Git-Aktionen zeigen Laufzeit und Fortschritt aus stderr. Der aktive Prozess lässt sich
  über die Aktionsleiste oder die Befehlspalette abbrechen. Jeder Hintergrundbefehl hat eine
  eigene Abbruch-Aktion; nach Abschluss oder Abbruch erscheint ein schließbarer Hinweis.
- Verlustvorschau vor destruktiven Aktionen: Commits, die den Branch verlassen, eindeutige oder
  unerreichbare Objekte, Dateien und `reset --keep`-Konflikte.
- `filter-repo` zum Entfernen eines Pfads, Ersetzen eines Secrets oder Umbenennen von Pfaden.
  Dry-Run ist Pflicht; Backup-Ref und Bundle entstehen vorher. `filter-repo` bleibt ein
  optionales externes Werkzeug.

### Remote-Arbeit und Zusammenarbeit

- Explizites Fetch mit `--prune`, `--tags`/`--no-tags`, Tiefe und Partial-Clone-Filtern.
  Remote-Namen aus der Repository-Config werden vor Git-Befehlen geprüft.
- Custom Git Host Level 1: Der Remote-Manager liest alle Fetch-/Push-URLs, beachtet
  `url.<base>.insteadOf` und erkennt scp-artige, `ssh://`, `https://`, `git://`- und lokale Pfade,
  wenn host/owner/repo eindeutig sind. Ein lokaler Preflight zeigt Branch, Upstream, ahead/behind
  und Dateizähler. Selbst gehostete und unbekannte Hosts bleiben `CUSTOM`/`UNKNOWN`; Rechte,
  PR/MR und Checks werden nicht geraten, und es wird keine Forge-API aufgerufen.
- Partial Clone beim Klonen: FULL, `blob:none`, `blob:limit=1m` oder `tree:0`. Der Filter wird als
  eigener `--filter`-Parameter vor dem `--`-Trenner übergeben.
- Pull immer mit explizitem Modus: merge, rebase oder fast-forward-only. `pull.rebase`/`pull.ff`
  in der Config entscheiden nicht still mit.
- Push-Manager für aktuellen Branch, Upstream, anderen Ziel-Branch, Tags, `--all`, `--mirror`,
  eigene Refspecs und Löschen von Remote-Branches.
- Force immer explizit: keins, `--force-with-lease` oder `--force`, mit sichtbaren Folgen.
- Branch-Manager für lokale und Remote-Branches, Upstream, sicheres und erzwungenes Löschen,
  Umbenennen und Vergleich (ahead/behind und eigene Commits). Ref-Namen werden mit
  `check-ref-format` geprüft und nach `--` übergeben.
- Tag-Manager für lightweight, annotierte und signierte Tags; lokales/Remote-Löschen und Push.
- Worktree-Manager: hinzufügen, wechseln, sperren/entsperren, entfernen, prunen und in einem
  eigenen Fenster öffnen. Pfade müssen zur Worktree-Liste gehören und werden nach `--` übergeben.
- Submodule-Manager: init, update mit `--init`/`--recursive`/`--checkout`, sync, add und remove,
  pro Modul oder für alle. Eigene Update-Befehle sind opt-in und brauchen eine Bestätigung.
- **1.1:** GitHub-/GitLab-Konten, Bindings pro Repository, CONTRIBUTION mit PR/MR-Status,
  Titel-/Body-Bearbeitung, Multi-Target-Publish und ein Publish-Journal. Ein Konto ist erst
  aktiv, wenn ein Binding im Repository eingeschaltet ist. Push bleibt bei den normalen
  Git-Zugangsdaten; Provider-Tokens gelten nur für die API.

### Aktionen, Hooks und Auswege

- Erkennung von unfertigem merge/rebase/cherry-pick/revert/am/bisect mit continue, abort und skip,
  wo Git es unterstützt. Merge hat keinen falschen Skip-Knopf.
- Hooks-Manager für `core.hooksPath`/`.git/hooks`, inklusive Beispiel-Hooks; aktivieren/deaktivieren
  über versionierte Dateinamen, Inhalt bearbeiten und Hooks-Pfad konfigurieren. Ein Pfad außerhalb
  von `.git` wird hervorgehoben; Änderungen außerhalb von `.git/hooks` brauchen eine Bestätigung.
- Hook-Ausgabe für stdout/stderr der letzten Git-Aktion.
- Signaturprüfung für Commits, annotierte Tags, Merge-Commits und eingebettete Merge-Tags, mit
  exaktem Befehl und vollständiger gpg/SSH-Ausgabe. Merge-Pulls können mit
  `git pull --verify-signatures` signierte Spitzen verlangen.
- `ADVANCED`: `count-objects`, `fsck`, `gc` (normal und aggressiv), `repack -ad` und `prune`
  hinter einer Pflicht-Dry-Run-Vorschau. Befehl, Exit-Code, Dauer und begrenzte Ausgabe werden
  angezeigt.
- Sparse-Checkout mit Cone-/Non-Cone-Mustern, apply, reapply und disable; Pfade werden vor Git
  geprüft. Git LFS installieren, tracken, Dateien anzeigen, pull/fetch, wenn `git-lfs` vorhanden ist.
- Git-Notes in `refs/notes/commits` (list, show, replace, append, remove), `git archive` nach ZIP
  oder TAR.GZ, Bundles (alle Refs, verify, Heads) und fsmonitor-Konfiguration mit Daemon-Status.
- Eingebettete Befehlskonsole: beliebigen Git-Befehl im Repository-Root ohne Shell ausführen,
  Log ansehen und Befehle kopieren. Verlauf und Favoriten pro Repository; Befehle können im
  Hintergrund laufen. Konfigurierte Aliase werden angeboten und können direkt gestartet werden.
- Toasts mit exaktem Befehl und Ergebnis sowie Kopier-Aktionen.
- Git-Fehler zeigen eine lokalisierte Erklärung, das originale stderr in einem aufklappbaren
  Block und `copy command`. Befehle und Ausgabe bleiben shell-sicher zitiert und redigiert.
- Einstellungen für Theme, Schrift, Git-Pfad, Standard-Init-Branch, Picker, UI-Sprache
  (Englisch, Russisch, Deutsch), Kontrast, Authentifizierung und den opt-in KI-Endpoint.
- Optionale Desktop-Integration, standardmäßig aus: Fenster im Tray verstecken (Quit bleibt im
  Tray-Menü) und Start beim Login (HKCU Run, LaunchAgent, XDG autostart).
- UI-Zoom 90–200 % über Titelleiste und `Ctrl+=`/`Ctrl+-`/`Ctrl+0`; bleibt in
  `settings.properties` erhalten. Zoom-Regler haben Screenreader-Labels.
- Barrierefreiheit: sichtbarer Tastaturfokus, ausgewählte Tabs, Dialogtitel und Fokus auf Schließen,
  Fokusfalle in der Befehlspalette, Live-Regionen für Fehler/Fortschritt/Toasts, optionaler
  High-Contrast-Modus. Auf Windows braucht der Screenreader Java Access Bridge
  (`jabswitch.exe /enable`) und paketierte Builds das Modul `jdk.accessibility`. Compose Desktop
  unterstützt derzeit keine Linux-Screenreader.
- Performance für große Repositories: History startet mit 200 Commits und lädt seitenweise nach;
  der Graph wird nur für das geladene Fenster gebaut; Commit-Inspektion liegt in einem begrenzten
  LRU-Cache. `Show performance profile` zeigt Refresh- und Git-Lesezeiten, Graph/Cache-Aktivität
  und Cache-Größen.
- Befehlspalette (`Ctrl/Cmd+K`) in Haupt- und Worktree-Fenstern: sucht Aktionen, Git-Befehle,
  Beschreibungen und Stichwörter, markiert destruktive Befehle rot. Pfeiltasten bewegen,
  `Enter` startet, `Esc` schließt.
- Native Windows-Fenstersteuerung: Snap Layouts über `WM_NCHITTEST`/`HTMAXBUTTON`, natives
  Größenziehen an Kanten/Ecken und Fallback auf die System-Titelleiste.

## Plattformen

| Plattform | Status |
|---|---|
| Windows | Hauptziel für Desktop |
| macOS | Unterstütztes Desktop-Ziel |
| Linux | Unterstütztes Desktop-Ziel |
| Android | Modul-Gerüst; geplant für eine spätere Version |

Desktop-Builds nutzen das installierte Git. Git wird nicht mitgeliefert.

## Technik

- **Kotlin Multiplatform** mit gemeinsamem Compose-UI- und Domain-Code.
- **Compose Multiplatform** für Desktop und Android.
- **System-Git-CLI** als Quelle der Wahrheit für Repository-Aktionen.
- Kotlin-Wrapper (`kotlin`/`kotlin.bat`) und Moduldefinitionen in `project.yaml`.
- JVM-/Android-Code unter `shared/src@jvm` und `shared/src@android`.

JGit/libgit2 ersetzen Git auf dem Desktop nicht. Dadurch bleibt das Verhalten beim installierten
Git, inklusive Aliase, Hooks, Credential Helper, SSH-Agent und GPG.

## Voraussetzungen

- **JDK 25** (Kotlin-Toolchain).
- **Git 2.30+** auf `PATH`.
  - Git 2.30–2.39 läuft mit Warnungen für fehlende Funktionen.
  - EOL-Versionen erscheinen in einem nicht blockierenden Banner.
- Windows, macOS oder Linux für die Desktop-App.

Die App hilft beim Finden oder Installieren von Git, liefert aber kein Git-Binary mit.

## Erste Schritte

Im Projekt-Root:

```bash
# Windows
./kotlin.bat run -m desktopApp

# macOS / Linux
./kotlin run -m desktopApp
```

Unter JDK 25 ergänzt `--jvm-args="--enable-native-access=ALL-UNNAMED"` beim `run`-Befehl die
Native-Access-Freigabe für JNA. Die Pakete setzen diese Option bereits.

Wenn Git fehlt, zeigt der Setup-Bildschirm Installationsoptionen und einen manuellen Pfad-Picker.
Nach dem Öffnen eines Repositories aktualisieren sich Status, History, Branches und Änderungen
automatisch.

## Bauen und testen

```bash
# Windows
./kotlin.bat build
./kotlin.bat test -m shared

# macOS / Linux
./kotlin build
./kotlin test -m shared
```

Der erste Build lädt eventuell die Kotlin-Toolchain und Compose-Abhängigkeiten. Build-Ausgabe und
lokale Logs sind in `.gitignore`.

Synthetische Performance-Benchmarks laufen getrennt:

```bash
./kotlin.bat test -m shared -p jvm \
  --include-classes='org.baconana.mybeautifulgit_chan.performance.PerformanceBenchmarkTest'
```

## Pakete

Native Pakete entstehen mit `jpackage` auf dem Zielsystem; Cross-Compilation gibt es nicht.
Die Skripte schreiben App-Image, Pakete, `SHA256SUMS` und `PACKAGE-STATUS.txt` nach `dist/`.

```bash
# Windows: App-Image, MSI und EXE. WiX Toolset 3.14.1 für MSI/EXE.
pwsh -File packaging/windows.ps1

# Nur App-Image, ohne WiX.
pwsh -File packaging/windows.ps1 -AppImageOnly

# Linux: DEB, RPM und AppImage. Braucht dpkg-deb, fakeroot und rpmbuild.
bash packaging/linux.sh

# macOS: DMG. Signierung/Notarisierung, wenn die Secrets gesetzt sind.
bash packaging/macos.sh
```

JDK 25 und Python 3 werden von allen Skripten benötigt. Die GitHub-Action
`.github/workflows/desktop-packages.yml` läuft auf nativen Windows-, Linux- und macOS-Runnern.
Sie startet manuell oder per `v*`-Tag; jeder Lauf lädt Pakete als Artifacts hoch, ein Tag hängt
sie zusätzlich an das GitHub-Release.

## Projektstruktur

```text
.
├── androidApp/              Android-Modul
├── desktopApp/              Desktop-Einstieg und Ressourcen
├── shared/
│   ├── src/                 Gemeinsames UI, Domain und i18n
│   ├── src@android/         Android-spezifischer Code
│   ├── src@jvm/             JVM-App, Git-CLI und UI
│   ├── test/                Gemeinsame Tests
│   ├── test@android/        Android-Tests
│   └── test@jvm/            JVM-Tests
├── packaging/               jpackage-Skripte, Runtime und Icons
├── website/                 Nuxt-Seite: Landing, Download und Benutzerhandbuch
├── deps/                    Lokaler Dependency-Updater
├── .github/workflows/       Desktop-Paket-Workflow
├── project.yaml             Kotlin-Projekt/Module
├── libs.versions.toml       Abhängigkeitsversionen
├── kotlin / kotlin.bat      Build-/Run-Wrapper
├── README.md                Englische README-Datei
├── README.de.md             Diese deutsche README-Datei
├── LICENSE                  GPL-2.0-only
├── TODO.md                  Produktnotizen, Architektur und Roadmap
├── TODO-1-1.md              Roadmap 1.1: Adapter, Publish und deutsche UI
├── TODO-1-2.md              Roadmap 1.2: Gitea-Familie, Gogs, GitBucket, OAuth und französische UI
├── SECURITY_TODO.md         Sicherheitsprüfung und offene Risiken
└── *.png                    Screenshots
```

## Konfiguration und lokale Daten

- Die UI-Sprache folgt zuerst der System-Locale und lässt sich zur Laufzeit wechseln.
- Befehlsverlauf und Favoriten pro Repository liegen in `command-runner.properties`;
  URL-Zugangsdaten werden vor dem Speichern redigiert.
- Theme, Schrift, Git-Pfad, Picker, Standard-Branch und Copy-Shell liegen in
  `settings.properties` im lokalen Einstellungsordner. Auf POSIX wird das Config-Verzeichnis auf
  `700` gesetzt, Einstellungen und temporäre Dateien auf `600`; bestehende Dateien werden beim
  Laden gehärtet.
- HTTPS-Tokens stehen nicht in der Kommandozeile. Die Authentifizierung nutzt einen temporären
  Credential Helper; das Token liegt AES-GCM-verschlüsselt in `credentials.bin`. Der Schlüssel
  liegt daneben im Config-Verzeichnis, mit Owner-only-Rechten, wo das Dateisystem es erlaubt.
  Das schützt vor versehentlichen Klartext-Kopien und Settings-Backups, nicht vor einem anderen
  Prozess desselben Desktop-Benutzers; es ist kein OS-Keychain.
- `credential.helper` ist ein beliebiger Git-Befehl und steht im Klartext in
  `settings.properties`. Kein Token und kein Passwort in dieses Feld schreiben.
- SSH nutzt den System-Agent/OpenSSH oder einen expliziten Key-Pfad.
- KI-Einstellungen liegen unter `ai.commitMessage.*`; der API-Key liegt getrennt in
  `ai-credentials.bin` mit `ai-credentials.key`, nie in `settings.properties` oder Git-Logs.
- Keine Telemetrie.

## Sicherheit

Die Sicherheitsarbeit steht in [SECURITY_TODO.md](./SECURITY_TODO.md). Das Design setzt auf
Transparenz und Wiederherstellbarkeit:

- Exakte Git-Befehle und Folgen werden vor destruktiven Aktionen gezeigt.
- Kopierte Befehle werden für die echte Shell zitiert: POSIX, Windows `cmd.exe` oder PowerShell.
  Die Copy-Shell wird gespeichert; `auto` folgt der Plattform, `cmd` ist in den Einstellungen
  wählbar.
- History-Rewrites legen Backup-Refs an und bieten Undo, wo möglich.
- Vom Repository kontrollierte Pfade werden vor Schreibzugriffen und rekursiven Löschungen auf
  Traversal und Symlink-Ausbrüche geprüft; der Watcher bleibt im kanonischen Worktree.
- Git-Ausgabe ist begrenzt; große Diffs, Patches und Vorschauen zeigen einen Hinweis statt
  Speicher zu verbrauchen.
- Remote- und Submodule-URLs sind auf `https`, `ssh` und `git` begrenzt; `file://` und
  `ext::` werden abgelehnt, URL-Zugangsdaten in UI und Log redigiert.
- Befehl-Vorschauen und kopierte Befehle sind shell-sicher zitiert; konfigurierte Tokens werden
  aus Git-, Hook- und Aktionslogs gefiltert.
- KI-Commit-Nachrichten sind opt-in. Der Standard-Payload ist nur `git diff --cached`; `WORKTREE`
  nimmt zusätzlich nicht gestagte/unversionierte Textdateien. Beides braucht eine Bestätigung.
  Sensible Pfade und Binärpatches werden ausgeschlossen, übliche Secrets redigiert. Redaktion ist
  best-effort; der konfigurierte Provider erhält den restlichen Diff. API-Keys werden nie in
  `settings.properties`, Prompts, Logs oder das Git-Journal geschrieben.
- Clone-/Init-Argumente werden geprüft und mit `--` getrennt.

Dieses Projekt ist in der 1.x-Reihe. Der Security-Tracker trennt umgesetzte Fixes von bekannten
Restrisiken und offenen Plattform-Prüfungen.

## Roadmap

- Den Desktop-1.1-Workflow stabilisieren: Repository-Aktionen, History-Rewrites, Remote-Arbeit,
  Recovery und Performance bei großen Repositories.
- Die Sicherheitspunkte aus [SECURITY_TODO.md](./SECURITY_TODO.md) weiter abarbeiten.
- Android nach der Desktop-Version.

Details stehen in [TODO.md](./TODO.md) und [TODO-1-1.md](./TODO-1-1.md).

## Dokumentation

- [Deutsches Benutzerhandbuch](./website/content/docs/de.md) — Aufgaben und Arbeitsabläufe
  (online: `/docs/de`).
- [Englisches Benutzerhandbuch](./website/content/docs/index.md) — vollständige Fassung.
- [website/TODO.md](./website/TODO.md) — Website-Roadmap.
- [forge/TODO.md](./forge/TODO.md) — eigene Git-Forge.
- [ci/TODO.md](./ci/TODO.md) — CI für exotische Betriebssysteme.
- [deps/TODO.md](./deps/TODO.md) — lokaler Dependency-Updater.
- [TODO-1-1.md](./TODO-1-1.md) — 1.1-Roadmap und offene Checks.
- [TODO-1-2.md](./TODO-1-2.md) — 1.2-Roadmap: Gitea/Forgejo/Codeberg, Gogs, GitBucket,
  accounts/OAuth und französische Lokalisierung.
- [RELEASE-NOTES-1.1.md](./RELEASE-NOTES-1.1.md) — Änderungen, Upgrade-Hinweise und Grenzen.
- [SECURITY_TODO.md](./SECURITY_TODO.md) — Sicherheitsprüfung und Restrisiken.

## Lizenz

Dieses Projekt steht unter **GPL-2.0-only**. Der vollständige Text liegt in [LICENSE](./LICENSE).

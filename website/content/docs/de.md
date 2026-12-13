---
title: Benutzerhandbuch
description: Aufgabenorientierte Arbeitsabläufe für MyBeautifulGit-chan: Repository öffnen, committen, synchronisieren, History umschreiben und wiederherstellen.
---

Dieses Handbuch beantwortet „Wie mache ich …?“ für MyBeautifulGit-chan. Es ist nach Aufgaben
geordnet: Repository öffnen, commiten, synchronisieren, History umschreiben und vor allem
verstehen, was riskant ist und wie man zurückkommt.

Installation, Build-Befehle und die vollständige Feature-Liste stehen in `README.de.md` und
`README.md` im Repository. Die [englische Fassung dieses Handbuchs](/docs) ist die Referenz,
wenn ein Detail hier fehlt.

Befehle in diesem Handbuch setzen Git 2.30+ und ein Terminal im Repository-Root voraus. Die App
nutzt das System-Git; der gezeigte Git-Befehl ist immer die Quelle der Wahrheit. Ersetze
`<remote>`, `<branch>` und `<sha>` durch echte Werte.

## Inhalt

- [Vor dem Start](#vor-dem-start)
- [Repository öffnen, klonen oder anlegen](#repository-öffnen-klonen-oder-anlegen)
- [Stagen und committen](#stagen-und-committen)
- [Branches und Synchronisierung](#branches-und-synchronisierung)
- [Merge, Rebase und Konflikte](#merge-rebase-und-konflikte)
- [Stash, Tags, Worktrees und Submodule](#stash-tags-worktrees-und-submodule)
- [Suche, Reflog und Bisect](#suche-reflog-und-bisect)
- [Undo und Werkzeuge zur Wiederherstellung](#undo-und-werkzeuge-zur-wiederherstellung)
- [Gefährliche Aktionen und Rollback](#gefährliche-aktionen-und-rollback)
- [Custom Git Host](#custom-git-host)
- [Provider-Konten und Adapter](#provider-konten-und-adapter)
- [Publish an mehrere Remotes](#publish-an-mehrere-remotes)
- [KI-Commit-Nachrichten](#ki-commit-nachrichten)
- [Sicherheitshinweise](#sicherheitshinweise)
- [Fehlerbehebung](#fehlerbehebung)

## Vor dem Start

- Öffne ein Repository mit **Open**, klone eins mit **Clone** oder lege eins mit **Init** an.
  Ein Ordner lässt sich per Drag-and-drop als neuer Tab öffnen.
- Der Arbeitsbereich zeigt Status, History, Branches, Änderungen, Remotes, Tags, Worktrees,
  Submodule und unfertige Aktionen. Der Tab **HISTORY** enthält das Aktionsjournal und
  Undo/Redo; **ADVANCED** enthält Wartung und Auswege.
- Die Befehlspalette (`Ctrl/Cmd+K`) findet Aktionen, Git-Befehle, Manager und Navigation.
  Destruktive Befehle sind rot markiert.
- Vor destruktiven Aktionen zeigt die App den exakten Git-Befehl und die Folgen. Manche Aktionen
  verlangen eine Bestätigung; die Befehlskonsole ist absichtlich ungeschützt und kann rohes Git
  ausführen.
- Ein Git-Befehl kann trotzdem an Hooks, Rechten, Authentifizierung, einem Index-Lock oder dem
  Repository-Zustand scheitern. Lies das stderr-Panel; es ist nützlicher als ein allgemeiner Toast.
- Die Oberfläche gibt es auf Englisch, Russisch und Deutsch. Wechsle sie unter Einstellungen →
  Darstellung. Der Prompt für KI-Commit-Nachrichten folgt derselben Sprache. Terminal-Überschriften
  und Git-Befehle bleiben in jeder Sprache englisch.

## Repository öffnen, klonen oder anlegen

### Ein vorhandenes Repository öffnen

Nutze **Open** auf dem Startbildschirm oder `Ctrl/Cmd+O`. Der Ordner-Picker erkennt normale und
Bare-Repositories, Laufwerke, letzte Ordner und versteckte Ordner. Ein Klick auf einen letzten
Ordner öffnet ihn direkt; das kleine `[x]` entfernt ihn nur aus der Liste.

### Klonen

1. **Clone** öffnet das Klon-Formular.
2. Gib URL und Zielordner ein. Die App prüft die URL und zeigt den exakten `git clone`-Befehl.
3. Wähle optional Partial Clone: `FULL`, `blob:none`, `blob:limit=1m` oder `tree:0`.
4. Bestätige. Der Fortschritt aus stderr wird live angezeigt; ein langer Klon lässt sich abbrechen.

### Anlegen

**Init** fragt nach Ordner und Startbranch und führt `git init -b <branch>` aus. Ein fehlender
Ordner wird angelegt. Danach ist das Repository leer; der erste Commit braucht gestagte Dateien.

### Wenn Git fehlt

Der Setup-Bildschirm bietet Installation über den Paketmanager der Plattform, einen Download-Link
und einen manuellen Pfad-Picker. Die App prüft den Pfad mit `git --version`. Ein zu altes Git läuft
mit Warnungen; EOL-Versionen erscheinen in einem Banner.

## Stagen und committen

### Änderungen stagen

- Im Tab **CHANGES** zeigt jede Datei ihren Status. Klicke die Datei oder den Hunk, um zu stagen
  oder zu unstagen.
- Einzelne hinzugefügte oder entfernte Zeilen lassen sich im Diff auswählen. Die App baut daraus
  einen Patch und wendet ihn mit `git apply --cached` an.
- Untracked-Dateien lassen sich einzeln oder gesammelt hinzufügen. Gelöschte Dateien werden als
  Löschung gestagt.
- Der Diff zeigt standardmäßig unified; side-by-side, Whitespace- und Case-Filter sind verfügbar.
  Große Dateien und Bilder werden begrenzt und mit einem Hinweis angezeigt, nicht eingefroren.

### Commit

1. Prüfe die gestagten Änderungen.
2. Schreibe die Nachricht. Die Zeichenanzahl und die erste Zeile sind sichtbar.
3. Optional: Autor/Committer überschreiben, `--no-verify`, Signatur, Commit-Vorlage, `fixup`
   oder `squash` auf einen letzten Commit.
4. **COMMIT** führt den exakten `git commit` aus. Bei einem Fehler bleiben Befehl und stderr
   sichtbar; **RETRY** startet denselben Befehl erneut.

Die KI-Unterstützung füllt nur das Nachrichtenfeld. Sie commitet nicht.

### Letzten Commit amenden

**Amend** öffnet den Commit mit der aktuellen Nachricht und den gestagten Änderungen. Der Befehl
lautet `git commit --amend`. Wenn der Commit bereits gepusht wurde, ist ein Force-Push nötig;
die App zeigt diese Folge vorher.

### Leere und fehlgeschlagene Commits

Ein Commit ohne gestagte Änderungen wird von Git abgelehnt. Die App zeigt die Meldung und lässt
dich stagen oder abbrechen. Ein fehlgeschlagener Commit behält den exakten Befehl; korrigiere die
Ursache und nutze **RETRY**. Nichts wird automatisch zurückgesetzt.

## Branches und Synchronisierung

### Erstellen und wechseln

- **Branches** listet lokale und Remote-Branches mit ahead/behind.
- **+ BRANCH** erstellt einen Branch am aktuellen HEAD. Optional wird direkt gewechselt.
- Ein Klick auf einen Branch checkt ihn aus. Bei lokalen Änderungen zeigt die App, ob sie
  mitgenommen werden; im Konfliktfall wird der Checkout abgelehnt und nichts verändert.
- Branch-Namen werden mit `git check-ref-format` geprüft und nach `--` an Git übergeben.

### Upstream setzen oder ändern

Der Upstream eines Branches lässt sich im Branch-Menü setzen oder ändern. Die App zeigt den
exakten `git branch --set-upstream-to=<remote>/<branch>`. Ohne Upstream zeigt die Statusleiste
„not set“; Push kann ihn mit `-u` anlegen.

### Fetch

**Fetch** holt Remote-Refs, ohne den Working Tree zu ändern. Optionen: `--prune`, `--tags` oder
`--no-tags`, Tiefe und Partial-Clone-Filter. Remote-Namen werden vor dem Aufruf validiert.

### Pull

Pull hat immer einen expliziten Modus:

- **merge** — `git pull --no-rebase`; divergierende Historien erzeugen einen Merge-Commit.
- **rebase** — `git pull --rebase`; lokale Commits werden auf den Remote-Branch neu angewendet.
- **ff-only** — `git pull --ff-only`; bricht ab, wenn kein Fast-Forward möglich ist.

Die Repository-Config (`pull.rebase`, `pull.ff`) entscheidet nicht still mit. Lokale Änderungen
können den Pull blockieren; commiten oder stashen ist dann der nächste Schritt.

### Push

Der Push-Manager zeigt Branch, Ziel, Upstream und den exakten Befehl. Optionen: aktueller Branch,
anderer Ziel-Branch, Tags, `--all`, `--mirror`, eigene Refspecs und Löschen von Remote-Branches.
Force ist immer explizit: keins, `--force-with-lease` oder `--force`. Ein normaler Push wird nie
automatisch erzwungen.

### Branches vergleichen

Der Branch-Vergleich zeigt ahead/behind und die Commits, die nur auf einer Seite liegen. Das ist
nützlich vor Merge, Rebase oder Force-Push. Der Vergleich ändert nichts.

### Remotes und Custom Git Host

Der Remote-Manager liest alle Fetch-/Push-URLs aus der Git-Config, beachtet
`url.<base>.insteadOf` und erkennt scp-artige, `ssh://`, `https://`, `git://`- und lokale Pfade,
wenn host/owner/repo eindeutig sind. Ein lokaler Preflight zeigt Branch, Upstream, ahead/behind
und Dateizähler. Selbst gehostete und unbekannte Hosts bleiben `CUSTOM`/`UNKNOWN`; Rechte, PR/MR
und Checks werden nicht geraten, und es wird keine Forge-API aufgerufen.

Remote hinzufügen, umbenennen, URL ändern und entfernen sind explizite Aktionen mit Vorschau.
URL-Zugangsdaten werden in der Anzeige redigiert.

## Merge, Rebase und Konflikte

### Merge

**Merge** führt einen anderen Branch in den aktuellen ein. Die App zeigt Quelle, Ziel, Modus und
den exakten Befehl. Bei Konflikten stoppt Git; der Zustand erscheint unter den unfertigen
Aktionen. Merge hat keinen künstlichen Skip-Knopf.

### Interaktiver Rebase und History-Rewrite

Der Rebase-Editor liest einen echten Plan aus `git rebase -i --rebase-merges`. Aktionen:
`pick`, `reword`, `edit`, `squash`, `fixup`, `drop`, `exec`, `break`, `label`, `reset`, `merge`.
Zeilen lassen sich per Drag-and-drop umordnen; der resultierende Plan wird vor dem Start gezeigt.

Während eines gestoppten Rebase lässt sich das restliche Todo mit `git rebase --edit-todo`
bearbeiten. **Continue**, **Abort** und **Skip** rufen die entsprechenden Git-Befehle auf.

### Konflikte

Der Merge-Editor zeigt base/ours/theirs aus dem Index. Wähle pro Zeile, übernimm eine ganze Seite
oder bearbeite die Datei. Danach speichern und stagen; erst dann kann der Merge/Rebase weiterlaufen.
Ein Entwurf lässt sich speichern, ohne die Datei zu stagen.

### Commit löschen oder droppen

Vier explizite Wege:

1. Interaktives `drop` im Rebase-Plan.
2. Hard-Reset auf den Parent (`git reset --hard <parent>`), nachdem die Verlustvorschau bestätigt
   wurde.
3. `git revert <sha>` für einen neuen Gegen-Commit.
4. `git filter-repo` über alle lokalen Refs, wenn der Commit überall verschwinden soll.

Die App zeigt jeweils, welche Commits den Branch verlassen und welche Objekte unerreichbar werden.
Vorher entsteht eine Backup-Ref.

## Stash, Tags, Worktrees und Submodule

### Stash

**Stash** legt lokale Änderungen beiseite. Optionen: `-u` für untracked, `-a` für alles und
`--staged` für nur gestagte Änderungen, wenn Git es unterstützt. Eine Teilauswahl stasht nur
gewählte Dateien. Anwenden, poppen, löschen und `git stash branch` sind verfügbar.
Beim Verwerfen von Dateien kann die App vorher automatisch einen Stash oder Patch anlegen.

### Tags

Leichtgewichtige, annotierte und signierte Tags lassen sich lokal und remote erstellen, pushen
und löschen. Tag-Befehle nutzen dieselbe Ref-Prüfung und den `--`-Trenner wie Branches.

### Worktrees

Der Worktree-Manager listet alle Worktrees. Aktionen: hinzufügen, wechseln, sperren/entsperren,
entfernen, prunen und in einem eigenen Fenster öffnen. Pfade müssen zur Worktree-Liste gehören.
Vor dem Entfernen zeigt die App uncommittete Änderungen und den exakten Befehl.

### Submodule

Der Submodule-Manager kann initialisieren, aktualisieren (`--init`, `--recursive`, `--checkout`),
synchronisieren, hinzufügen und entfernen — pro Modul oder für alle. Eigene Update-Befehle sind
opt-in und brauchen eine Bestätigung. Entfernen ändert `.gitmodules` und den Index; die App zeigt
vorher, was bleibt.

## Suche, Reflog und Bisect

### Dateihistorie, Blame und Grep

- **File history** nutzt `git log --follow -- <path>` und zeigt Commits, die die Datei geändert
  haben.
- **Blame** zeigt Zeile für Zeile den letzten Commit; ein Klick springt zum Commit.
- **Grep** sucht mit `git grep` im Working Tree oder in einem Ref. Pfade und Muster werden
  geprüft, bevor sie an Git gehen.

### Reflog-Browser

Der Reflog zeigt HEAD- und Branch-Bewegungen. Einträge lassen sich als Commit öffnen, in einen
Branch verwandeln oder per Reset wiederherstellen. Das ist der schnellste Weg nach einem
verlorenen Commit, solange das Objekt noch nicht gepruned wurde.

### Bisect

Bisect markiert Commits als good/bad/skip. Optional läuft ein Testbefehl mit Timeout; die App
zeigt den Fortschritt und das rohe `BISECT_LOG`. **Reset** beendet die Suche und stellt den
vorherigen Zustand wieder her.

### Befehlskonsole

Die Konsole führt einen beliebigen Git-Befehl im Repository-Root ohne Shell aus. Verlauf,
Favoriten und konfigurierte Aliase stehen bereit. Befehle können im Hintergrund laufen; die
Ausgabe bleibt begrenzt und redigiert.

## Undo und Werkzeuge zur Wiederherstellung

### HISTORY-Tab

Jede Aktion landet im Journal: Zeit, exakter Git-Befehl, Ergebnis und Dauer. **Undo** und
**Redo** wirken nur auf die neueste umkehrbare Aktion. Vorher prüft die App Branch und HEAD;
Push und andere nicht umkehrbare Aktionen sind klar markiert und haben kein automatisches Undo.

### Backup-Refs

Vor einem Rewrite legt die App eine Ref unter `refs/mybeautifulgit/backups/...` an. Sie bleibt
lokal und wird nicht gepusht. Ein Reset auf diese Ref holt den alten Zustand zurück. Die App
zeigt die Ref und den passenden Befehl.

### Reflog

Das Reflog hält HEAD- und Branch-Bewegungen eine Zeit lang fest. Ein verlorener Commit lässt
sich oft über `git reflog` und `git branch <name> <sha>` zurückholen. Das Reflog ist kein
permanentes Backup; `gc` kann Objekte später entfernen.

### Patch- und Stash-Backups

Beim Verwerfen von Dateien, Hunks oder Zeilen kann die App vorher einen Patch oder Stash
anlegen. Der Patch liegt im lokalen Bereich und lässt sich mit `git apply` zurückholen. Ein
Stash bleibt im Repository, bis er gedroppt oder gepruned wird.

### Bundles

Ein Bundle sichert alle Refs in eine Datei. Es lässt sich prüfen, die Heads lassen sich listen,
und ein anderes Repository kann daraus klonen oder fetchen. Das ist nützlich vor einem
`filter-repo`-Lauf oder für ein Offline-Backup.

### Grenzen der automatischen Wiederherstellung

- Ein Push auf ein Remote lässt sich nicht lokal rückgängig machen. Ein Force-Push kann alte
  Commits auf dem Remote ersetzen; ein Backup gibt es nur, wenn du es vorher angelegt hast.
- Ein abgelaufenes Reflog oder ein `gc` kann unerreichbare Objekte entfernen.
- Externe Hooks, Credential Helper und Server-Regeln können Aktionen ablehnen.
- Die App verspricht kein Undo für alles. Sie zeigt, was möglich ist, und was nicht.

## Gefährliche Aktionen und Rollback

Alle Aktionen in diesem Abschnitt zeigen zuerst den exakten Befehl, die Folgen und, wo möglich,
eine Sicherung.

### Verwerfen und Dateiverfolgung

**Discard** entfernt Änderungen an Dateien, Hunks oder Zeilen. Optional entsteht vorher ein
Patch oder Stash. Untracked-Dateien werden gelöscht; die App zeigt die Liste vorher. Eine
verworfene Datei ohne Backup ist nur über ein früheres Commit oder einen Patch zurückzuholen.

### Reset: soft, mixed, hard, keep

- `--soft` bewegt HEAD und lässt Index und Working Tree unverändert.
- `--mixed` bewegt HEAD und setzt den Index zurück; Änderungen bleiben im Working Tree.
- `--hard` setzt HEAD, Index und Working Tree zurück. Nicht committete Änderungen gehen verloren.
- `--keep` bewegt HEAD nur, wenn keine lokalen Änderungen überschrieben würden.

Die Verlustvorschau zeigt Commits, die den Branch verlassen, und Dateien, die verloren gehen.

### Amend, Reword und Rebase

Amend und Reword ändern den letzten Commit bzw. seine Nachricht. Ein Rebase schreibt alle
betroffenen Commits neu. Wenn die Commits bereits gepusht sind, ist ein Force-Push nötig; die
App zeigt das vorher. Vorher entsteht eine Backup-Ref. Ein Undo stellt den alten Branch wieder
her; lokale Änderungen werden vorher gestasht.

### Commit droppen oder löschen

Siehe [Commit löschen oder droppen](#commit-löschen-oder-droppen). Vor jedem Weg zeigt die App,
welche Commits unerreichbar werden. Ein `filter-repo`-Lauf braucht einen Dry-Run und ein Backup.

### Force-Push

Force ist nie automatisch. `--force-with-lease` ist der sichere Modus: Er verweigert den Push,
wenn das Remote sich seit dem letzten Fetch bewegt hat. `--force` überschreibt ohne diese Prüfung.
Die App zeigt Ziel, Refspec und die betroffenen Remote-Commits.

### Branch- und Tag-Löschung

Lokale Branches werden mit `git branch -d` (sicher) oder `-D` (erzwungen) gelöscht. Remote-
Branches und Tags nutzen `git push <remote> --delete <ref>`. Die App prüft den Ref-Namen und
zeigt, ob der Branch noch nicht gemergt ist. Ein gelöschter Remote-Branch lässt sich nur
wiederherstellen, wenn ein anderer Klon oder ein Backup den Commit noch hat.

### Stash drop

`git stash drop` entfernt einen Stash. Die App zeigt den Stash und seine Commits. Ein Drop ist
nicht über das Reflog garantiert; lege bei wichtigen Änderungen vorher einen Branch an.

### filter-repo: Pfad oder Secret aus der ganzen History entfernen

1. Wähle Modus: Pfad entfernen, Secret/String ersetzen oder Pfad umbenennen.
2. Starte den Dry-Run und prüfe die betroffenen Commits.
3. Bestätige den echten Lauf. Vorher entstehen Backup-Ref und Bundle.
4. Prüfe das Ergebnis und pushe nur bewusst mit Force.

`git filter-repo` ist ein externes Werkzeug; die App ruft es nur auf, wenn es installiert ist.

### Worktree entfernen

`git worktree remove <path>` löscht den Worktree-Ordner. Die App prüft, ob er zur Worktree-Liste
gehört, und zeigt uncommittete Änderungen. Ein gesperrter Worktree braucht erst `unlock`.

### Submodule entfernen

`git submodule deinit` und das Entfernen aus `.gitmodules` und Index sind getrennte Schritte.
Die App zeigt die Reihenfolge und was im Ordner bleibt. Ein Submodule-Ordner kann eigene
uncommittete Änderungen enthalten; prüfe ihn vorher.

### gc und prune

`git gc` packt Objekte und kann unerreichbare Objekte nach der Grace Period entfernen.
`git prune` löscht unerreichbare Objekte sofort. Beide laufen hinter einer Pflicht-Vorschau;
`prune` braucht eine ausdrückliche Bestätigung. Ein Bundle oder Backup-Ref schützt wichtige
Commits.

### Remote löschen und URL ändern

`git remote remove <name>` und `git remote set-url` ändern nur die lokale Config, keine Commits.
Die App zeigt, welche Branches den Remote als Upstream nutzen. URL-Zugangsdaten werden redigiert.
Ein Bindings-Check kann danach „remote missing“ oder „remote changed“ melden; die API bleibt
gesperrt, bis du den Remote bestätigst.

### Befehlskonsole und Hooks

Die Konsole führt rohes Git aus. Sie hat keine zusätzliche Sicherung; ein destruktiver Befehl
wirkt sofort. Hooks können Commits, Checkout und Push ablehnen oder verändern. Prüfe die
Hook-Ausgabe, bevor du einen Fehler in der App suchst.

## Custom Git Host

Für GitHub und GitLab gibt es Level-2-Adapter. Alle anderen Hosts bleiben Level 1:

- Der Remote-Manager liest Fetch-/Push-URLs und normalisiert host/owner/repo, wenn eindeutig.
- `url.<base>.insteadOf` wird beachtet.
- Ein lokaler Preflight zeigt Branch, Upstream, ahead/behind und Dateizähler.
- Rechte, PR/MR und Checks bleiben `UNKNOWN`; es wird keine Forge-API aufgerufen.
- Push und Fetch nutzen die normalen Git-Zugangsdaten.

Selbst gehostete GitLab- oder GitHub-Enterprise-Instanzen sind in 1.1 nicht als API-Adapter
enthalten. Sie funktionieren als Level-1-Remote.

## Provider-Konten und Adapter

**Wo:** Repository-Kopf → **adapters**; Provider-Ansicht → **contrib**.

Level 2 spricht mit der GitHub- und GitLab-API. Das ist optional: Ohne Konto bleiben alle
Bindings push-only, und normale Git-Aktionen ändern sich nicht.

### Konto verbinden

1. **adapters** → **PROVIDER ACCOUNTS** → **+ CONNECT ACCOUNT**.
2. Provider, Kontoname, optionalen Anzeigenamen und Token eingeben.
3. **CONNECT** speichert das Token im verschlüsselten Credential Store. Es wird nie für
   `git push` benutzt, nie erneut angezeigt und nicht in Settings oder Logs geschrieben.

Ein Token gibt nur API-Zugriff. Push und Fetch nutzen weiter den Git-Credential-Helper oder SSH.

- **GitHub-Scopes.** Classic PAT: `repo` für private Repositories und PR-Erstellung oder
  `public_repo`, wenn öffentliche Repositories reichen. Fine-grained PAT: Metadata read,
  Contents read, Pull requests write und **Checks read**. Ohne `Checks read` bleibt die
  Checks-Zusammenfassung unbekannt.
- **GitLab-Scopes.** `read_user` und `read_api` zum Lesen; `api` nur zum Erstellen von MRs.
- **verify** ruft `GET /user` auf und speichert Login und gemeldete Scopes. GitHub sendet
  `X-OAuth-Scopes`; GitLab meldet keine Scopes.
- **pause** stoppt API-Anfragen, ohne das Token zu löschen; **resume** aktiviert das Konto wieder.
- Die Kontozeile zeigt die Scopes oder `scopes: not reported`.
- Jede Karte zeigt **used by N known repositories** und listet Name und Pfad. Gezählt werden nur
  geöffnete und letzte Repositories; ein nie geöffnetes Repository fehlt. Repositories mit nur
  inaktiven Bindings zählen mit und sind als `inactive` markiert.

### Binding aktivieren

1. Unter **BINDINGS** einen Remote wählen und **+ ADD BINDING** drücken.
2. In der **ACCOUNT**-Zeile ein Konto wählen. Ohne Konto ist das Binding push-only.
3. Modus wählen: **PushOnly**, **Selected** oder **Full**.
4. Das Binding mit `[x]` **active in this repository** einschalten.

Mehrere Bindings dürfen denselben Remote nutzen, etwa ein Konto für die API und eines zum
Testen. Jedes Binding zeigt eine kurze `#id`. Ein Publish-Ziel nennt ein Binding explizit;
`none` lässt das Ziel push-only.

Verbunden ist nicht aktiv: Ein globales Konto tut nichts in einem Repository, bis sein Binding
eingeschaltet ist. `[provider default]` ist das Konto, mit dem neue Bindings für denselben Host
starten.

Nicht unterstützte Capabilities bleiben sichtbar, mit Grund. In **Full** warten gefährliche
Capabilities wie das Erstellen eines PR auf einen separaten Klick.

Jedes Binding speichert Remote-Name und normalisierte `host/owner/repo`-Identität. Ändert sich die
Remote-URL, stoppt die API mit **remote changed**. Prüfe die neue Identität und drücke
**CONFIRM REMOTE**. Verschwindet der Remote-Name, zeigt das Binding **remote missing** und lässt
dich einen anderen Remote wählen; es wird nie still umgeleitet. CONTRIBUTION nutzt dieselbe
Prüfung.

### API-Einstellungen

**Wo:** `adapters` → **API SETTINGS**.

Pro Repository gespeichert:

- **cache TTL** für Provider-Metadaten;
- Standard-**Base-Branch**, **Draft** und **Titel-/Body-Vorlagen** für neue PRs/MRs;
- ein Hinweis, dass Rate-Limits aus Provider-Headern kommen und nicht automatisch wiederholt werden.

Konto und Scopes bleiben unter **PROVIDER ACCOUNTS**. Die API-Basis-URL ist fest; selbst gehostete
API-Endpunkte sind nicht Teil von 1.1.

Die Vorlagen füllen das Formular für neue PRs/MRs. Sie ändern keinen bestehenden PR/MR.

### CONTRIBUTION-Panel

Das **contrib**-Panel liest den Provider nur für ein aktives Binding mit Konto und Capabilities.
Es zeigt Konto, kanonisches Repository, Standard-Branch, Fork/Upstream, Rechte-Belege,
Contribution-Status und einen vorhandenen PR/MR.

- Das Panel liest nichts, bis du es öffnest oder aktualisierst; normale Repository-Arbeit ruft
  keine API auf.
- **Create PR/MR** zeigt zuerst Endpoint, Base, Head, Titel und Body. Erst nach Bestätigung wird
  der Request gesendet.
- Die App pusht, forkt oder mergt nie im Hintergrund. Fehlt der Branch auf dem Remote, erklärt
  das Panel das und öffnet den normalen Push-Ablauf.
- Ohne Konto, mit abgelaufenem Token oder bei einem Custom Host zeigt das Panel, was fehlt, und
  behält eine manuelle Compare-URL, statt Rechte zu raten.
- Für **READ ONLY** erklärt das Panel den Fork und bietet **OPEN FORK PAGE**. Die App erstellt
  keinen Fork und fügt keinen Remote hinzu; das machst du im Browser und mit normalen Git-Befehlen.
- **REFRESH STATUS** liest nach dem Erstellen State, Mergeability und Checks. GitHub nutzt
  Check Runs und braucht die Capability `checks`; GitLab nutzt die Head-Pipeline. Es gibt kein
  Polling und kein Auto-Merge.
- **EDIT** ändert Titel und Body. Das Panel zeigt den exakten PATCH (GitHub) oder PUT (GitLab)
  und sendet erst nach **CONFIRM EDIT**. GitHub ändert den Draft-Status nicht; GitLab behält den
  `Draft:`-Präfix.
- **GLOSSARY** erklärt fork, upstream, base, head, PR/MR und checks. Die Begriffe bleiben
  englisch, die Erklärung folgt der UI-Sprache.

### Cache und „Daten veraltet“

Cached GET-Antworten behalten `ETag` und `Last-Modified`. Ein Refresh oder ein abgelaufener
Eintrag sendet `If-None-Match`/`If-Modified-Since`; `304 Not Modified` nutzt den gespeicherten
Body erneut. Fällt das Netz aus, zeigt das Panel die letzten erfolgreichen Daten und markiert sie
als **STALE** statt einen leeren oder falschen frischen Zustand zu zeigen.

## Publish an mehrere Remotes

**Wo:** Repository-Kopf → **publish**.

Ein Lauf pusht den aktuellen Branch zu mehreren Remotes. Ein Provider-Konto ist nicht nötig.

1. Pro Remote ein Ziel anlegen und den Ziel-Branch setzen. Quelle ist der aktuelle lokale Branch.
2. Ein Ziel als **primary** markieren und pro Ziel **required** oder **optional** wählen.
   Hat der Remote Bindings, wähle eines in der **binding**-Zeile. Ein Binding von einem anderen
   Remote wird vor dem Push abgelehnt. Der PR/MR-Vorschlag nach dem Publish nutzt das Binding
   des Primary-Ziels.
3. Optional: `--force-with-lease` oder **tags** pro Ziel, **timeout** für den Lauf.
4. **PUBLISH** zeigt alle Ziele und exakten Befehle. Erst nach Bestätigung startet der Lauf.

Der Push läuft sequenziell, ein `git push --porcelain` pro Ziel. Ein fehlgeschlagenes optionales
Ziel stoppt die übrigen nicht; die Ergebnismatrix zeigt Erfolg, Fehler, Dauer und den redigierten
Befehl. **Retry failed** wiederholt nur die fehlgeschlagenen Ziele. `--set-upstream` gilt nur für
das Primary-Ziel und nur mit expliziter Option.

**CHECK TARGETS** prüft pro gültigem Ziel mit `git ls-remote --heads -- <remote> refs/heads/<dst>`,
ob der Ziel-Branch existiert. Ungültige Ziele werden übersprungen und bekommen eine eigene
Fehlermeldung. Es wird nicht gepusht und keine API aufgerufen.

**PUBLISH RUNS** zeigt die letzten 20 Läufe aus `git-chan/publish-runs.properties`. Das Journal
enthält Fakten und redigierte Befehle; es ist kein Undo und verspricht keinen Rollback.

Nach einem erfolgreichen Primary-Push kann ein aktives API-Binding **create PR/MR** anbieten.
Der Knopf öffnet CONTRIBUTION; erstellt wird nichts automatisch.

## KI-Commit-Nachrichten

Die KI-Unterstützung ist opt-in und nutzt einen OpenAI-kompatiblen Chat-Completions-Endpoint.

1. Endpoint, Modell und API-Key in den Einstellungen eintragen. Externe Endpoints brauchen
   HTTPS; lokales HTTP ist ein expliziter Modus für Ollama/LM Studio.
2. Im Commit-Fenster **GENERATE** drücken. Die App zeigt Endpoint und Payload-Größe.
3. Das Ergebnis füllt nur das Nachrichtenfeld. **Commit** bleibt ein separater Klick.

Standard-Payload ist nur `git diff --cached`. **WORKTREE** nimmt zusätzlich nicht gestagte und
unversionierte Textdateien. `.env`-, Credential-/Key-Dateien und Binärpatches werden übersprungen,
übliche Secrets redigiert, der Diff begrenzt. Redaktion ist best-effort; der Provider erhält den
Rest des Diffs.

Reasoning-Modelle können das Ausgabebudget vor der letzten Zeile verbrauchen. Die App nutzt ein
größeres Budget und wiederholt den Request einmal mit mehr Platz, wenn `finish_reason` `length`
ist. Bleibt die Nachricht leer, ein Nicht-Reasoning-Modell wählen.

Der API-Key liegt getrennt in `ai-credentials.bin` mit eigenem Key, nie in `settings.properties`,
Prompts, Logs oder im Git-Journal. Die Sprache der Nachricht folgt der UI-Sprache (Englisch,
Russisch oder Deutsch).

## Sicherheitshinweise

- Exakte Git-Befehle und Folgen erscheinen vor destruktiven Aktionen.
- Kopierte Befehle werden für die echte Shell zitiert: POSIX, Windows `cmd.exe` oder PowerShell.
- History-Rewrites legen Backup-Refs an und bieten Undo, wo möglich.
- Vom Repository kontrollierte Pfade werden auf Traversal und Symlink-Ausbrüche geprüft.
- Git-Ausgabe ist begrenzt; große Diffs und Vorschauen zeigen einen Hinweis.
- Remote- und Submodule-URLs sind auf `https`, `ssh` und `git` begrenzt; `file://` und `ext::`
  werden abgelehnt, URL-Zugangsdaten redigiert.
- Provider-Tokens werden nie in URL, Kommandozeile, Settings oder Logs geschrieben.
- KI-Payloads sind opt-in, begrenzt und redigiert; der Endpoint bleibt Teil deiner Trust Boundary.
- Es gibt keine Telemetrie.

Die vollständige Liste und offene Restrisiken stehen in `SECURITY_TODO.md` im Repository.

## Fehlerbehebung

### Git wurde nicht gefunden

Öffne den Setup-Bildschirm, prüfe `PATH` und den manuellen Pfad. `git --version` muss im Terminal
funktionieren.

### Windows fällt auf OpenGL zurück

Skiko versucht unter Windows zuerst DirectX 12. Kann der Treiber oder eine Remote-Sitzung kein
Gerät anlegen, fällt die App auf OpenGL zurück. Sie speichert die funktionierende API als
`render.apiFallback` in `settings.properties` und nutzt sie beim nächsten Start. Nach einem
Treiber-Update die App schließen und die Zeile entfernen, um DirectX 12 erneut zu testen. Ein
explizites `SKIKO_RENDER_API` oder `-Dskiko.renderApi` hat Vorrang.

### Push abgelehnt / non-fast-forward

Der Remote hat Commits, die lokal fehlen. Erst fetchen und pullen (merge oder rebase), dann
erneut pushen. Force nur bewusst und möglichst mit `--force-with-lease`.

### Konflikt oder gestoppte Aktion

Öffne den Merge-Editor, löse die Datei, speichere und stage sie. Danach **Continue**. **Abort**
stellt den Zustand vor der Aktion wieder her; uncommittete Änderungen können dabei verloren gehen.

### Detached HEAD

Ein Checkout auf einen Commit ohne Branch ist detached. Erstelle einen Branch am aktuellen HEAD,
bevor du commitest, oder checke den gewünschten Branch aus. Publish verlangt einen Branch.

### Upstream zeigt „not set“

Setze den Upstream im Branch-Menü oder pushe mit `-u`. Ohne Upstream kennt Pull das Ziel nicht.

### Undo ist nicht verfügbar

Undo wirkt nur auf die neueste umkehrbare Aktion. Push, bereits abgeschlossene Aktionen oder ein
geänderter Branch/HEAD können Undo blockieren. Prüfe das HISTORY-Journal und die Backup-Refs.

### `index.lock` existiert

Ein anderer Git-Prozess läuft noch oder wurde abgebrochen. Prüfe zuerst, ob ein Git-Prozess
läuft; lösche `index.lock` nur, wenn keiner mehr aktiv ist. Die App zeigt den Pfad.

### Großer Diff, Patch oder Datei

Die Vorschau ist begrenzt. Nutze den externen Editor oder die Konsole, wenn du den ganzen Inhalt
brauchst. Die App zeigt an, wo gekürzt wurde.

### Datei verworfen, kein Patch

Ohne Patch oder Stash bleibt nur ein früheres Commit oder ein Backup. Prüfe `git reflog`, den
Stash und die Backup-Refs.

### Commit, Branch oder Stash scheint weg

Prüfe `git reflog` und die Backup-Refs. Ein Branch lässt sich aus einem Reflog-Eintrag neu
anlegen. Ein gedroppter Stash ist nicht garantiert wiederherstellbar.

### Remote-Branch überschrieben oder gelöscht

Ein anderer Klon oder ein Bundle kann den alten Commit noch haben. Prüfe das Reflog des Remotes
beim Host und die lokalen Backups. Force-Push überschreibt Remote-History; die App kann das nicht
rückgängig machen.

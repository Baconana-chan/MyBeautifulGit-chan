# MyBeautifulGit-chan 1.1 — release notes

Status: release notes for `v1.1.0`. The manual matrix on real GitHub/GitLab test accounts has not
run yet, so live-account behavior is unverified. See Limits.

## Highlights

- **GitHub and GitLab accounts.** Connect a provider account with a token, re-authenticate it and
  remove it. Tokens live in the encrypted credential store and are never used for `git push`.
- **Adapters per repository.** A connected account is not active until a binding in this repository
  is enabled. Bindings support push-only, selected capabilities and full mode. A binding stores the
  remote's `host/owner/repo` identity; a changed URL blocks API use until **CONFIRM REMOTE**, and a
  missing remote is never followed silently.
- **Contribution panel.** Read the canonical repository, default branch, permissions, contribution
  state and an existing PR/MR. Create a PR/MR only after an exact endpoint and payload preview.
  A read-only repository explains the fork and opens the fork page; the app never creates the fork.
  After creation, an explicit status refresh shows open/merged/closed state, mergeability and a
  checks summary (GitHub check runs, GitLab head pipeline). Title and body can be edited after
  creation with an exact request preview; GitHub draft state and GitLab's `Draft:` prefix are
  preserved as described in the guide. Nothing is merged automatically.
- **Multi-target publish.** Push one branch to several remotes in one run with per-target
  destination, primary/required flags and a result matrix. A target can name one of several
  bindings for its remote; a binding from another remote is rejected. Retry failed targets only.
- **AI commit messages with reasoning models.** The request uses a larger output budget and
  retries once with more room when a reasoning model spends the budget before the final message.
- **German interface and documentation.** Full German strings, `de-*` locale detection, saved
  language and German AI commit-message prompts. `README.de.md` and the German user guide at
  `/docs/de` cover the main workflows; the English guide links to the German edition.
- **Account checks.** Verify a token with `GET /user`, see reported scopes and pause an account
  without deleting its token. The connect and re-auth forms name the needed scopes for classic and
  fine-grained GitHub PATs and for GitLab PATs. Fine-grained GitHub PATs need **Checks: read** for
  the checks summary; without it the summary stays unknown.
- **Conditional provider cache.** GET metadata keeps `ETag` and `Last-Modified`. A refresh sends
  the validators and a `304 Not Modified` reuses the cached body. If the network fails, the panel
  keeps the last successful data and marks it **STALE**.
- **Account usage.** Each account card shows **used by N known repositories** and lists them by
  name and path, including repositories with inactive bindings. Only open tabs and recent
  repositories are counted, so the number can be lower than the real total.
- **Per-repository API settings.** Cache TTL and default PR/MR base branch, draft flag and
  title/body templates.
- **Publish controls.** Per-target tag push, a configurable per-run timeout and an explicit
  **CHECK TARGETS** action that runs `git ls-remote --heads` without pushing.
- **Publish journal.** A separate per-repository journal keeps the last 20 runs with target
  results, redacted commands, durations and bounded error text. It is not an undo log.
- **PR/MR suggestion.** After a successful primary push, an active API binding for that remote can
  open CONTRIBUTION with a **create PR/MR** button. Nothing is created automatically.

## Behaviour and safety

- Windows renderer fallback is remembered: after a failed DirectX 12 device, the working API is
  stored in `settings.properties` and used on later starts. An explicit `SKIKO_RENDER_API` or
  `-Dskiko.renderApi` still wins.
- Packaged builds pass `--enable-native-access=ALL-UNNAMED`, so the JNA-based Windows title bar
  works on JDK 25 without warnings and stays ready for newer JDKs.
- No hidden push, fork, remote rewrite or merge. Every network action is explicit and confirmed.
- Dangerous capabilities in full mode stay off until they are confirmed separately.
- Provider errors keep Git usable: 401, 403, 429, 5xx and offline states show what is known instead
  of false permissions.
- Publish is sequential and not atomic across hosts. A failed optional target does not undo
  successful ones.
- `--set-upstream` applies only to the primary publish target. `--force` is not offered for several
  targets; `--force-with-lease` is a per-target opt-in.

## Limits

- One Git credential per host: two accounts on the same host cannot be separated by the credential
  helper in 1.1.
- Self-hosted and unknown hosts stay Level 1: no provider API, no guessed permissions.
- The manual matrix on real GitHub/GitLab accounts (public, private, own, collaborator, fork) has
  not run.
- Checks, reviews, comments, auto-merge and OAuth are not part of 1.1.
- The German UI and documentation still need a native-speaker review; the German guide also needs
  a narrow-layout check.

## Upgrade notes

- Per-repository bindings and publish targets are stored in `git-chan/adapters.properties` inside the
  common Git directory. Existing repositories need no migration. PR/MR title and body templates
  stay in the same file and only prefill the create form.
- The publish journal is stored in `git-chan/publish-runs.properties` and keeps the last 20 runs.
  It contains no credentials and is safe to delete.
- Provider accounts are global and optional. Existing Git workflows work without them.

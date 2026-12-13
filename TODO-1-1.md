# TODO 1.1 — adapters, multi-target publish и немецкая локализация

Статус: **ревью 1.1 выполнено 2026-12-13**. Подготовка релиза `v1.1.0` выполнена:
версия приложения, README/README.de, сайт, упаковка и release notes переведены на 1.1.
P0-ядро реализовано: модели, bindings, multi-target publish, GitHub/GitLab API, CONTRIBUTION,
немецкий UI и user guide.
Workstreams A–F закрыты **не полностью**: B2, B3, D2 и F закрыты 2026-12-13 (кнопка
страницы fork для read-only, локализованные подсказки по scopes токена, счётчик
«used by N known repositories», журнал publish run и предложение PR/MR после publish).
По E2/E3 сделана кодовая часть: локализованы a11y-подписи и длинные статусы, обновлён user
guide, добавлены немецкий README и страница `/docs/de`. Открыты ручные проверки E (визуальный
layout и ревью носителя), ручная матрица на реальных аккаунтах и Definition of Done. Полный
список — в
[разделе «Ревью»](#ревью-2026-12-13).
Это не обещание
даты и не замена основному [TODO.md](./TODO.md): здесь только объём 1.1 и явно
отложенные вещи.

## Ревью 2026-12-13

Проверены все пункты 1.1 по коду и тестам. `[x]` стоит только там, где есть реализация
и, где применимо, тест. A1, B2, B3, D2 и F закрыты 2026-12-13. Открытые пункты перечислены ниже. Providers/Accounts и publish targets живут не в Settings,
а в ADAPTERS и PUBLISH — это осознанное решение, пункты отмечены как выполненные.

Открытые пункты:

- E: ручная проверка немецких строк на обрезку и ревью носителем; немецкая документация
  (`README.de.md`, `/docs/de`) — черновик до ревью носителя.
- Матрица и Definition of Done: нужны реальные тестовые аккаунты GitHub/GitLab.

P1 закрыт отдельно 2026-12-13 (немецкий README/user guide); раздел 1.3 не входит в 1.1
и оставлен без отметок.

База: desktop 1.0 с уже готовым **M11 Level 1 — Custom Git Host** (разбор remote,
`insteadOf`, несколько URL и локальный preflight без API). Android в 1.1 не входит.

## 0. Цель релиза

1.1 должна дать первые **Level 2** адаптеры для GitHub и GitLab и сделать интерфейс
полноценно доступным на немецком, не ломая offline-сценарии и обычные Git-операции.

Главный принцип остаётся прежним: адаптер **показывает проверенные данные и предлагает
явные действия**, а не угадывает права и не делает fork/PR за пользователя.

При этом «адаптер» — не один монолитный объект. В модели три независимых слоя:

1. **Подключение (connection)** — аккаунт, host, токен и scopes. Оно глобальное и не
   означает, что провайдер что-то делает в конкретном репозитории.
2. **Активация (binding)** — явно включённая связка «репозиторий + remote + подключение»
   с выбранным режимом и capabilities. Подключённый аккаунт без активного binding
   не участвует ни в push, ни в API-запросах.
3. **Publish target** — цель push: remote/URL, mapping веток и политика force. Push-only
   цель работает без API-токена и без provider-адаптера, поэтому одну ветку можно
   отправить в GitHub, GitLab, Bitbucket, Gitee и локальную Gitea одной кнопкой, даже
   если API-адаптеры для части этих хостов появятся позже.

Push — всегда явное действие с превью целей; «подключено» и «активно» — разные состояния.

## 1. Что входит и что нет

M11 coverage: берём M11.1 (identity/accounts/cache), M11.2 (GitHub/GitLab API),
M11.3 (state matrix), M11.4 (preflight + compare/create) и M11.5 (security/glossary).
Из M11.6 в 1.1 входят только первые два **API-адаптера**; push-only targets работают с
любым хостом и не требуют API-адаптера.

### 1.1. Обязательно для 1.1 (P0)

- [x] Provider-фундамент: общая модель **подключений, активаций и bindings**, HTTP-клиент,
      аккаунты, ошибки, кэш, rate limit и offline-поведение. Подключённый аккаунт не активен,
      пока binding явно не включён в репозитории.
      Реализовано: `ForgeAccounts` + `ForgeAccountManager`/`ForgeAccountStore`,
      `ForgeCredentialStore`, `ForgeApiClient` на JDK `HttpClient`, `ForgeCache`,
      `ForgeRateLimiter` и `resolveAdapterBinding`. UI активации — следующий пункт P0.
- [x] Push-only publish targets: remote + branch mapping + обычные Git credentials, без
      API-токена. Несколько целей на репозиторий и один запуск на все активные цели.
- [x] Режимы binding: `PushOnly` / выбранные capabilities / `Full`. Неподдерживаемые
      capability видны, но disabled с причиной; `Full` не включает опасные действия без
      отдельного подтверждения.
      Реализовано: `planAdapterBinding`/`ForgeCapabilityEntry` с причинами блокировки,
      `confirmedCapabilities` в binding и `AdapterStore`, диалог ADAPTERS с режимами,
      capability-строками, выбором аккаунта и отдельным подтверждением опасных в `Full`.
- [x] GitHub-адаптер: identity, метаданные репозитория, права, contribution state,
      поиск существующего PR, compare URL и создание PR.
      Реализовано: `GitHubAdapter` + модели `ForgeRepository`/`ForgePermissions`/
      `ForgePullRequest`, capability-gating через `ForgeBindingStatus`, повторная проверка
      открытого PR перед POST и инвалидация кэша после создания.
- [x] GitLab-адаптер: то же для merge request, включая вложенные группы.
      Реализовано: `GitLabAdapter` + `ForgeRepositoryRef.validNamespace` для вложенных
      namespace, URL-encoded `path_with_namespace`, маппинг `project_access`/`group_access`
      в permissions, MR lookup с фильтром по source project, создание MR на source-проекте
      с `target_project_id` для форка и draft через `Draft:` в title.
- [x] Интеграция в приложение: панель contribution, выбор аккаунта, preflight,
      подтверждение действий и открытие результата в браузере.
      Реализовано: `ContributionDialog` + `ForgeContributionService`, выбор binding и
      аккаунта, локальный/API-preflight, preview точного запроса, подтверждение,
      открытие PR/MR/compare в браузере; «connected ≠ active» сохранён.
- [x] Немецкая локализация интерфейса: `Language.DE`, полный `GermanStrings`,
      переключатель языка, сохранение `ui.language=de`, немецкий язык AI-сообщений.
      Реализовано: `GermanStrings` в `shared/src/i18n`, `Language.fromCode` для `de-*`,
      переключатель из `Language.entries`, `AiMessageLanguage.German` и prompt «German».
      Ручная проверка обрезки длинных строк и ревью носителя остаются открытыми.
- [x] Unit/contract-тесты: модели, активация, capability-план, store, GitHub/GitLab adapters,
      publish plan/targets, redaction и remote-разбор.
- [ ] Ручная матрица на реальных тестовых аккаунтах GitHub/GitLab (public/private, own,
      collaborator, fork, expired token, rate limit). Нужны токены; в этой среде не выполнялась.
- [x] User guide: разделы про provider accounts, contribution и multi-target publish в
      `website/content/docs/index.md`; черновик `RELEASE-NOTES-1.1.md`.
      README не менялся: в рабочем дереве уже были посторонние правки.
- [x] Проверка Level 1 Custom Git Host без сети и аккаунта: `ForgeRepositoriesTest`
      (custom/self-hosted host не резолвится в провайдера) и существующие тесты «нет аккаунта —
      нет запроса».

Multi-target publish входит в P0: это самый короткий путь к «одной кнопке», и он не требует
API-адаптеров. Если 1.1 придётся сокращать, он переносится в 1.2 целиком (вместе с пунктом
DoD), а не в полуфичу.

### 1.1.1. Первый срез P0 (реализовано)

- [x] Доменные модели в `shared/src/domain/forge/`: `ForgeProvider` (descriptor по точному
      host), `ForgeConnection`, `RepoAdapterBinding`, `AdapterMode`, `ForgeCapability` с
      зависимостями и `requiresConfirmation`, `PublishTarget`, `ContributionState`.
- [x] Чистый `buildPublishPlan`: валидация source/remote/destination/дублей/primary/force,
      отдельный argv на цель, `--set-upstream` только primary и только по opt-in, retry
      только failed, агрегация required/optional.
- [x] Per-repo настройки в `git-chan/adapters.properties` (common git dir): schema version,
      atomic write, owner-only, без токенов и URL с credentials.
- [x] `RepoController.publish(...)`: последовательные `git push --porcelain`, таймаут,
      partial success, результат по каждой цели; ошибка одного optional target не отменяет
      успешные.
- [x] Диалог PUBLISH: кнопка в шапке репозитория, список целей, branch mapping, primary,
      required/optional, `--force-with-lease` per target, превью точных команд, матрица
      результатов и retry failed.
- [x] Тесты: `PublishPlanTest` (9), `ForgeCapabilityTest` (5), `AdapterStoreTest` (5),
      `PublishTargetsTest` (3) на двух локальных bare-remote.
- [x] Попутно исправлен существующий баг `CliGitBackend.withProgressFlag`: внутри `buildList`
      `first()`/`drop(1)` обращались к пустому builder, поэтому push/fetch/pull через
      `runControlled` падали с `List is empty.`.
- [x] Панель Providers реализована внутри ADAPTERS: provider accounts, connect, re-auth,
      remove и provider default.
- [ ] Осталось по 1.1: ручная матрица на реальных аккаунтах. Release notes обновлены для
      `v1.1.0`; live-проверка провайдеров остаётся открытой.

### 1.2. Полезно, но не блокирует 1.1 (P1)

Эти пункты берём только после зелёного P0; иначе переносим в 1.2:

- [x] Статус PR/MR после создания: open/merged/closed, checks summary, mergeability.
      Реализовано: `ForgePullRequestStatus` + `pullRequestStatus` (GitHub) и
      `mergeRequestStatus` (GitLab), кнопка `REFRESH STATUS` в блоке CREATED. GitHub читает
      check runs только при capability `checks`; GitLab — `head_pipeline`. Запрос только по
      явному действию, без polling и auto-merge. Тесты: `GitHubAdapterTest` (2),
      `GitLabAdapterTest` (1), `ForgeContributionServiceTest` (3: canonical target,
      source-проект, неактивный binding без запроса).
- [x] Шаблоны title/body и расширенное редактирование после создания.
      Шаблоны уже были в A5 (`api.prTitle`/`api.prBody` в ADAPTERS → API SETTINGS). Добавлено
      редактирование после создания: `EDIT` в блоке CREATED, точное превью PATCH (GitHub) /
      PUT (GitLab) и подтверждение. GitHub не меняет draft state; GitLab сохраняет `Draft:`.
      Тесты: `GitHubAdapterTest` «edit updates title and body with an exact patch»,
      `GitLabAdapterTest` «edit updates an mr through the source project and keeps a draft prefix».
- [x] Мини-глоссарий fork/upstream/base/head/PR/MR/checks в панели.
      Реализовано: раскрывающийся `GLOSSARY` в CONTRIBUTION с определениями на EN/RU/DE;
      термины остаются английскими. Ссылки не открываются, сеть не используется.
- [x] ETag/Last-Modified кэш с явным «данные устарели», если сеть недоступна.
      Реализовано: `ForgeApiClient` хранит ответ вместе с его headers, отправляет
      `If-None-Match`/`If-Modified-Since`, обрабатывает `304` как обновление записи кэша и
      сохраняет stale body при network/offline/server failure. CONTRIBUTION показывает
      `[STALE]` и явную подсказку. Тесты: `ForgeApiClientTest` (3 новых: validators + 304,
      `304` без записи, expired entry revalidation); существующие offline/5xx stale-тесты.
- [x] Немецкий перевод README/user guide (не только UI).
      Реализовано: `README.de.md` (отдельный файл, `README.md` не менялся) и
      `website/content/docs/de.md` (маршрут `/docs/de`, ссылка EN↔DE в docs-layout).
      Переводы покрывают функции, сборку, конфигурацию, безопасность, provider accounts,
      CONTRIBUTION, publish и troubleshooting. Проверено: `cd website && npm run generate` —
      `/docs/de` prerendered, `<html lang="de">`, title «Benutzerhandbuch», ссылка EN↔DE в
      шапке. Это черновик до ревью носителя: E3 остаётся открытым, как и визуальная проверка
      узкого layout.

### 1.3. Явно после 1.1

- [ ] API-адаптеры Gitea/Forgejo/Codeberg и остальных хостов из M11.6. Push-only targets
      для этих хостов доступны уже в 1.1 и от API-адаптера не зависят.
- [ ] GitHub Enterprise Server, self-hosted GitLab, настраиваемый API base URL.
- [ ] OAuth/device flow; в 1.1 только PAT.
- [ ] Автоматический fork, автоматическое добавление `upstream`, скрытый/фоновый push.
      Явный multi-target publish входит в 1.1.
- [ ] Reviews, comment threads, resolve conversation, update branch, auto-merge.
- [ ] Android, auto-update install, другие крупные фичи 1.0.
- [ ] Долги/баги 1.0, обнаруженные после релиза; чинить по severity, не расширять ими 1.1.
- [ ] Любой тяжёлый рефакторинг, не нужный для P0.

## 2. Что уже есть и можно переиспользовать

- `RemoteUrlParser` и `RemoteProfile` из Level 1: host, owner/repo, transport,
  несколько fetch/push URL, `insteadOf`, local/unknown.
- `RemoteManagerDialog`: выбранный remote, URL, HEAD, local preflight.
- `CredentialStore`/`AppPaths`: AES-GCM-хранилище и owner-only permissions; сейчас
  отдельные файлы для HTTPS-токена и AI-ключа.
- `DesktopActions.openUrl()`: открытие разрешённого http(s)-URL в браузере.
- `kotlinx.serialization` и `java.net.http.HttpClient` (JDK 25) — можно не добавлять
  новый HTTP-фреймворк в 1.1.
- `Language`/`Strings`: EN/RU и полный интерфейс строк; немецкий добавляется как
  третий язык, а не отдельный слой UI.
- Существующие push/fetch/branch managers: API-адаптер не должен их подменять.
- `PushOptions`/`pushArgs`, `PushManagerDialog`, `pushBranch()`/`push()`: готовый Git-push,
  который publish-слой переиспользует по одному вызову на цель.
- Git credential helper/SSH agent: обычная аутентификация push. Provider PAT не должен
  подменять Git credentials и не должен попадать в URL/команду.

## 3. Workstream A — provider-фундамент

### A1. Модель и границы

- [x] Вынести общие модели в `shared/src/domain/forge/`:
      `ForgeProvider` (descriptor), `ForgeConnection` (аккаунт + host + credential ref),
      `RepoAdapterBinding`, `AdapterMode`, `PublishTarget`, `ForgeRepository`,
      `ContributionState`, `ForgeCapabilities`, `PullRequestSummary`, `ForgeError`.
- [x] `ForgeProvider` — это **descriptor** (hosts, auth methods, capabilities, config schema),
      а `ForgeConnection` — конкретный аккаунт. Один провайдер может иметь несколько
      подключений: github.com + enterprise, gitlab.com + self-hosted, два аккаунта.
- [x] `RepoAdapterBinding` — стабильный UUID на связку «репозиторий + connection? + remote»:
      `active`, `mode`, `enabledCapabilities`, `config`. Binding без connection — валидный
      push-only target.
- [x] `ForgeConnection.enabled` — глобальный pause без удаления токена;
      `RepoAdapterBinding.active` — участие в конкретном репозитории. Новый binding
      создаётся выключенным.
- [x] `AdapterMode`: `PushOnly` (только Git push), `Selected` (явный набор capabilities),
      `Full` (все поддерживаемые адаптером). `Full` не означает admin/force/merge;
      опасные операции остаются отдельными подтверждениями.
- [x] Capabilities описываются дескрипторами с зависимостями и `dangerous`-флагом
      (например, create PR требует repo metadata; checks требует PR read). UI показывает
      недоступные capability disabled с причиной, а не прячет их.
- [x] `ContributionState` должен содержать `state`, `reason`, `evidence`, `confidence`
      (как в M11.3), а не только enum. Порядок определения:
      `OWN` (канонический репозиторий принадлежит аккаунту) → `COLLABORATOR` (push в чужой
      канонический репозиторий) → `FORK` (origin — форк с parent/upstream) → `READ_ONLY`
      (remote есть, но подтверждённых push-прав и форка нет) → `UNKNOWN` (нет данных/аккаунта,
      несколько аккаунтов, сеть/API недоступны). `READ_ONLY` нельзя выводить из 404 или
      отсутствия токена.
- [x] Адаптер разрешается только по точному host из `RemoteProfile`:
      `github.com` → GitHub, `gitlab.com` → GitLab. Неизвестный/self-hosted host
      остаётся Level 1 (`CUSTOM`/`UNKNOWN`), без догадок.
- [x] Binding разрешается по явному `connectionId` + remote, а не только по host. Один
      remote может иметь несколько bindings (например, fork и upstream), но активный
      publish target выбирается явно. Remote rename/URL change не должен молча
      перенаправлять binding: хранить name + normalised identity и просить подтверждение.
      Реализовано: `remoteIdentity` = `host/owner/repo`; legacy bindings получают его при
      load/save, не перезаписывая сохранённое. `ForgeRemoteState` и состояния
      `RemoteMissing`/`RemoteChanged` блокируют API до подтверждения. В ADAPTERS есть
      `[CONFIRM REMOTE]`; при пропавшем remote — выбор другого remote. UI разрешает несколько
      bindings на один remote (каждый с коротким `#id`), а publish target имеет явный выбор
      `binding`/`none`; план отклоняет binding другого remote. PR-предложение использует
      выбранный binding primary-цели. CONTRIBUTION показывает binding с account и `#id`.
      Тесты: `ForgeActivationTest` (16), `PublishPlanTest` (15), `AdapterStoreTest` (7).
- [x] `Connected` (connection) и `Active` (binding) — разные состояния. Отключение binding
      не удаляет токен; удаление connection отключает все его bindings (сами bindings
      остаются и ждут re-auth), но не трогает Git credentials и remote.
- [x] Capabilities относятся к API, а не к push: identity, permissions, PR/MR lookup,
      create, checks, reviews. Push — отдельный publish-слой. Отсутствующая capability =
      `UNKNOWN`, а не «не поддерживается вообще».
- [x] Push-only binding не требует connection/token и работает для неизвестного/self-hosted
      хоста; API-панель для него показывает только Level 1 preflight.
- [x] Bindings и настройки целей хранятся per-repo в common git dir
      (`git rev-parse --git-common-dir`), `git-chan/adapters.properties`: schema version, atomic
      write, owner-only, без секретов и URL с credentials. Properties выбран вместо JSON,
      потому что `kotlinx.serialization` подключён без compiler plugin; формат тот же
      версионированный и атомарный. Глобальные connections — в app
      config + encrypted store. Активация не переносится вместе с клоном; linked worktrees
      используют общий файл.
- [x] Provider-код не должен менять `RemoteProfile` и не должен сам менять Git config.

Минимальный контракт (имена рабочие, фиксируются до кода):

| Модель | Поля |
|---|---|
| `ForgeProvider` | `id`, `hosts`, `authMethods`, `capabilities`, `configSchema` |
| `ForgeConnection` | `id`, `providerId`, `host`, `baseUrl?`, `account`, `credentialRef`, `enabled`, `state` |
| `RepoAdapterBinding` | `id`, `repoId`, `connectionId?`, `remote`, `active`, `mode`, `capabilities`, `config` |
| `PublishTarget` | `id`, `bindingId?`, `remote`, `destinationRef`, `force`, `tags`, `required` |
| `PublishRun` | `id`, `sourceRef`, `targets`, `results`, `startedAt` |

`connectionId = null` — валидный push-only target. `PublishTarget` без binding тоже допустим,
если remote уже настроен вручную; binding добавляет к цели API-возможности.

### A2. HTTP и JSON

- [x] Ввести `ForgeHttpClient`-абстракцию; desktop-реализация — JDK `HttpClient`.
- [x] HTTPS-only, фиксированные base URL: `https://api.github.com` и
      `https://gitlab.com/api/v4`. В 1.1 не принимать произвольный base URL.
- [x] Не отправлять `Authorization`/`PRIVATE-TOKEN` на другой host после redirect;
      cross-host redirect отклонять.
- [x] Таймауты, отмена корутины, ограничение размера ответа и тела ошибки.
- [x] JSON через существующий `kotlinx.serialization`; все необязательные поля nullable.
- [x] Не логировать request/response headers и token; тела ошибок — только после
      redaction и с лимитом.
- [x] Тесты на fake HTTP server: success, 401, 403, 404, 409/422, 429, 5xx, timeout,
      malformed JSON, redirect.

### A3. Аккаунты и токены

- [x] Не использовать один общий `credentials.bin` для провайдеров: добавить
      provider credential store с ключом по `(provider, host, accountId)`.
      Формат — такой же AEAD-подход, атомарная запись, owner-only permissions.
- [x] Хранить token отдельно от `settings.properties`, Git remote URL и command log.
- [x] Метаданные connection (provider, host, login, id, scopes, last validated) — без
      секрета; активный аккаунт хранится явно. Binding ссылается на `connectionId`, а не
      на login.
- [x] Push credentials не дублируются в provider store: push идёт через Git credential
      helper/SSH. Если один host используется двумя аккаунтами, UI предупреждает об
      ограничении Git credentials; per-target override — после 1.1.
- [x] Поддержать несколько аккаунтов на провайдера; при неоднозначности не выбирать
      автоматически — показать выбор.
- [x] Удаление аккаунта удаляет token и не затрагивает Git credentials.
- [x] Добавить тест: token не появляется в settings/log/command preview; после удаления
      аккаунта повторный запрос требует входа.

### A4. Кэш, rate limit и offline

- [x] TTL-кэш метаданных per account/repository для UI; условные запросы
      ETag/Last-Modified — P1.
- [x] Обрабатывать `X-RateLimit-Remaining/Reset` (GitHub) и `Retry-After`;
      не делать автоматических retry-циклов.
- [x] 401 → «нужен вход», 403 → «нет прав или rate limit» с evidence, 404 →
      «репозиторий/PR не найден», 429 → время повтора, 5xx/network → stale/UNKNOWN.
- [x] Сетевой сбой не блокирует remote manager, status, fetch, push и обычные Git-команды.
- [x] Не опрашивать API при открытии репозитория или выборе remote без явного действия;
      refresh/открытие provider-панели — явные триггеры.

### A5. Подключения, активация и настройка binding (реализовано)

Статус: аккаунты (scopes, pause, verify, re-auth, remove), режимы, push tags/timeout,
API-настройки, проверка connection через `GET /user` и явная проверка push-target через
`git ls-remote` есть.

- [x] Экран Providers: список connections, статус (connected/expired/error), аккаунт,
      re-auth, remove; у binding — отдельный active. «Подключено» не включает провайдера
      ни в одном репозитории.
- [x] Показ scopes и глобальный pause (`enabled`) в UI аккаунтов; модель и store
      поддерживают `enabled`, но переключателя нет.
      Проверено по коду и тестам: карточка показывает `scopes: …` или `scopes: not reported`,
      кнопка `pause`/`resume` вызывает `ForgeAccountManager.setEnabled` и сразу обновляет
      список аккаунтов. Store и `setEnabled` покрыты `ForgeAccountStoreTest`;
      заблокированный API для disabled connection — `ForgeActivationTest` и
      `ForgeCapabilityTest`.
- [x] Активация — переключатель на binding в настройках репозитория; отдельно от connection.
- [x] Режимы: `PushOnly` / `Selected` / `Full`. При `Selected` — чекбоксы capabilities с
      зависимостями; при `Full` — сводка «что включится», опасные capability остаются
      выключенными до отдельного подтверждения.
- [x] Настройки binding: remote и branch mapping (local → target), push tags,
      force policy (None/Lease; Force только в одиночном push и с подтверждением), timeout,
      required/optional target, порядок. URL override не предлагается: цель ссылается на
      существующий remote; новый remote добавляется только явным действием с preview.
- [x] API-настройки: cache TTL, PR defaults (base/draft/title/body), rate limit notes.
      Account и scopes — в списке аккаунтов. Настраиваемый base URL — после 1.1 (см. 1.3).
- [x] Проверка connection: `GET /user` по кнопке verify; `git ls-remote` не вызывается при
      открытии репозитория.
- [x] Явная проверка push-target: кнопка **CHECK TARGETS** в PUBLISH выполняет
      `git ls-remote --heads -- <remote> refs/heads/<dst>` по каждой цели. Показывает
      «ветка существует», «ветки ещё нет» или ошибку доступа, не делает push и не вызывает API.
      Неверный remote или ветка получают отдельную ошибку и пропускаются без запуска
      `ls-remote`. Тесты: `PublishTargetsTest` «check targets reports an existing and a missing
      branch» и «invalid targets are rejected before ls-remote starts».
- [x] Удаление connection/binding не делает скрытый `remote remove`/`set-url` и не трогает
      Git config; пользователь видит, что именно останется.

## 4. Workstream B — GitHub

### B1. Чтение

- [x] `GET /user`: login/id/name; identity только после успешной проверки token.
- [x] `GET /repos/{owner}/{repo}`:
      `default_branch`, `html_url`, `fork`, `parent`, `source`, `permissions.push`,
      `permissions.admin` (если поле отсутствует — `UNKNOWN`).
- [x] Публичный репозиторий без token: только публичные метаданные; permissions и
      contribution state остаются `UNKNOWN`, не `READ_ONLY`.
- [x] Учитывать канонический репозиторий: `source`/`parent` для форка; не считать
      `origin` каноническим только по имени.
- [x] GitHub REST headers: `Accept: application/vnd.github+json`,
      `X-GitHub-Api-Version: 2022-11-28`, корректный User-Agent.

### B2. PR-сценарий

- [x] `GET /repos/{owner}/{repo}/pulls?state=all&head=<owner>:<branch>&base=<base>`
      для поиска существующего PR; не создавать дубликат.
- [x] Compare URL строить только из проверенных `html_url` (GitHub) или `web_url`
      (GitLab), host/owner/repo/branch; при невозможности — manual URL.
- [x] `POST /repos/{owner}/{repo}/pulls` с `title`, `body`, `head`, `base`, `draft`.
- [x] Перед POST показать: репозиторий, base/head, title/body, draft, endpoint и метод;
      создание только после подтверждения.
- [x] После успеха показать номер/URL PR и обновить панель; никакого auto-merge.
- [x] Если ветка ещё не на remote — объяснить и открыть существующий push flow;
      не делать push автоматически.
- [x] Для fork: `origin` — head, upstream/parent — base; base/head можно выбрать вручную.
      Автоматический fork API в 1.1 не обязателен.
- [x] Для read-only: объяснить fork и открыть страницу fork; не выполнять `POST fork`
      без отдельного дизайна и подтверждения.
      Реализовано: `ContributionSnapshot.forkUrl` строится из проверенного `html_url`
      (`/fork` для GitHub, `/-/forks/new` для GitLab); кнопка `OPEN FORK PAGE` открывает
      страницу в браузере и не делает fork. Тест `ForgeContributionServiceTest`
      «read only repository explains the block instead of offering creation» проверяет URL.

### B3. Токены

- [x] Classic PAT: минимально `repo` для private/PR; `public_repo` для public, если
      достаточно. Fine-grained PAT: Metadata read, Contents read, Pull requests write,
      Checks read; точный набор проверить на тестовом аккаунте.
      Реализовано: локализованные подсказки у поля token в connect и re-auth
      (`adapterTokenScopesGitHub`/`adapterTokenScopesGitLab` на EN/RU/DE) и раздел scopes
      в user guide. Живая проверка точного набора остаётся в ручной матрице.
- [x] Не использовать provider PAT как Git push credential; push остаётся задачей
      существующей Git-аутентификации.
- [x] В UI объяснить разницу между GitHub token и Git remote credentials.

## 5. Workstream C — GitLab

### C1. Чтение

- [x] `GET /user`: id/username/name.
- [x] `GET /projects/:id`, где `:id` — URL-encoded `path_with_namespace`
      (включая вложенные группы, например `group/sub/repo` → `group%2Fsub%2Frepo`).
- [x] Использовать `default_branch`, `web_url`, `path_with_namespace`,
      `forked_from_project`, `permissions.project_access.access_level` (и `group_access`,
      если GitLab его отдаёт). Не выводить права из 404 или отсутствия token; access level
      трактовать только как подтверждённое evidence.
- [x] Публичный проект без token: только публичные метаданные; права — `UNKNOWN`.
- [x] Не угадывать host как GitLab по имени папки; self-hosted GitLab остаётся Level 1.

### C2. MR-сценарий

- [x] `GET /projects/:id/merge_requests?state=all&source_branch=<head>&target_branch=<base>`
      для поиска существующего MR.
- [x] Compare URL из проверенного `web_url` и веток; fallback — manual URL.
- [x] `POST /projects/:id/merge_requests` с `source_branch`, `target_branch`, `title`,
      `description`; для fork явно выбирать target project и использовать поддерживаемый
      GitLab API-параметр для target, а не считать source и target одним проектом.
      Draft оформлять через `Draft:` в title, а не несуществующим полем.
- [x] Показывать project, source/target, title/description, endpoint и метод до POST;
      создание только после подтверждения.
- [x] После успеха — `iid`, URL, состояние; не делать auto-merge и не удалять
      source branch автоматически.
- [x] Для fork использовать `forked_from_project`; base/head можно выбрать вручную.
- [x] Токены: `read_api` для чтения, `api` для создания MR; `read_user` для `/user`.
      Не передавать token query-параметром; использовать `PRIVATE-TOKEN` header.

## 6. Workstream D — приложение и UX

### D1. Contribution-панель

- [x] Добавить панель **CONTRIBUTION** в remote manager (или отдельную вкладку,
      если панель не помещается), не ломая Level 1 preflight.
- [x] Состояния панели: signed out, loading, public-only, connected, stale/offline,
      rate limited, UNKNOWN, error.
- [x] Показывать: аккаунт, canonical repository, default branch, fork/upstream,
      permissions evidence, `ContributionState` с reason/confidence, существующий PR/MR.
- [x] Network preflight: текущая ветка, dirty state, upstream, ahead/behind, коммиты вне
      base и наличие ветки на remote через provider API; при недоступности — manual URL
      и явное объяснение, без ложного «готово к PR».
- [x] Кнопки: refresh, open compare, open existing PR/MR, sign in/manage account,
      create PR/MR, open fork page (если включено). Все сетевые действия — явные.
- [x] Base/head выбираются вручную при `FORK`/`UNKNOWN`; никаких догадок по `origin`.
- [x] Для `READ_ONLY` объяснить fork до push; не показывать ложную кнопку создания PR.
- [x] Для `UNKNOWN` показать, каких данных не хватает, и оставить ручной URL.

### D2. Настройки и аккаунты

Статус: аккаунты и publish targets есть (в ADAPTERS и PUBLISH). Счётчик
«used by N known repositories» и список репозиториев добавлены 2026-12-13. Считаются
только известные приложению репозитории (открытые и недавние), поэтому число может быть
меньше реального.

- [x] Раздел Providers/Accounts: connections (GitHub, GitLab, ...), token, scopes hint,
      удалить аккаунт, выбрать активный. Реализовано в ADAPTERS; проверка connection через
      `GET /user` открыта в A5.
- [x] Publish targets: remote, branch mapping, primary/required/optional, force-with-lease —
      в PUBLISH; active и mode binding — в ADAPTERS. Отдельного экрана Settings нет.
- [x] Connection card показывает «connected as …» и «used by N known repositories»; activation
      toggle находится на binding, а не на глобальной карточке.
      Счётчик и список имён/путей известных репозиториев: `AccountUsage`, тест
      `AccountUsageTest` (2). Неактивные bindings тоже считаются и помечаются `inactive`:
      удаление аккаунта затронет и их. Сканируются открытые и недавние репозитории.
- [x] Пароль/токен вводится как secret field; после сохранения значение не показывается.
- [x] Явно предупредить, что token даёт доступ к API, а push использует отдельные
      Git credentials.
- [x] Не хранить token в `settings.properties`, command history, логах или URL.
- [x] Добавить состояние «токен истёк/отозван» и кнопку повторного входа.

### D3. Действия и безопасность UX

- [x] Создание PR/MR — только после подтверждения с итоговым payload.
- [x] Не делать скрытый push, fork, remote add/set-url или merge.
- [x] Multi-target publish показывает все цели и команды до запуска; partial success
      отображается явно, retry — только failed.
- [x] При отсутствии upstream показать точную команду и открыть существующий push flow.
- [x] Все внешние URL проверять: https, ожидаемый provider host; не открывать
      произвольный URL из API без проверки.
- [x] Добавить i18n-строки для новых панелей/ошибок; строки не должны содержать
      технические токены или сырые response bodies.
- [x] Обновить command palette: refresh contribution, open PR/MR, manage accounts;
      destructive/опасные действия явно помечены.

## 7. Workstream E — немецкая локализация

### E1. Языковая инфраструктура

- [x] Добавить `Language.DE("de", "DE", GermanStrings)`.
- [x] `Language.fromCode` распознаёт `de`, `de-DE`, `de-AT`, `de-CH`; неизвестный
      язык по-прежнему fallback EN.
- [x] `Language.entries` автоматически даёт DE в переключателе шапки и Settings.
- [x] Сохранять `ui.language=de` в `settings.properties`; системная локаль `de-*`
      выбирается при первом запуске.
- [x] Обновить `GitLocator`/install-screen заголовок и все места, где сейчас есть
      отдельные EN/RU ветки.

### E2. Полный GermanStrings

- [x] Реализовать `GermanStrings : Strings` для **всех** свойств интерфейса; компилятор
      должен ловить пропуски, а не runtime fallback.
- [x] Перевести новые provider/contribution/account строки одновременно с их добавлением,
      не оставляя английские обрывки в немецком UI.
- [x] Терминальные заголовки (`START`, `CHANGES`, `HISTORY`, команды Git) остаются
      английскими по существующему визуальному языку; переводить только пояснения.
- [x] Зафиксировать глоссарий: Branch/Commit/Merge/Rebase/Remote/Stash/PR/MR/Check
      используются единообразно; не переводить имена команд и флагов.
- [ ] Проверить длинные немецкие строки на обрезку в узких панелях, диалогах и тостах;
      при необходимости сокращать, а не ломать layout.
      Статический аудит 2026-12-13: длинные статусы аккаунтов сокращены
      (`adapterStatusInactive`, `Connection*`, `RemoteChanged`), строки с `maxLines`/ellipsis
      проверены. Визуальная проверка в запущенном GUI не выполнялась.
- [ ] Проверить ошибки, loading, empty states, accessibility labels и диалоги
      подтверждения — не только главный экран.
      Сделано 2026-12-13: hardcoded a11y-подписи в ADAPTERS/PUBLISH, `MODE` и заголовки
      sidebar переведены на `Strings` (EN/RU/DE). Полный smoke всех экранов не выполнялся.

### E3. AI и документация

- [x] Добавить `AiMessageLanguage.German` (`german`) и prompt-инструкцию «German»;
      Settings показывает немецкий вариант.
- [x] Проверить `AppSettings` round-trip `ai.commitMessage.language=german`.
- [x] Минимум для 1.1: английский user guide перечисляет EN/RU/DE и статус немецкого
      перевода (`website/content/docs/index.md`). README не менялся: в рабочем дереве
      посторонние правки.
- [ ] Полный немецкий README/user guide — P1, не блокирует 1.1.
- [ ] Перевод должен пройти ревью носителя/компетентного German-редактора; машинный
      черновик без ревью не считать готовым релизным переводом.
      Недоступно в этой среде: нужен носитель или компетентный редактор. До ревью немецкий
      перевод не считается финальным.
- [x] Тесты: `Language.fromCode("de-DE")`, сохранение/загрузка языка, AI language,
      сборка `GermanStrings`; ручной smoke всех основных экранов остаётся отдельно.

## 7A. Workstream F — multi-target publish (push-only)

Статус: publish, retry failed, `--force-with-lease`, частичный успех, отдельный журнал
publish run и предложение PR/MR после publish реализованы. Тесты auth failure и
sequential order добавлены. Ручная матрица на реальных аккаунтах остаётся открытой в DoD.

Это отдельный от API-адаптеров слой. Он работает для любого remote, у которого есть
Git-транспорт и credentials, и не требует токена провайдера.

- [x] `PublishSet` на репозиторий: упорядоченный список активных `PublishTarget`.
- [x] Одна кнопка **PUBLISH (N)** в commit bar/панели push: превью всех целей и точных
      команд, затем один запуск. Скрытого push нет; после первого подтверждения настройки
      можно не менять, но превью остаётся.
- [x] Каждая цель — отдельный `git push` (последовательно по умолчанию, concurrency=1).
      Не использовать несколько `pushurl` одного remote: они скрывают per-target статус.
- [x] Для каждой цели — явный refspec `src:dst`; не переиспользовать
      `pushArgs(CurrentBranch)` (он добавляет `-u`). Primary target получает `-u` отдельно.
- [x] `git push --porcelain` для машинночитаемого статуса; exit code процесса — истина.
- [x] Таймаут и отмена: не оставлять зависший push после закрытия диалога; сохранить
      результат уже завершённых целей.
- [x] Один source ref на запуск (обычно текущая ветка) + branch mapping на каждую цель.
      Push branches, а не «коммит»: UI пишет «branch main → 5 targets».
- [x] Source — локальная ветка, не detached SHA; для detached HEAD предложить создать ветку.
      Dirty worktree не блокирует publish: отправляются только закоммиченные refs, но UI
      предупреждает о незакоммиченных изменениях.
- [x] Primary target — одна выбранная цель для PR по умолчанию; остальные — зеркала/
      дополнительные. `--set-upstream` только для primary и только при явной опции
      «set upstream»; по умолчанию publish не меняет upstream. Остальные получают явный
      `src:dst` без `-u`.
- [x] `required` target: его failure делает run failed; optional — warning. Default required.
- [x] Force по умолчанию None. `--force-with-lease` — отдельный opt-in на цель; `--force`
      в multi-target не предлагать. Tags — отдельный opt-in.
- [x] Continue-on-error по умолчанию: успешные цели остаются, failed можно повторить.
      Атомарности между хостами нет; UI показывает «3 из 5», а не «всё или ничего».
- [x] Результат: матрица target/status/command(redacted)/error/duration; retry только
      failed; без rollback и без ложного undo.
- [x] Preflight: source branch существует, remote/URL валиден, нет duplicate targets;
      remote с несколькими pushurl не считать одной целью (он скрывает per-target статус);
      `ls-remote`/dry-run — только по явной кнопке.
- [x] Auth: Git credential helper/SSH agent; токен не в command line/URL. URL с credentials
      не писать в config/лог и предупредить. Ограничение «два аккаунта на одном host» явно
      показать.
- [x] Журнал: publish run с redacted командами и результатами; не обещать откат push.
      Реализовано: `PublishRunStore` в `git-chan/publish-runs.properties`, последние 20
      запусков, atomic/owner-only, redaction URL credentials, блок `PUBLISH RUNS` в диалоге.
      Это журнал фактов, не undo.
- [x] API-адаптер может после успешного push предложить создать PR/MR для своей цели,
      но не делает это автоматически и не блокирует остальные push.
      Реализовано: кнопка `create PR/MR` только после успешного primary и только при активном
      API-binding для его remote; открывает CONTRIBUTION, ничего не создаёт без подтверждения.
- [x] Тесты: 2 успеха + 1 отказ; non-fast-forward; auth failure; missing remote; branch
      mapping; upstream меняется только у primary; retry failed; нет токена в команде/логе;
      последовательный порядок по умолчанию.
      `PublishTargetsTest` 8/8: sequential order + журнал (2 успеха + 1 отказ), auth failure
      через локальный 401-сервер, non-fast-forward, missing remote, upstream только primary;
      retry/merge — `PublishPlanTest`; redaction — `PublishRunStoreTest`.

## 8. Матрица проверки

### GitHub

- [ ] Public repo, без token: metadata доступна, permissions/state `UNKNOWN`, write-кнопок нет.
- [ ] Private repo, без token: понятный запрос входа, без ложного `READ_ONLY`.
- [ ] Own repo с token: `OWN`, создание PR из текущей ветки.
- [ ] Collaborator с push: `COLLABORATOR`, создание PR без форка.
- [ ] Fork: `FORK`, origin=head, upstream/parent=base, compare/create PR.
- [ ] Read-only: `READ_ONLY`, объяснение fork, без скрытого fork/push.
- [ ] Existing PR: находится, дубликат не создаётся.
- [ ] Expired/revoked token, 403 rate limit, offline, 5xx: stale/UNKNOWN и Git работает.

### GitLab

- [ ] Public/private project без token и с token.
- [ ] Own project, group project, вложенная группа (`group/sub/repo`).
- [ ] Fork: `forked_from_project`, base/head.
- [ ] Existing MR, draft MR, создание MR, результат и URL.
- [ ] Read-only, expired token, rate limit, offline.

### Multi-target publish

- [ ] 2+ targets: успех, частичный отказ, retry failed, повторный запуск.
- [ ] Non-fast-forward на одной цели не мешает остальным (continue-on-error).
- [ ] `--force-with-lease` только у выбранной цели; `--force` недоступен.
- [ ] Branch mapping; upstream только primary.
- [ ] Push-only target без provider token; unknown/self-hosted host.
- [ ] Один host, два аккаунта: предупреждение/ограничение, без утечки токена.

### German UI

- [ ] Свежий запуск с `de-DE`: интерфейс на немецком, без английских пояснений
      (кроме намеренных Git-терминов).
- [ ] Переключение EN → DE → RU → EN без перезапуска.
- [ ] Перезапуск сохраняет DE.
- [ ] Все новые contribution/account/error строки переведены.
- [ ] Узкие панели/диалоги/тосты не обрезают критические кнопки.
- [ ] Level 1 remote manager и обычные Git-операции не регрессировали.

### Регрессия 1.0

- [ ] Level 1 Custom Git Host работает без аккаунта и сети.
- [ ] fetch/push/pull/rebase/reset/undo не меняют поведение.
- [ ] Нет сетевых запросов при обычном открытии репозитория.
- [ ] `./kotlin.bat build`, `./kotlin.bat build -m desktopApp` и целевые тесты зелёные.

## 9. Порядок работ и оценка

Оценка ориентировочная и относится к **P0**. P1 идёт за счёт резерва и не является
обязательством; без жёсткой даты.

| Этап | Ориентир |
|---|---:|
| A. Provider-фундамент: connections, активации, bindings | 12–17 ч |
| B. GitHub adapter + PR | 9–13 ч |
| C. GitLab adapter + MR | 9–13 ч |
| F. Multi-target publish (push-only) | 10–15 ч |
| D. UI, настройки, ошибки, i18n | 10–14 ч |
| E. GermanStrings + AI/DE + проверка | 8–12 ч |
| Тесты, ручная матрица, документация | 7–10 ч |
| **Итого (не обязательство)** | **65–94 ч** |

Оценка выросла на 15–21 ч против прежней: connection/activation/binding и multi-target
publish — новая функциональность, а не переименование.

Порядок:

1. A — модели connection/binding/publish target; без них снова появятся догадки о правах.
2. F — push-only multi-target на двух локальных remote: самая короткая проверка «одной
   кнопки», ещё без API и без токенов.
3. B — GitHub как первый API-адаптер и проверка модели на реальном API.
4. C — GitLab; не копировать GitHub-модель без проверки GitLab permissions/fork.
5. D — UI после стабилизации JSON/state; новый текст сразу в EN/RU/DE.
6. E — GermanStrings после фиксации новых строк, чтобы не переводить дважды.
7. Финальная матрица, README/user guide/release notes, сборка desktop-пакетов.

P1 можно делать параллельно только после зелёного P0. Если время заканчивается,
P1 переносится в 1.2, а не сокращает тесты P0.

## 10. Definition of Done для 1.1

- [ ] GitHub и GitLab P0-сценарии проходят на тестовых аккаунтах, включая public,
      private, own, collaborator и fork.
- [ ] Существующий PR/MR находится; дубликаты не создаются.
- [ ] Нет скрытого push/fork/merge; все действия подтверждаются и показывают payload.
- [ ] «Connected» и «active» различимы: подключённый аккаунт без активного binding не
      делает API-запросов и не участвует в publish.
- [ ] Push-only target работает без API-токена, в том числе для unknown/self-hosted host.
- [ ] Один publish отправляет ветку в ≥2 цели; partial success виден, failed можно
      повторить, atomicity не обещается.
- [ ] В multi-target upstream меняет только primary и только при явной опции;
      force по умолчанию None.
- [ ] Bindings не содержат секретов; provider token не попадает в Git command/URL.
- [ ] Токены не попадают в settings, URL, command log, Git journal или error toast.
- [ ] Offline/401/403/429/5xx дают понятное состояние, а не ложные права.
- [ ] Немецкий UI полный; переключение и сохранение языка работают.
- [ ] Level 1 Custom Git Host и обычные Git-операции не регрессировали.
- [ ] Тесты и desktop-сборка зелёные.
- [x] README, user guide и release notes обновлены для `v1.1.0`.
- [ ] P1 либо готов, либо явно перенесён в TODO 1.2, без незавершённых «полуфич».

## 11. Риски и решения

- **PAT scopes и private repos.** Не угадывать права по 404; показывать «нет доступа
  или репозиторий отсутствует» и давать вход/выбор аккаунта.
- **Fork/upstream неоднозначны.** Сначала API `fork`/`parent`/`source`/`forked_from_project`;
  при неоднозначности — `UNKNOWN` и ручной выбор base/head.
- **Rate limit.** Кэш и `Retry-After`; не блокировать Git и не ретраить бесконечно.
- **Токен в логах.** Централизованная redaction, тест на command/log/settings.
- **Немецкий перевод.** Большой `Strings`-интерфейс и риск обрезки; черновик README/user
  guide готов, остаются ревью носителя и smoke на узких панелях.
- **Multi-target не атомарен.** Git push — отдельная операция на каждый host; успешные
  цели не откатываются. UI обязан показывать частичный успех, а не «всё или ничего».
- **Upstream.** `--set-upstream` на каждой цели перезапишет upstream последним push;
  только primary target получает `-u`, остальные — явный `src:dst`.
- **Credentials на одном host.** Git credential helper может не различать два аккаунта;
  в 1.1 это явное ограничение с предупреждением, per-target override — позже.
- **Scope creep.** Multi-target publish — P0, но если объём не сходится, переносится
  в 1.2 целиком. Checks/reviews/OAuth/self-hosted/Gitea API не входят в P0 и не должны
  задерживать GitHub/GitLab core и немецкий UI.
- **API changes.** Модели терпимы к nullable/новым полям; фиксированная версия GitHub API
  и явные contract-тесты. Ошибки API никогда не превращаются в «read-only».

## 12. Следующий шаг

Начать с A1/A5: зафиксировать `connection`/`binding`/`publish target` и сделать
push-only multi-target на двух локальных remote (без API и токенов). Затем A2 и один
GitHub read-only сценарий (identity + repository + permissions), state matrix и только
после этого — создание PR. Немецкую локализацию начинать после того, как provider-строки
в `Strings` перестанут массово меняться.

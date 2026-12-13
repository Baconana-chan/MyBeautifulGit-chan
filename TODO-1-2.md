# TODO 1.2 — Gitea-семейство, Gogs, GitBucket, accounts/OAuth и французская локализация

Статус: **план после 1.1**. База — `v1.1.0`; версию приложения не поднимать, пока
не закрыт P0 и не обновлены release notes.

Цель 1.2 — превратить forge-слой из «GitHub + GitLab с фиксированными хостами» в
расширяемый слой с явными self-hosted инстансами, честными capability flags и
безопасной авторизацией. В релиз входят Gitea/Forgejo/Codeberg, Gogs, GitBucket,
accounts/OAuth и полная французская локализация. PAT остаётся первым классом
граждан: OAuth не должен стать обязательным путём.

Не входит в 1.2 без отдельного решения: Bitbucket/Gitee/OneDev (1.3), reviews,
комментарии, resolve conversation, update branch, auto-merge и merge из
приложения, Android, auto-update, remote SSH workspace и mini-editor. Сайтовый
cloud AI proxy идёт отдельным website-workstream (P1) и не блокирует desktop 1.2.
Это перечислено в разделе 14, чтобы не раствориться в скоупе.

## 0. Решения, которые фиксируем до кода

1. **Семейство, а не один хост.** Gitea, Forgejo и Codeberg используют общий
   `/api/v1`, но разные base URL и OAuth-приложения. Делаем один core и три
   instance-профиля, а не три копии адаптера.
2. **Self-hosted — только явно.** Пользователь вводит base URL инстанса. Никаких
   угадываний «похоже на Gitea» по hostname и никаких запросов к случайным хостам.
3. **Токен привязан к origin.** Схема, host и port фиксируются из base URL
   подключения. Редиректы не следуются, токен не уходит на другой origin.
4. **Capability flags вместо обещаний.** Если Gogs или GitBucket не умеет
   создавать PR, UI не показывает кнопку, а объясняет причину и даёт fallback
   (открыть compare URL в браузере).
5. **PAT всегда доступен.** OAuth — дополнительный способ входа. Для Gogs и
   GitBucket — только PAT/Basic, потому что OAuth у них нет.
6. **`client_secret` не попадает в desktop.** Gitea/Forgejo — public client,
   authorization code + PKCE, loopback `127.0.0.1`. Для хостов, которым нужен
   секрет, — только сайтовый брокер (P1) или PAT, но не хранение секрета в
   приложении.
7. **Французский — полный язык.** Не «перевести половину экранов»: весь
   `Strings`, AI-язык, README, guide и переключатель на сайте.
8. **Никаких скрытых действий.** OAuth, создание PR и проверка токена — только по
   явному действию пользователя; фонового polling нет.

## 1. Приоритеты и границы

### P0 — должно быть в 1.2

| # | Работа | Результат |
|---|--------|-----------|
| 1 | Provider foundation v2 | instance base URL, auth method, capability flags, миграция настроек |
| 2 | Gitea/Forgejo/Codeberg | identity, metadata, permissions, PR lookup/create/edit/status, checks summary |
| 3 | GitBucket | GitHub-совместимый `/api/v3` с флагами; без reviews/PR files |
| 4 | Gogs | PAT, identity, metadata, PR lookup через issues; create — только browser fallback |
| 5 | Accounts/OAuth (desktop) | PAT + OAuth в Gitea family, token lifecycle, re-auth/revoke; GitHub/GitLab device flow — если успеваем |
| 6 | French | `Language.FR`, полный `FrenchStrings`, AI prompt, `README.fr.md`, `/docs/fr` |
| 7 | UX/docs/release | провайдер-пикер, capability reasons, error states, документация, матрица |

### P1 — желательно, но не блокирует 1.2

- GitHub/GitLab OAuth device flow, если не вошёл в P0.
- Несколько аккаунтов на одном host и per-target credential override для git push.
- GitHub Enterprise Server и self-hosted GitLab через тот же instance-механизм.
- Read-only reviews/comments и детали checks (без posting и auto-merge).
- Сайтовый аккаунт и OAuth-брокер для хостов без desktop-safe flow. Для Gitea
  family он не нужен; Bitbucket всё равно в 1.3.
- Сайтовый cloud AI proxy, если website-workstream готов; не блокирует desktop.
- Поиск по docs, changelog и SHA256 на сайте.

### P2 / явно позже

- Bitbucket Cloud, Gitee, OneDev, Gitea-совместимые «прочие» без проверки.
- Merge, auto-merge, update branch, resolve conversation, review comments.
- Auto-update install, Android, remote SSH, mini-editor.
- Универсальный issue tracker и управление issues.

## 2. База 1.1 и что именно мешает

Сейчас в коде:

- `ForgeProvider` содержит фиксированные `hosts` и `apiBaseUrl`; `ForgeProviders.All`
  — только GitHub и GitLab.
- `ForgeConnection` хранит `providerId`, `host`, `account`, `credentialKey`, scopes и
  состояние. Base URL, способ авторизации и срок жизни токена не хранятся.
- `ForgeEndpoints` строит URL только от фиксированного HTTPS-base, разрешает
  port 443 и отклоняет всё остальное. Для Gitea на `https://git.example:3000`
  этого недостаточно.
- `ForgeApiClient` выбирает провайдера по connection, но `ForgeProviders.byHost`
  не знает self-hosted инстансы.
- `ForgeAccountStore` хранит metadata в `forge-connections.properties` со
  `SCHEMA_VERSION = 1`; активный аккаунт выбирается на провайдера, а не на
  инстанс. Для двух Gitea-инстансов этого мало.
- `ForgeContributionService` переключается по `providerId` (`github`/`gitlab`);
  каждый новый адаптер требует явной ветки.
- `Strings`/`Language` знают EN/RU/DE; `GermanStrings` — образец полного перевода.
  `website/app/pages/docs/[...slug].vue` переключает только EN/DE.

Ограничение 1.1, которое нельзя тащить в 1.2: «PR как у GitHub» и «один активный
аккаунт на все инстансы провайдера». Оба ломаются на Gitea family и GitBucket.

## 3. Workstream A — provider foundation v2

### A1. Модель инстанса и подключения

- [ ] Ввести `ForgeInstance` (или equivalent): `providerFamily`, `baseUrl`,
  `knownHost`, `apiPath`, `authMethods`, `capabilities`, `displayName`.
- [ ] Разделить `providerId` (семейство: `gitea`, `forgejo`, `gogs`, `gitbucket`)
  и конкретный инстанс. Codeberg — предустановленный Forgejo-инстанс, а не
  отдельная копия логики.
- [ ] Добавить в `ForgeConnection`:
  - `baseUrl` (нормализованный origin + path, без query/fragment/userinfo);
  - `authMethod` (`Pat`, `OAuthDevice`, `OAuthPkce`);
  - `tokenExpiresAt` и `oauthScopes` (metadata, не секреты);
  - `instanceVersion`/`capabilityOverrides` — только если probe не смог определить.
- [ ] Сохранить обратную совместимость: старые GitHub/GitLab connections без
  `baseUrl` получают канонический base из `ForgeProviders`; `host` остаётся для
  отображения и git remote, но API идёт по `baseUrl`.
- [ ] Для Gitea/Forgejo/Gogs/GitBucket разрешить self-hosted base URL с
  необязательным портом. Для GitHub/GitLab — только известные хосты, пока не
  включён P1 GHES/self-hosted GitLab.
- [ ] Нормализация: lower-case scheme/host, убрать trailing slash, запретить
  `http://`, userinfo, query, fragment, пустой host, слишком длинный URL.
  Разрешить `https://host:port`; path инстанса (reverse proxy subpath) — только
  если API реально доступен по этому path, проверить отдельно.

### A2. Endpoint resolution и защита токена

- [ ] Переписать `ForgeEndpoints.resolve` так, чтобы base URL приходил из
  connection/instance, а не только из глобального `ForgeProvider`.
- [ ] Разрешать только относительные API-пути, начинающиеся с `/`; запрещать
  `//host`, `\`, пробелы, control chars, query-инъекции и абсолютные URL.
- [ ] Сравнивать итоговый origin с закреплённым origin connection: scheme, host,
  effective port. Не разрешать переход на другой port даже в рамках того же host.
- [ ] Запретить HTTP, редиректы и автоматическое downgrade. `JdkForgeHttpClient`
  уже не следует редиректам — добавить тест, что 301/302 с `Location` на другой
  host не приводит к повторному запросу с токеном.
- [ ] Учесть self-hosted port: `https://git.example:3000/api/v1/...` должен
  работать, но только для явно настроенного connection.
- [ ] Ограничить response size, timeout и методы; ошибки 401/403/404/429/5xx
  маппить в существующие `ForgeErrorKind`, не добавляя retry с токеном.
- [ ] Проверить, что `ForgeApiClient` cache key включает connection id и полный
  URL, и что токен не попадает в `toString()`/логи.

### A3. Auth abstraction и credential store

- [ ] Ввести `ForgeAuthStrategy` с реализациями:
  - `PatAuth` — текущий путь для всех провайдеров;
  - `OAuthDeviceAuth` — GitHub/GitLab, если client ID доступен;
  - `OAuthPkceAuth` — Gitea/Forgejo/Codeberg, public client + loopback.
- [ ] Хранить в credential store не только access token, но и refresh token,
  expiry и scopes; формат — версионированный JSON в зашифрованном файле, не в
  `forge-connections.properties`.
- [ ] Добавить операции `validate`, `refresh`, `revoke`, `forget`. При 401 —
  предложить re-auth, не стирать connection молча.
- [ ] Маскировать токены в UI, ошибках, логах и crash report. Отдельный тест на
  redaction.
- [ ] При удалении connection удалять и credential record; при смене base URL
  требовать повторную проверку токена.

### A4. Миграция `forge-connections.properties`

- [ ] Поднять `SCHEMA_VERSION` до 2, читать schema 1 и мягко мигрировать.
- [ ] Новые поля: `baseUrl`, `authMethod`, `tokenExpiresAt`, `oauthScopes`,
  `instanceVersion`; активный выбор — per instance, не только per family.
- [ ] Старые записи без base URL не ломать: GitHub → `https://api.github.com`,
  GitLab → `https://gitlab.com/api/v4`, host остаётся прежним.
- [ ] Неизвестный/битый `baseUrl` не отправлять в сеть: connection остаётся
  `Configured`, UI просит исправить.
- [ ] Добавить тесты round-trip, schema 1 → 2, мусорные значения, duplicate
  connection id, лимит 64 connections.

### A5. Probe инстанса и UI

- [ ] После ввода base URL делать явный `probe`: `GET /version` или `/user`
  (только после подтверждения пользователя), определять family/версию и
  доступные возможности.
- [ ] Показывать: «Gitea 1.22 · https://git.example · PAT» и понятную ошибку,
  если это не тот инстанс.
- [ ] Не считать probe успешным по HTML-странице: ожидать JSON и известные поля.
- [ ] Для Gitea family probe не должен требовать токен, если `/version` публичный;
  для GitBucket/Gogs — учитывать различия.
- [ ] Добавить в пикер: GitHub, GitLab, Gitea, Forgejo, Codeberg, Gogs, GitBucket.
  Для self-hosted — поле base URL; для Codeberg — фиксированный URL.

### A6. Тесты A

- [ ] Unit: нормализация URL, port pinning, path traversal, redirect denial,
  unknown provider, malformed connection.
- [ ] Unit: миграция schema 1 → 2 и сохранение старых GitHub/GitLab подключений.
- [ ] Contract: probe и capability detection на фикстурах.
- [ ] Security: токен не уходит на `evil.example`, не логируется, не остаётся
  после удаления connection.

## 4. Workstream B — Gitea/Forgejo/Codeberg

### B1. Общий core

- [ ] `GiteaAdapter` поверх `/api/v1`: identity, repository metadata, permissions,
  branches, contribution state, PR lookup/create/edit/status.
- [ ] Instance-профили:
  - Gitea — self-hosted base URL;
  - Forgejo — self-hosted base URL;
  - Codeberg — `https://codeberg.org`, Forgejo-совместимый профиль.
- [ ] Не копировать GitHub JSON-модели: у Gitea свои поля (`number`, `user`,
  `base`, `head`, `mergeable`, `merged`, `state`, `html_url`). Сделать отдельные
  DTO и маппинг в общие domain-модели.
- [ ] Учесть разницу версий Gitea/Forgejo: не обещать поля, которых нет;
  неизвестные поля — `null`, а не падение.
- [ ] PR create: `POST /repos/{owner}/{repo}/pulls` с `title`, `body`, `head`,
  `base`; draft/reviewers добавлять только после проверки версии.
- [ ] PR edit: title/body; state/merge не добавлять в 1.2.
- [ ] Checks: combined commit status и список statuses; показывать summary и
  ссылки. Не выдавать это за полноценные GitHub checks/annotations.
- [ ] Reviews: в 1.2 не публиковать; максимум — read-only, если останется время
  (P1). Не показывать пустой блок «reviews» как поддержанный.

### B2. Capabilities

| Возможность | Gitea | Forgejo | Codeberg | Примечание |
|---|---|---|---|---|
| Identity | да | да | да | `/user` |
| Repo metadata | да | да | да | private — с токеном |
| Permissions | да | да | да | push/admin |
| PR lookup | да | да | да | `/pulls` |
| PR create | да | да | да | проверить версию |
| PR edit | да | да | да | title/body |
| Checks summary | да | да | да | commit statuses |
| Reviews | нет в 1.2 | нет | нет | не блокирует |
| OAuth PKCE | да | да | да | client ID на инстанс |
| PAT | да | да | да | основной fallback |

- [ ] Capability flags должны быть данными, а не `when (providerId)`: UI берёт
  список из instance/probe.
- [ ] Если PR create недоступен (старая версия, нет прав), показывать compare URL
  и причину, а не «сломанную» кнопку.

### B3. OAuth Gitea family

- [ ] Зарегистрировать OAuth-приложение на Codeberg; для self-hosted — инструкция
  администратору инстанса.
- [ ] Public client: authorization code + PKCE (`S256`), `state`, loopback
  redirect на `127.0.0.1`; никакого `client_secret` в приложении.
- [ ] Проверить, принимает ли конкретная версия Gitea/Forgejo loopback с
  произвольным портом; если нет — фиксированный callback и понятная инструкция.
- [ ] После обмена кода проверять `/user`, сохранять login, scopes, expiry;
  refresh token — в зашифрованном store.
- [ ] При отзыве/истечении токена: re-auth или PAT, без потери connection.
- [ ] Если OAuth-приложение на инстансе не настроено — PAT остаётся доступным
  без тупика.

### B4. Тесты и матрица B

- [ ] Contract-фикстуры: `/user`, repo, pulls list/get/create, commit statuses,
  ошибки 401/403/404/422.
- [ ] Docker: Gitea и Forgejo, public/private repo, fork, collaborator, read-only.
- [ ] Codeberg: public repo + свой fork; без токена — readonly.
- [ ] Self-hosted с портом (например `:3000`) и с reverse proxy на 443.
- [ ] OAuth: успех, отмена, неверный state, истёкший code, повторный callback,
  refresh, revoke.
- [ ] Проверить, что PR create не срабатывает повторно при двойном клике и что
  ошибка 422 показывается текстом провайдера.

## 5. Workstream C — Gogs

Gogs — самый ограниченный адаптер. Цель — честно поддержать чтение и навигацию,
не имитировать GitHub.

- [ ] `GogsAdapter` на `/api/v1`, авторизация только PAT (`Authorization: token`).
- [ ] Identity и repository metadata — P0.
- [ ] PR в Gogs — issues с полем `pull_request`; искать и открывать их через
  `/issues`, не через несуществующий GitHub-подобный `/pulls`.
- [ ] PR create через API — только если подтверждено на поддерживаемой версии;
  иначе `PullRequestCreate = false` и fallback: открыть compare URL в браузере.
- [ ] Checks/reviews/permissions сверх базовых — не обещать; flags false.
- [ ] OAuth — нет; UI не показывает OAuth-кнопку.
- [ ] Contract-фикстуры: issue с `pull_request`, issue без него, закрытый PR,
  fork, private repo, 401/404.
- [ ] Docker Gogs: свой репозиторий, fork, issue-PR, отсутствие прав.
- [ ] Если PR lookup не подтверждён на реальной версии — оставить только
  identity/metadata и явно указать это в docs; не выпускать «полуадаптер».

## 6. Workstream D — GitBucket

- [ ] `GitBucketAdapter` на GitHub-совместимом `/api/v3`, base URL — инстанс.
- [ ] Переиспользовать GitHub DTO/маппинг, но с отдельными capability flags:
  - нет reviews;
  - нет PR files;
  - нет части фильтров (base/head) — не отправлять неподдерживаемые query;
  - checks — нет, если API не подтверждает.
- [ ] PR lookup/create/edit — только после contract-проверки; иначе fallback.
- [ ] PAT/Basic auth; OAuth не показывать.
- [ ] Учесть, что GitBucket может отдавать HTML вместо JSON на ошибках: не
  парсить HTML как успех, показывать status + безопасное сообщение.
- [ ] Contract-фикстуры: user, repo, pulls, create, 401/403/404/422, HTML error.
- [ ] Docker GitBucket: public/private, fork, collaborator, read-only.
- [ ] В docs — отдельная таблица ограничений, чтобы не сравнивать с GitHub.

## 7. Workstream E — accounts/OAuth

### E1. Что именно входит

- [ ] Единая модель аккаунта: provider family, instance, login, auth method,
  scopes, expiry, state. Один connection = один аккаунт на одном инстансе.
- [ ] PAT для всех провайдеров; OAuth только там, где есть desktop-safe flow.
- [ ] Gitea/Forgejo/Codeberg — PKCE loopback (P0).
- [ ] GitHub/GitLab — device flow (P1; если не успеваем, PAT остаётся).
- [ ] Gogs/GitBucket — PAT/Basic, без OAuth.
- [ ] Сайтовый аккаунт и OAuth-брокер — P1, отдельный scope; не блокирует
  Gitea family. Bitbucket с `client_secret` — 1.3.

### E2. Token lifecycle

- [ ] Access token + refresh token + expiry + scopes в одном encrypted record.
- [ ] `validate` при открытии connection card; не при каждом запросе.
- [ ] Refresh за 5 минут до expiry, single-flight на connection, без гонок.
- [ ] При неудачном refresh — состояние `Expired`, кнопки «Войти снова» и
  «Заменить на PAT».
- [ ] Revoke: вызвать endpoint провайдера, если он есть; иначе удалить локально и
  показать ссылку на отзыв в инстансе.
- [ ] Никаких токенов в `forge-connections.properties`, git config, URL, логах,
  clipboard по умолчанию.

### E3. Несколько аккаунтов и инстансов

- [ ] Активный аккаунт выбирать per instance (`providerFamily + baseUrl`), а не
  per family. Старый `activeByProvider` мигрировать.
- [ ] `ForgeAccounts.resolveForHost` должен учитывать base URL/host, иначе два
  Gitea-инстанса будут делить один default.
- [ ] В UI показывать все connections семейства, сгруппированные по инстансу.
- [ ] Для git push: явно указывать, что credential helper всё ещё один на host;
  в 1.2 не обещать per-repository HTTPS credential без отдельного дизайна.
- [ ] P1: per-target credential override и warning при нескольких аккаунтах на
  одном host.

### E4. Сайтовый аккаунт / брокер (P1)

- [ ] Решить, нужен ли брокер в 1.2: для Gitea family — нет; для Bitbucket — 1.3.
- [ ] Если включаем: сайт выдаёт одноразовый код, desktop обменивает его на
  токен; `client_secret` остаётся на сайте; loopback + state + PKCE.
- [ ] Сессии сайта, вход, отзыв, удаление аккаунта — отдельные задачи и оценка.
- [ ] Не блокировать релиз 1.2, если брокер не готов: Gitea family работает через
  PKCE/PAT, GitHub/GitLab — через PAT/device flow.

### E5. Безопасность OAuth

- [ ] `state` — криптографически случайный, одноразовый, с TTL.
- [ ] PKCE `S256`; `code_verifier` не логировать.
- [ ] Callback listener — только `127.0.0.1`, один запрос, таймаут, закрытие после
  ответа; не принимать callback с другим path/state.
- [ ] Проверять `iss`/`aud`, если провайдер их отдаёт; не доверять `redirect_uri`
  из ответа.
- [ ] Не открывать браузер с токеном в URL; токен — только в POST/header.
- [ ] Тесты: подмена state, повторный code, callback на другой порт, отмена
  пользователем, таймаут, ошибка сервера.

## 8. Workstream F — французская локализация

### F1. Инфраструктура языка

- [ ] `Language.FR("fr", "FR", FrenchStrings)`; `fromCode` понимает `fr`,
  `fr-FR`, `fr-CA`, `fr-BE`, `fr-CH` и приводит к французскому.
- [ ] `ui.language=fr` в настройках, системная локаль, round-trip.
- [ ] Неизвестный код по-прежнему падает в EN; пустые строки не показываются.
- [ ] `AiMessageLanguage.French` и маппинг в prompt.
- [ ] Проверить, что все `when (language)` ветки компилятор заставляет обновить.

### F2. `FrenchStrings : Strings`

- [ ] Полный перевод всех строк интерфейса, ошибок, пустых состояний, диалогов,
  tooltips и accessibility-текстов.
- [ ] Глоссарий до перевода: branch/ветка, remote, staging, commit, push/pull,
  binding, capability, provider, instance, token, scope. Единые термины.
- [ ] Французская типографика: неразрывный пробел перед `: ; ! ?`, guillemets
  `« »`, длинные строки не ломают кнопки.
- [ ] Не переводить имена команд, флаги, имена полей API и terminal-заголовки,
  которые уже являются частью UI-контракта.
- [ ] Пройтись по самым длинным строкам и узким панелям; при необходимости
  сократить текст, а не уменьшать шрифт до нечитаемого.
- [ ] Тест: `FrenchStrings` реализует весь интерфейс (компилятор), ключевые
  строки не пустые, переключение языка не требует перезапуска.
- [ ] Ревью носителем языка — отдельный gate; без него релиз не считать
  финальным.

### F3. AI на французском

- [ ] `CommitMessageGenerator` получает язык French и просит сообщение на
  французском.
- [ ] Prompt не должен смешивать английские инструкции с французским output;
  явно указывать язык и формат.
- [ ] Тесты: French prompt, fallback при пустом ответе, сохранение conventional
  commit prefixes.
- [ ] Проверить, что AI не переводит имена файлов и не добавляет лишние
  комментарии.

### F4. Документация и сайт

- [ ] `README.fr.md` — полный перевод текущего README, ссылки на языке.
- [ ] `website/content/docs/fr.md` — полный guide; структура как EN/DE.
- [ ] `/docs/fr` prerender; `html lang="fr"`; title/description на французском.
- [ ] Переключатель docs: EN / DE / FR, а не бинарный EN↔DE. Лучше генерировать
  список из доступных переводов, чтобы 1.3 не переписывал логику.
- [ ] Ссылки между EN/DE/FR не должны вести на 404; проверить `npm run generate`.
- [ ] `README.md` и `README.de.md` получают ссылку на французскую версию.
- [ ] Не смешивать французские docs с Kotlin-кодом в одном коммите.

### F5. Проверка F

- [ ] Unit: `Language.fromCode`, настройки, `AiMessageLanguage`.
- [ ] UI: французский в главном окне, диалогах, ошибках, пустых состояниях.
- [ ] Docs: `/docs/fr`, переключатель, ссылки, sitemap/prerender.
- [ ] `git diff --check`; сборка сайта; отсутствие английских обрывков в
  французском guide (кроме команд и имён).

## 9. UX, документация и релиз

- [ ] Провайдер-пикер: семейство → инстанс → способ входа. Для Codeberg base URL
  предзаполнен; для Gitea/Forgejo/Gogs/GitBucket — поле URL.
- [ ] Connection card: login, instance, auth method, scopes, expiry, last check,
  кнопки «Проверить», «Войти снова», «Отозвать», «Удалить».
- [ ] Capability matrix в binding dialog: unsupported-строки не исчезают, а
  показывают причину и fallback. Не включать опасные возможности по умолчанию.
- [ ] Contribution dialog: для Gogs/GitBucket не показывать create, если flag
  false; для Gitea family — показывать checks summary с оговоркой.
- [ ] Ошибки: 401 → re-auth, 403 → права/scope, 404 → repo/private, 422 → текст
  провайдера, 429 → время retry, 5xx → retry позже. Без утечки тела ответа с
  токеном.
- [ ] Все новые строки сразу в EN/RU/DE/FR; не оставлять EN-only в French UI.
- [ ] Docs: provider setup, PAT scopes, OAuth app registration для self-hosted,
  ограничения Gogs/GitBucket, troubleshooting TLS/self-signed.
- [ ] Release notes 1.2: что поддерживается, что ограничено, что отложено.
- [ ] `README.md` и `TODO.md` — ссылка на этот файл.

## 10. Тесты и приёмка

### 10.1 Автоматические

- [ ] Unit: instance URL, endpoint pinning, redirect denial, schema migration,
  auth strategy, token redaction, capability gating.
- [ ] Contract: Gitea/Forgejo/Gogs/GitBucket fixtures; list/create/edit PR,
  checks, private repo, 401/403/404/422/429, HTML error.
- [ ] OAuth: state/PKCE, callback, timeout, refresh, revoke, cancel.
- [ ] French: language resolution, strings completeness, AI prompt.
- [ ] Регрессия 1.1: GitHub/GitLab adapters, bindings, publish, German docs.

### 10.2 Ручная матрица

| Сценарий | GitHub | GitLab | Gitea | Forgejo | Codeberg | Gogs | GitBucket |
|---|---|---|---|---|---|---|---|
| PAT, свой repo | 1.1 | 1.1 | P0 | P0 | P0 | P0 | P0 |
| OAuth/PKCE | P1 | P1 | P0 | P0 | P0 | — | — |
| Private repo | 1.1 | 1.1 | P0 | P0 | P0 | P0 | P0 |
| Fork → upstream PR | 1.1 | 1.1 | P0 | P0 | P0 | fallback | P0/fallback |
| Collaborator | 1.1 | 1.1 | P0 | P0 | P0 | P0 | P0 |
| Read-only | 1.1 | 1.1 | P0 | P0 | P0 | P0 | P0 |
| Checks | 1.1 | 1.1 | summary | summary | summary | — | — |
| Self-hosted URL | — | P1 | P0 | P0 | fixed | P0 | P0 |
| Port != 443 | — | P1 | P0 | P0 | — | P0 | P0 |
| Token revoke | 1.1 | 1.1 | P0 | P0 | P0 | P0 | P0 |
| French UI | P0 | P0 | P0 | P0 | P0 | P0 | P0 |

- [ ] Прогнать на реальном Codeberg и локальных Docker-инстансах; без токенов
  отметить как непроверенное, не писать «работает».
- [ ] Отдельно проверить self-hosted с самоподписанным сертификатом: либо
  понятная ошибка, либо явный opt-in, но не молчаливое отключение TLS.
- [ ] Проверить смену remote URL и переключение binding между инстансами.

## 11. Definition of Done

- [ ] Gitea/Forgejo/Codeberg: PAT и OAuth (где настроено), private repo, fork,
  collaborator, read-only, PR lookup/create/edit, checks summary.
- [ ] Gogs: PAT, identity/metadata, issue-PR lookup; create/checks/reviews честно
  помечены как неподдерживаемые, есть browser fallback.
- [ ] GitBucket: PAT/Basic, self-hosted base URL, PR lookup/create/edit в пределах
  подтверждённого API; reviews/PR files/checks не обещаны.
- [ ] Self-hosted URL с портом работает; токен не уходит на другой origin;
  редиректы запрещены.
- [ ] OAuth: state/PKCE, loopback, refresh, revoke, re-auth; `client_secret` нет в
  приложении; PAT остаётся доступным.
- [ ] Несколько инстансов одного семейства не смешивают активный аккаунт.
- [ ] Французский: полный UI, AI, `README.fr.md`, `/docs/fr`, переключатель
  EN/DE/FR; ревью носителем.
- [ ] Все новые строки есть во всех четырёх языках; нет английских обрывков.
- [ ] 1.1 GitHub/GitLab, publish, bindings и немецкая локализация не сломаны.
- [ ] Документация и release notes описывают ограничения, а не только успехи.
- [ ] `kotlin.bat build -m desktopApp`, профильные тесты, `npm run generate`,
  `git diff --check` — зелёные.

## 12. Риски и меры

| Риск | Мера |
|---|---|
| Token leak на self-hosted/redirect | origin pinning, no redirects, тесты, redaction |
| OAuth-приложение на каждом инстансе | PAT fallback, инструкция, Codeberg client ID |
| Gitea/Forgejo версии расходятся | probe + capability flags, не обещать поля |
| Gogs API не умеет PR | read-only, browser fallback, честные flags |
| GitBucket частично GitHub | отдельные flags, contract-тесты, без reviews/files |
| Французский текст длиннее | проверить узкие панели, сокращать текст |
| Сайтовый брокер раздувает 1.2 | P1, не блокирует Gitea family |
| Несколько аккаунтов на host | P1, явное ограничение в docs |
| Скоуп 1.2 расползается | P0-таблица, раздел 14, отдельные релизы |

## 13. Порядок и оценка

Оценка — ориентир, не обещание. Часы включают код, тесты и docs, но не ревью
носителем языка.

| Этап | Часы |
|---|---:|
| A. Provider foundation v2 | 14–20 |
| B. Gitea/Forgejo/Codeberg | 16–24 |
| C. Gogs | 6–10 |
| D. GitBucket | 8–12 |
| E. Accounts/OAuth desktop | 14–20 |
| F. French | 12–18 |
| UX, docs, matrix, release | 10–14 |
| **Итого** | **80–118** |

Порядок:

1. A — без него остальные адаптеры будут копировать фиксированные хосты.
2. B — Gitea family и Codeberg; сразу проверить self-hosted port и OAuth.
3. D — GitBucket на GitHub-core, чтобы проверить capability flags.
4. C — Gogs read-only; если API не подтверждается, сократить до metadata.
5. E — PAT lifecycle, затем OAuth; GitHub/GitLab device flow — P1.
6. F — после заморозки строк, иначе перевод придётся переделывать.
7. Матрица, docs, release notes; только после этого поднимать версию.

## 14. Явно отложено

- **1.3:** Bitbucket Cloud, Gitee, OneDev; сайтовый OAuth-брокер, если не успели;
  GitHub Enterprise/self-hosted GitLab, если не успели в P1.
- **После 1.2:** reviews, комментарии, resolve conversation, update branch,
  auto-merge, merge из приложения.
- **Отдельные продуктовые направления:** auto-update install, Android, remote SSH
  workspace, mini-editor, универсальный issue tracker.
- **Сайтовый cloud AI proxy:** P1 website-workstream, не блокирует desktop 1.2.
- **Не обещать:** «любой Gitea-совместимый хостинг без проверки», «GitBucket как
  GitHub», «Gogs создаёт PR через API», если это не подтверждено тестами.

## 15. Ссылки

- [TODO-1-1.md](./TODO-1-1.md) — завершённый план 1.1 и известные ограничения.
- [TODO.md](./TODO.md) — общий манифест, архитектура и Milestone 11.
- [website/TODO.md](./website/TODO.md) — план сайта, docs и accounts/OAuth.
- [README.md](./README.md) — пользовательская документация и языки.

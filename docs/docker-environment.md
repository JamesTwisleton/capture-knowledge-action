# The local environment

[← Back to the README](../README.md)

Three containers on one network: a Spring Boot **backend**, a Next.js **frontend**, and RabbitMQ
as the **event bus**. Everything runnable lives in `app/`, so that is where you work from.

Once, make the settings file and choose a password for CKA. Type it at the second command and press Enter:

```bash
cd app && cp .env.example .env
(umask 077; f=data/secrets/cka.access.local-password; read -rs v && rm -f $f && printf %s "$v" > $f)
```

Then, every time:

```bash
docker compose up -d
```

Then <http://localhost:3000>. It should say the backend is connected and offer **Sign in**: the user
name is `local`. If **Sign in** opens a blank page, there is no password yet. If the page says
unreachable, the backend is still booting — Maven resolves dependencies on first run.

| | Host port | Set by | What |
|---|---|---|---|
| backend | 8080 | `BACKEND_PORT` | REST API and `/actuator/health` |
| backend | 5005 | `JVM_DEBUG_PORT` | JVM debugger (JDWP) |
| frontend | 3000 | `FRONTEND_PORT` | Next.js dev server |
| frontend | 9229 | `NODE_DEBUG_PORT` | Node inspector |
| event bus | 5672 | `EVENT_BUS_PORT` | AMQP |

**Every port is reachable from this computer only.** Compose publishes them on `127.0.0.1`, because
a debugger lets whoever attaches run code, and asks for no password. Give any port you add the same
`127.0.0.1:` prefix; the acceptance suite fails without it. On Linux, use Docker 28 or later: with
[older releases](https://docs.docker.com/engine/network/port-publishing/), another machine on the
same network segment can reach ports published this way.

**The back end answers only to its own names:** `localhost`, `127.0.0.1`, `[::1]` and any listed in
`CKA_ALLOWED_HOSTS`. Any other gets an empty 404. Without this, a hostile website could point its own
name at `127.0.0.1` and use CKA through your browser (DNS rebinding). The front end's development
server has no such check, and holds no secrets.

## Signing in

Every request is refused unless its endpoint is listed for the caller's role. A stranger can reach
`/actuator/health`, which says only up or down, and Spring's sign-in and sign-out pages.

| | Laptop trial | Organisation |
|---|---|---|
| Accounts | One, `local`, an administrator | Your identity provider's (OpenID Connect) |
| Set | The secret `cka.access.local-password`, at most 72 letters and digits | The commented block in `.env.example` |
| Who may do what | `local` may do everything | `CKA_VIEWERS`, `CKA_APPROVERS`, `CKA_ADMINISTRATORS` |

`SPRING_PROFILES_ACTIVE=production` refuses to start with the local account or without an identity
provider, and sends its cookie over HTTPS only. This Compose file fixes both addresses to
`localhost`, so the organisation column works only from this machine until T27 adds a deployment.
Changing any of these needs a restart, which signs everyone out: `docker compose up -d` for `.env`, or
`docker compose restart backend` for a secret.

If a provider sign-in fails with "Invalid credentials", the backend's log gives the reason. The common one is
a provider that does not say the address is verified, as Microsoft Entra ID does not.

## Changing code

**Backend:** `./refresh-backend.sh` from `app/`. It compiles inside the container; DevTools
notices the new classes and restarts the app in a second or two. No image rebuild, and **no Java
or Maven on your machine** — the container has both, which is rather the point. The script wraps
one line:

```bash
docker compose exec backend mvn -o compile
```

**Frontend:** just save. The dev server watches the mounted source, polling rather than waiting
for filesystem events, because those don't cross a bind mount reliably — hence
`WATCHPACK_POLLING=true` in the compose file.

**Changing `pom.xml` is different: restart the container.**

```bash
docker compose restart backend
```

Hot reload cannot pick up a dependency change, for two separate reasons. `refresh-backend.sh`
compiles offline, so a dependency that isn't in the local repository yet fails to resolve at all.
And even compiling online doesn't help: the JVM's classpath is fixed when it launches, and
DevTools restarts the *application context*, not the JVM — so the new jar is downloaded, the code
compiles, and the app then dies with `NoClassDefFoundError`. Restarting the container re-runs
`spring-boot:run`, which recomputes the classpath.

One consequence worth knowing: the dependency cache is baked into the image, not a volume, so a
jar fetched at runtime is lost when the container is recreated and will be downloaded again.
Rebuild the image to bake it in properly.

## Attaching a debugger

**Backend** — the JVM listens on 5005 from startup, so attach whenever. IntelliJ: *Run → Edit
Configurations → + → Remote JVM Debug*, host `localhost`, port `5005`. VS Code:
`{"type": "java", "request": "attach", "hostName": "localhost", "port": 5005}`.

**Frontend** — the Node inspector is always listening on 9229, same as the backend's. Attach to
`localhost:9229`, or open `chrome://inspect`. Next forks workers and gives each its own inspector
on the next port up, so you may see a second one announced on 9230; 9229 is the main process and
the one you want.

## Configuration

`app/.env` holds the ports and settings. Compose reads it twice: to substitute `${...}` in
`docker-compose.yml`, and again via `env_file:` so the same values reach the backend. It is
**gitignored**; `.env.example` is the committed template. The front end gets only the variables
listed under its `environment:`, so no credential reaches it.

### Secrets

Each secret is a file in `app/data/secrets/`, named after the setting it holds. Git ignores the folder,
and only the backend's container can see it. To add or replace one, run this from `app/` with that
setting's name after `data/secrets/`, paste the value and press Enter. Nothing appears as you paste.

```bash
(umask 077; f=data/secrets/cka.llm.api-key; read -rs v && rm -f $f && printf %s "$v" > $f)
```

Then `docker compose restart backend`. Summarising also needs `CKA_PROVIDER_LLM=langchain4j` in `.env`;
after a change there, run `docker compose up -d` instead.

A key already in `.env`, such as `LLM_API_KEY`, still works, but `docker inspect` shows it. The file wins
over that line, so once it is in place, delete the line. The file does **not** win over a variable
spelled like the setting itself, such as `CKA_LLM_API_KEY` or
`SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_COMPANY_CLIENT_SECRET`: Spring prefers those, even blank, so never
use them. On Linux, if your account's UID is not 1000, run
`sudo chown 1000 data/secrets/*`, or the backend cannot read the files.

### RabbitMQ's password

There is nothing to set. The broker makes a password at its first start and keeps it in a Docker
volume that only it and the backend mount. It applies the password at every start, so an older
installation moves to it too. The default account, `guest`, is refused. `RABBITMQ_USER`,
`RABBITMQ_PASS` and `EVENT_BUS_MGMT_PORT` in an older `.env` do nothing now. This prints the password:

```bash
docker compose exec event-bus cat /run/broker/spring.rabbitmq.password
```

You need it only to open RabbitMQ's management page or to run the backend outside Docker. There, the
backend does not see these files: give it `RABBITMQ_PASS`, `CKA_LOCAL_PASSWORD` to sign in, and `LLM_API_KEY` if it is to summarise.

That page is not published, because CKA does not need it. To publish it for yourself, create
`app/docker-compose.override.yml`, which Compose picks up and Git ignores, and run
`docker compose up -d`:

```yaml
services:
  event-bus:
    ports: ["127.0.0.1:15672:15672"]
```

Then open <http://localhost:15672> and sign in as `cka`.

## Why it is built this way

**Containers run as a non-root user with UID 1000.** Bind mounts pass UIDs through untranslated,
so a container writing as root leaves root-owned files on your host. Matching the usual first-user
UID keeps the knowledge vault (T06) and SQLite database (T10) yours to open and delete. The
backend image needs a small dance for this — Ubuntu 24.04 ships a `ubuntu` user already squatting
on UID 1000 — while the frontend simply reuses the `node` user that is already there.

**Startup is sequenced on health, not hope.** `depends_on` alone waits for a container to start,
which is not the same as a broker accepting connections. Every service has a healthcheck and the
backend waits for the event bus to pass its own, so T07 doesn't spend its first afternoon
debugging a race.

**The browser calls the backend directly, across origins, so the backend needs CORS.** Port 3000
and port 8080 are different origins as far as the browser is concerned; curl doesn't enforce
that, so this only shows up as `fetch()` failing in a real tab. `SecurityConfiguration` allows the
front end's origin, and only that one, for every endpoint.

**Data lives on the host** under `app/data`, so the vault and database survive
`docker compose down` and open with ordinary tools. `node_modules` and `.next` get named volumes
instead: disposable, and keeping them out of the bind mount stops host copies shadowing the
container's.

**Versions are pinned and scanned, not assumed.** `maven:3.9.16-eclipse-temurin-25-noble` gives
Java 25 — the current LTS as of 2026-09-25, check before assuming it still is — and scans at
zero critical and zero high, where the Alpine variant carried 5 and 59. Spring Boot is on its
latest release with Tomcat pinned ahead of it: Boot 4.1.1 manages Tomcat 11.0.24, which still
carries CVEs fixed in 11.0.25, so `tomcat.version` is overridden to 11.0.26. Delete that override
once Boot catches up — tracked in [#26](https://github.com/JamesTwisleton/capture-knowledge-action/issues/26).
Lombok gets the same treatment: Boot 4.1.1 manages 1.18.46, whose annotation processor silently
does nothing under Java 25 (no error — generated members just don't appear), so `lombok.version`
is overridden to 1.18.48. Delete that override once Boot catches up too — tracked in
[#27](https://github.com/JamesTwisleton/capture-knowledge-action/issues/27).

**Lombok needs an explicit processor path.** Separately from the version above: `javac` 25 dropped
its fallback that discovered annotation processors from `-classpath` alone, so `pom.xml` configures
`maven-compiler-plugin`'s `annotationProcessorPaths` explicitly rather than relying on Lombok being
merely present as a dependency. Skip this and the symptom is identical to the version issue above —
silent, error-free non-generation — which is exactly why both are called out here.

## Checking it still works

```bash
./app/scripts/verify-acceptance.sh
```

Brings the stack up, runs every check under `scripts/tests/`, tears it down, and fails loudly if
anything regressed. CI runs the same script on every push.

The checks run in phases, because they are not all equally safe to run together: the read-only ones
in parallel, then the two that force a real recompile (Maven, Turbopack) in parallel, then
`t20_google_consent`, which compiles too, `t26_sign_in`, `t04_connectivity` and `t26_broker_password`, one
at a time. The last two are destructive: one stops the backend container to prove the page really does turn
red, the other restarts the broker. `t26_sign_in` and `t04_connectivity` need a real browser: what they check
happens in client-side JavaScript, which curl never runs.

## Everyday commands

From `app/`:

```bash
docker compose logs -f backend   # follow one service
docker compose ps                # what's up, and is it healthy
docker compose down              # stop
docker compose down -v           # stop and discard volumes
```

---

Related: [Architecture](prd/08-architecture.md) · [Deployment and portability](prd/11-deployment-and-portability.md)

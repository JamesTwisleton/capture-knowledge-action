# Running CKA for an organisation

[← Back to the README](../README.md)

One machine, four containers. [`docker-environment.md`](docker-environment.md) is the development
version: do not put that one on a network, because its debuggers are open.

```
browser ── HTTPS ──> caddy ──> backend ──> event-bus
                       └─────> frontend
```

Only Caddy publishes ports. It serves both ends from one address, so the browser never makes a
cross-origin request.

> **Do not run this on a network until sign-in ([PR 46](https://github.com/JamesTwisleton/capture-knowledge-action/pull/46))
> is merged.** Without it, anyone who can open the address can use CKA.

## Starting it

You need Docker with Compose, a DNS name pointing at the machine, and ports 80 and 443 reachable from
the internet, which is how Let's Encrypt checks the name.

1. From `app/`, copy `.env.example` to `.env`, unless you have one, and make it private
   with `chmod 600 .env`. Set `CKA_HOSTNAME`, a `RABBITMQ_PASS` of your own, the
   providers and, for sign-in, the identity provider. Register
   `https://<CKA_HOSTNAME>/login/oauth2/code/company` with that provider. Leave `CKA_LOCAL_PASSWORD`
   blank: with PR 46, production refuses to start with it.
2. Create the data folders, here or wherever `CKA_DATA_FOLDER` says. Account 1000 is the one the containers run as:

   ```bash
   mkdir -p data/production/{db,vault,caddy} && sudo chown -R 1000:1000 data/production
   ```

3. Start it. The same command applies an update or a changed setting, with a short outage:

   ```bash
   docker compose -f docker-compose.production.yml up -d --build --force-recreate --wait
   ```

   `--force-recreate` because Compose does not notice a changed `Caddyfile`. `--wait` fails if a
   container is not healthy; `docker compose -f docker-compose.production.yml logs` says why.

4. Open `https://<CKA_HOSTNAME>`. The certificate can take a minute. If the browser still refuses it,
   `docker compose -f docker-compose.production.yml logs caddy` says what Let's Encrypt objected to.

**No public name?** Let's Encrypt cannot reach a private network. Add `tls internal` inside the braces
in `app/Caddyfile` to use Caddy's own authority, whose certificate each browser must be told to trust,
or `tls /data/<certificate> /data/<key>` to use yours, with both files in `data/production/caddy` and
owned by account 1000.

## Where things are kept

| | On the machine | Lost if |
|---|---|---|
| Notes, plain Markdown any account can read | `data/production/vault` | the folder is deleted |
| Database | `data/production/db` | the folder is deleted |
| Certificates and their keys | `data/production/caddy` | the folder is deleted; Caddy asks for new ones |
| Events not yet processed | a Docker volume | that volume is deleted, and for now on every restart or update |

Replacing or removing the containers keeps the folders. Until
[PR 52](https://github.com/JamesTwisleton/capture-knowledge-action/pull/52) and the one after it merge, a
meeting being processed during a restart is lost, so update when nothing is waiting. Set `CKA_DATA_FOLDER` to keep the folders
elsewhere, but not on a development stack's folders. CKA encrypts nothing itself, so use an
encrypted disk, for Docker's own folder too: a waiting event can hold a whole transcript.

**If it says a bind source path does not exist,** step 2 was missed. It refuses because Docker would
create the folder as root and CKA could not write to it.

## Checking it still works

```bash
./app/scripts/verify-production.sh
```

From the repository root, on a laptop rather than the server: it needs Chrome and Python. It builds the images and runs them as a separate project with its own folder and ports, so it can run
beside a development stack. It takes about two minutes, and CI runs it on every
push.

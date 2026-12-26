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

Nobody can use it without signing in through your identity provider. It refuses to start without one, and
with either of a laptop's shortcuts: the `local` account or an assistant's shared key. So **your own
assistant cannot connect to it yet**: `/mcp` refuses everybody until people's assistants can sign in as them.

## Starting it

You need Docker with Compose, a DNS name pointing at the machine, and ports 80 and 443 reachable from
the internet, which is how Let's Encrypt checks the name.

1. From `app/`, copy `.env.example` to `.env`, unless you have one, and make it private
   with `chmod 600 .env`. Set `CKA_HOSTNAME`, who may use CKA (`CKA_ADMINISTRATORS`, `CKA_APPROVERS` and `CKA_VIEWERS`), the
   providers and the identity provider. Register
   `https://<CKA_HOSTNAME>/login/oauth2/code/company` with that provider.
2. Put each key in [a file of its own](docker-environment.md#secrets) in `data/secrets`, including the identity
   provider's client secret. `./setup.sh` asks for the rest, if `.env` already has the line
   `SPRING_PROFILES_ACTIVE=production`; without it, it also makes the two that production refuses.
   RabbitMQ makes its own password. **Connect Google Drive on a computer with a browser,** because Google sends its
   answer to a program there: run `./setup.sh` in a copy of CKA on it, and copy the file
   `cka.capture.google-drive.refresh-token` to the server.
3. Create the data folders, here or wherever `CKA_DATA_FOLDER` says. Account 1000 is the one the containers run as:

   ```bash
   mkdir -p data/production/{db,vault,caddy} && sudo chown -R 1000:1000 data/production data/secrets &&
     sudo chmod 700 data/production/db
   ```

4. Start it. The same command applies an update or a changed setting, with a short outage:

   ```bash
   docker compose -f docker-compose.production.yml up -d --build --force-recreate --wait
   ```

   `--force-recreate` because Compose does not notice a changed `Caddyfile`. `--wait` fails if a
   container is not healthy; `docker compose -f docker-compose.production.yml logs` says why.

   To change a key, first take the folder back with `sudo chown -R "$(id -u)" data/secrets`. Then do steps 2 to 4 again.

5. Open `https://<CKA_HOSTNAME>`. The certificate can take a minute. If the browser still refuses it,
   `docker compose -f docker-compose.production.yml logs caddy` says what Let's Encrypt objected to.

**No public name?** Let's Encrypt cannot reach a private network. Add `tls internal` inside the braces
in `app/Caddyfile` to use Caddy's own authority, whose certificate each browser must be told to trust,
or `tls /data/<certificate> /data/<key>` to use yours, with both files in `data/production/caddy` and
owned by account 1000.

## Where things are kept

| | On the machine | Lost if |
|---|---|---|
| Notes, plain Markdown any account that can open the folder can read | `data/production/vault` | the folder is deleted |
| Database, with the whole transcript of any meeting that failed | `data/production/db` | the folder is deleted |
| Certificates and their keys | `data/production/caddy` | the folder is deleted; Caddy asks for new ones |
| Events not yet processed | a Docker volume | that volume is deleted |
| Keys | `data/secrets` | the folder is deleted; each has to be made again |

Replacing or removing the containers keeps all of it. Set `CKA_DATA_FOLDER` to keep the folders
elsewhere, but not on a development stack's folders. CKA encrypts nothing itself, so use an
encrypted disk, for Docker's own folder too: a waiting event can hold a whole transcript.

**If it says a bind source path does not exist,** step 2 or 3 was missed. It refuses because Docker would
create the folder as root and CKA could not write to it.

## Checking it still works

```bash
./app/scripts/verify-production.sh
```

From the repository root, on a laptop rather than the server: it needs Chrome and Python. It builds the images and runs them as a separate project with its own folder and ports, so it can run
beside a development stack. It takes about two minutes, and CI runs it on every
push.

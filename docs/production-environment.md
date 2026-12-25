# Running CKA for an organisation

[← Back to the README](../README.md)

One machine, four containers. For one that Google runs, follow [Google Cloud](google-cloud.md) instead. [`docker-environment.md`](docker-environment.md) is the development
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

## Backups

```bash
./app/scripts/backup.sh /mnt/backups/cka
```

This copies the notes and the database into one file, `cka-<date and time in UTC>.tar.gz`, and deletes files
14 days old. It pauses the back end while it copies, usually for a few seconds and longer if the folder is
slow, and carries on where it was. Only a pause of minutes can lose something: a summary whose model call
times out meanwhile is paid for and has to be retried. The folder must exist. Name one
inside the backup disk, not the mount point itself: then a disk that is not mounted is an error, and not a
backup on the wrong disk.

For every night, add a line like this to the `crontab -e` of the account that owns `.env`. It must be able to
use Docker and to write to the backup folder, so run the command once by hand first:

```
0 2 * * * /opt/cka/app/scripts/backup.sh /mnt/backups/cka >/dev/null
```

- **Where it lives.** In the folder you name, or `app/data/backups`. Use another disk or machine: a copy
  beside the original is lost with it.
- **Who can read it.** The account that made it, and root. **It holds every transcript and is not encrypted**,
  so keep it on an encrypted disk, and give any place you copy it to the same protection.
- **What is in it.** Both folders, whole: notes, decisions, prompts, thresholds, and meetings that failed and
  can still be retried.
- **What is not in it.** Keys, `.env`, certificates, events still waiting, and a demo's data. Keep the keys and
  `.env` somewhere safe yourself, for example in a password manager: CKA cannot start without them.
- **Deleting a meeting.** It is gone from the backups 14 days later. That is true only here: copies made
  elsewhere need the same limit. Old backups are deleted only after a new one succeeds.
- **When it fails** it exits with an error and nothing else tells you, so make sure somebody reads cron's
  mail. A note edited during the copy is one cause: run it again. If the machine kills it part-way, the back
  end can stay paused; the next run says how to continue it.

## Restoring

From the repository root:

1. Have the code of the same version as the backup, or a later one, its `.env` and its keys. Remove the nightly backup
   from `crontab` until you are done.
2. If the old stack is still there, remove its containers and its queue, and move its `db` and `vault` folders
   aside. Leave `caddy`, which holds the certificates and is in no backup. Delete the other two once you are
   happy: they hold transcripts too.

   ```bash
   docker compose -f app/docker-compose.production.yml down --volumes
   ```

3. Make new, empty folders, with step 3 of [starting it](#starting-it), from `app/`. It leaves an existing
   `caddy` as it is. On a new machine, put your own certificate, if you use one, in `caddy` first.
4. Restore. It refuses a damaged file, a folder that holds anything and a stack that still exists, and changes
   nothing when it refuses. If the folders end up with the wrong owner, it names them and stops.
   If it is interrupted, empty `db` and `vault` before starting anything: CKA would run on half the notes.

   ```bash
   ./app/scripts/restore.sh /mnt/backups/cka/cka-20270101T020000Z.tar.gz
   ```

5. CKA is now running **with capture off**. Look at the notes. Then start it as in [starting
   it](#starting-it), which turns capture on again.

**Before turning capture on:** CKA has forgotten everything since the backup.

- It will capture meetings from since then again, and pay for their summaries again. To avoid that, move their files
  out of the watched folder first. It does not comment on a ticket twice for the same meeting.
- Suggestions decided since then wait for an answer again, and failed meetings that were dealt with show as failed again.
- Prompts and thresholds changed since then are as they were.

## Going back to an older version

Run `backup.sh` before every update. An update can change the database in a way the older version cannot use, and it may start
all the same and capture nothing. The only way back is to check out the older version and [restore](#restoring) the backup
made before the update. Notes and decisions made since are lost from CKA, so go back soon or not at all. That
backup, too, is deleted after 14 days.

## Checking it still works

```bash
./app/scripts/verify-production.sh
```

```bash
./app/scripts/verify-backup.sh
```

From the repository root, on a laptop rather than the server: the first needs Chrome, both need Python. They
build the images and run them as separate projects with their own data and ports, so they can run beside a
development stack. Each takes about two minutes, and CI runs both on every push.

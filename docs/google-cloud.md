# Running CKA on Google Cloud

[← Back to the README](../README.md)

One machine in Google's London data centre, running [the production stack](production-environment.md). A backup
goes to a separate store every night, and you get an email if one is missing or CKA stops answering. You can
then open CKA on any phone, tablet or computer.

> **Nobody has done this for real yet.** The files are checked in CI against a stand-in for Google. The first
> person to follow this page is its first real test.

## What it costs

About **$40 a month plus VAT**, before what Anthropic charges for summaries. Google's list prices for London, read on
24 December 2026, for 730 hours:

| | Price | A month |
|---|---|---|
| [Machine](https://cloud.google.com/products/compute/pricing/general-purpose), `e2-medium`, 4 GB | $0.04317 an hour | $31.51 |
| [Disks](https://cloud.google.com/compute/disks-image-pricing), balanced, 40 GB | $0.000164 per GB an hour | $4.80 |
| [Public address](https://cloud.google.com/vpc/network-pricing) | $0.005 an hour | $3.65 |
| [Keys](https://cloud.google.com/secret-manager/pricing), 8, of which 6 are free | $0.06 each | $0.12 |
| Backups, email alerts and web traffic | Cents at this size | under $1 |

- It costs the same whether or not anybody uses it. With the machine stopped you still pay for the disks and
  the address, about $12, as an unused address costs double.
- Not included: a domain name, which you need, and is typically billed yearly by whoever sells it to you.
- Google has said it will [charge for alerts](https://cloud.google.com/stackdriver/pricing) from September 2027 at the
  earliest: about $1 a month for these.
- **Set a budget first:** Billing → Budgets & alerts. It emails you; it does not stop the spending.

## What you can do from an iPad or iPhone

| | Where |
|---|---|
| Set it up, change a setting or key, update CKA, restart it, see why it did not start | Any browser: only forms and buttons |
| Restore a backup, go back a version, read the full logs | Cloud Shell, a terminal in the browser. Google supports it in Safari and says nothing about iPads, so try it before you need it |
| Let CKA read Google Drive, once | Cloud Shell too, with [a detour](#letting-cka-read-google-drive), because Google expects a program on the device you approve it on. **If the detour fails, you need a computer with Docker** |

On a small screen, ask the browser for the desktop site. Nobody has tried these pages on an iPad for CKA.

## Setting it up

You need a Google account with billing, and a domain name whose DNS you can change.

1. **Project.** In [the console](https://console.cloud.google.com), make a project for CKA alone, and link
   billing to it. Note its ID.

2. **An account that may build it.** IAM & Admin → Service accounts → Create. Call it `builder` and give it the
   roles **Owner** and **Cloud Infrastructure Manager Agent**. Owner because it has to give the machine its own,
   much smaller, rights. You can take the role away afterwards, until the next time.

3. **Build it.** Infra Manager → Create a deployment, called `cka`. Enable the API if it asks. This starts the monthly cost.

   | Field | Value |
   |---|---|
   | Region | `europe-west2` |
   | Terraform version | `1.5.7` |
   | Service account | `builder` |
   | Source | Git, `https://github.com/JamesTwisleton/capture-knowledge-action.git`, directory `app/deploy/gcp`, reference `main` |
   | Inputs, on the next page | `project_id`, `hostname` such as `cka.example.com`, and `alert_email` |

   If it fails because an API was only just switched on, or a metric cannot be found, wait five minutes and deploy again.
   Its outputs hold an `address`.

4. **Name.** Where your domain's DNS is managed, add an `A` record from the hostname to that `address`.

5. **Sign-in.** Google Auth Platform → Branding, with only a name and email, then Audience: **Internal** if
   offered, otherwise External. With External, somebody who has left can still get in with a personal Google account
   made with their work address, so take them off CKA's lists too. Then Clients → Create → **Web application**, with the redirect address
   `https://<hostname>/login/oauth2/code/company`. Copy its ID and secret.

6. **Keys.** Secret Manager lists eight empty secrets. For each you want: open it → New version → paste → Add.

   | Secret | What |
   |---|---|
   | `spring-security-oauth2-client-registration-company-client-secret` | The secret from step 5 |
   | `cka-llm-api-key` | From [Anthropic](https://platform.claude.com/settings/keys) |
   | `cka-workitem-github-token` | [Limited to one repository](https://github.com/settings/personal-access-tokens/new), with Issues: Read and write |
   | `cka-jev-api-key` | Only if you use Jev |
   | `cka-capture-google-drive-…`, three | [Below](#letting-cka-read-google-drive). Leave them empty until CKA runs |

7. **Settings.** The eighth, `cka-settings`, takes lines like these. Any other from
   [`.env.example`](../app/.env.example) can be added; leave out paths, ports and keys.

   ```
   CKA_VERSION=<a commit from GitHub, such as 6fe867a1…>
   CKA_ADMINISTRATORS=you@example.com
   SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_COMPANY_ISSUER_URI=https://accounts.google.com
   SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_COMPANY_CLIENT_ID=<the ID from step 5>
   SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_COMPANY_SCOPE=openid,email
   CKA_PROVIDER_LLM=langchain4j
   CKA_PROVIDER_DECISION=langchain4j
   CKA_PROVIDER_WORKITEM=github
   GITHUB_ISSUES_REPOSITORY=owner/name
   CKA_PROVIDER_CAPTURE=google-drive
   GOOGLE_DRIVE_FOLDER_ID=<the last part of the folder's address>
   ```

   **Read this first.** With these on, CKA sends what is said in your meetings to Anthropic and comments on tickets by
   itself. Leave out the last six lines to look around first, and the last two until CKA may read Google Drive. A provider that is on without its key stops CKA starting.

8. **Restart:** Compute Engine → `cka` → Stop, then Start. The first start takes about ten minutes. Then open
   `https://<hostname>` and sign in.

9. **Check the alerts.** Between steps 3 and 8 you should have had an email that CKA does not answer. If not, look
   in spam, and at Monitoring → Alerting. Then look in Cloud Storage → `<project>-cka-backups`: there should be one file.

## Letting CKA read Google Drive

Do this once CKA runs. First make a folder and a client as in [the setup guide's Google part](setup.md#google).

1. Open Cloud Shell (the `>_` button at the top of the console) and run these. Press Enter at each question except
   Google's client ID, client secret and folder.

   ```bash
   git clone https://github.com/JamesTwisleton/capture-knowledge-action.git && ./capture-knowledge-action/app/setup.sh
   ```

2. It shows a long address. Open it in a new tab and approve. **The next page fails to open: that is expected.** Copy its
   whole address, which starts with `http://127.0.0.1`.
3. Within five minutes of step 2's address, open a second Cloud Shell tab with `+`, and give it that address between quotes:

   ```bash
   curl '<the address>'
   ```

4. The first tab says that CKA is connected. In it, store the three keys and delete the copy:

   ```bash
   cd ~/capture-knowledge-action/app/data/secrets && for key in cka.capture.google-drive.*; do gcloud secrets versions add "${key//./-}" --data-file="$key"; done; cd ~ && rm -rf capture-knowledge-action
   ```

5. Add the last two lines of step 7's settings, and restart.

On a computer with Docker, do the same in its terminal, without step 3: the page opens. Then paste the three files into
Secret Manager.

## Changing something

Every change is the same: Secret Manager → the secret → New version → paste → Add. Then stop and start `cka`
in Compute Engine. CKA is away for a few minutes.

- **To update CKA,** change `CKA_VERSION`. It makes a backup first, and if that fails it stays as it was. **If the new version does not start, do not
  just put the old one back:** follow [going back](#backups-and-restoring). Use a commit, not
  `main`: with `main`, any restart can bring a new version.
- **To switch a key off,** disable its newest version, and switch its provider to `none` in the settings.
- **Once a month,** stop and start it anyway. Security updates install by themselves, but one to the system's core
  only takes effect then.
- **Something in `app/deploy/gcp` changed, or you want a larger disk or machine:** give `builder` Owner again, then
  Infra Manager → `cka` → Edit → Update, with the new values. Then restart the machine.

## When an email arrives

Look first at Compute Engine → `cka` → Logs → Serial port 1. Lines with `CKA:` say what the last start did, or why it failed. They do not show keys or meetings, but can quote a wrong setting.

| Email | Usual causes |
|---|---|
| CKA does not answer | You have just updated it: see above. A wrong setting or a missing key: the serial port usually names it. The DNS record. The machine is stopped |
| CKA has not been backed up | The disk is full, or CKA keeps restarting. It comes about 26 hours after the last good copy, and about four hours after the machine falls silent |

## Backups and restoring

Each night at 02:00 UTC the machine pauses CKA for a few seconds and makes [one file](production-environment.md#backups) with every
note, decision and setting made in CKA. It keeps 14 days of them on its own disk and 14 days in
the bucket, in the same region. After 14 days with no new backup, for example with the machine stopped, the bucket is empty. **They hold every transcript.** Anybody with a role on the project's storage can read them. The
machine can add and read them, but not delete or replace them.

Not in them: the secrets, which stay in Secret Manager, and events still waiting.

To restore the newest, open Cloud Shell (the `>_` button at the top of the console), and sign in to the machine:

```bash
gcloud compute ssh cka --zone europe-west2-b --tunnel-through-iap
```

Then `sudo -i`, and paste this. It keeps the present notes and database in a folder beside the new ones.

<!-- restore: verify-gcp.sh runs this block -->
```bash
backup=$(ls -t /srv/cka/backups/cka-*.tar.gz | head -1)
version=$(cat /srv/cka/version)
cd /opt/cka/app && systemctl stop cka-backup.timer &&
  docker compose -f docker-compose.production.yml down --volumes &&
  git checkout -q --detach "$version" && git rev-parse HEAD >/srv/cka/version &&
  mkdir -m 700 "/srv/cka/replaced-$(date +%s)" && mv /srv/cka/db /srv/cka/vault /srv/cka/replaced-*/ &&
  install -d -o 1000 -g 1000 /srv/cka/db /srv/cka/vault &&
  scripts/restore.sh "$backup"
```
<!-- end -->

CKA now runs **with capture off**. Look at the notes, and read [what capture will do
again](production-environment.md#restoring). Then stop and start the machine, which turns capture and the nightly backup
back on. Delete the `replaced-` folder once you are happy.

- **If the disk is lost,** first change `CKA_PROVIDER_CAPTURE` to `none` in the settings, or CKA starts empty and captures and
  pays for every meeting again. Then give `builder` Owner again, and Infra Manager → `cka` → Edit → Update makes a new disk. Restart. Copy
  the newest file **from before the loss** with
  `gcloud storage cp gs://<project>-cka-backups/<file> /srv/cka/backups/`, and name it in the block's first line. At the end, change the setting back and restart.

**To go back a version** after an update that went wrong ([why it needs a backup](production-environment.md#going-back-to-an-older-version)):

1. Put the old version in `CKA_VERSION`, but do not restart yet.
2. Sign in as above, and list the backups with `ls -l /srv/cka/backups`.
3. Paste the block with its first two lines changed: `backup=` the file made just before the update, and `version=` the old
   version.
4. Restart, once you have looked at the notes.

## Who can reach what

- **The internet** reaches ports 80 and 443. CKA then asks for a sign-in and a role.
- **SSH** works only through Google's tunnel, for people with a role in the project.
- **The machine's own account** reads the secrets and backups. The containers cannot use it.
- **Whoever owns the project** can read everything. So can the `builder` account while it is Owner.
- **An assistant** cannot connect yet: see [production](production-environment.md).

## Removing it

Export or copy what you want to keep. Then IAM & Admin → Settings → Shut down. That stops everything. The project
can be brought back for 30 days, but the backups may go at once, and Google may charge until the end of the billing period. Terraform refuses to delete the data disk, so that no deployment can.

## Checking the files

```bash
./app/scripts/verify-gcp.sh
```

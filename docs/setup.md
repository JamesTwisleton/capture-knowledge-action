# From nothing to your first meeting

[← Back to the README](../README.md)

CKA reads what was said in a meeting, writes a note about it, and finds the tickets you talked about. It comments on
those tickets, and closes one only after you approve it. This guide sets it up on your own computer. Allow about an
hour: most of it is making accounts and keys, which you do once.

Words in bold are what CKA itself shows you. *Words like these* are on somebody else's page, and may have been
renamed since this was written.

> [!WARNING]
> CKA sends what is said in your meetings, with the names of whoever said it, and your tickets' titles and
> descriptions, to Anthropic. It also comments on real tickets. Make sure your organisation allows the first, and
> begin with a repository made for trying it out.

## 1. What you need

| | For | Costs |
|---|---|---|
| [Docker](https://docs.docker.com/get-docker/), running | CKA itself | Free for personal use; large companies pay for Docker Desktop |
| [Git](https://git-scm.com/downloads) | Downloading CKA | Free |
| An [Anthropic API account](https://platform.claude.com) | Summaries, and deciding which tickets were discussed | You pay for each meeting, and a very little each hour while CKA runs. A Claude subscription does not cover it. Set a monthly limit there |
| A GitHub account | Your tickets, which are GitHub issues | Free |
| A Google account | The meetings, in Google Drive | See below |

- On Linux, you need Docker 28 or later, and your account's number must be 1000. `id -u` prints it.
- On Windows, use a WSL 2 terminal, such as Ubuntu's, for every command here. Nobody has tried this yet.
- Meet transcripts need a paid Google plan. Google lists
  [which ones](https://support.google.com/meet/answer/12849897). With any other account you can still try CKA, by
  typing a transcript yourself in step 6.

## 2. Download CKA

```bash
git clone https://github.com/JamesTwisleton/capture-knowledge-action.git
```

```bash
cd capture-knowledge-action
```

Run every other command in this guide from that folder.

## 3. Get what CKA will ask for

Keep each key to hand until step 4. Treat them like passwords: do not put them in an email, a chat or a ticket.

### Anthropic

1. Open [platform.claude.com/settings/keys](https://platform.claude.com/settings/keys) and make a key.
2. Add some credit. Without it every summary fails.

### GitHub

1. Make a [new private repository](https://github.com/new), such as `cka-trial`.
2. Give it two or three issues with clear titles, such as "Password reset emails arrive late" and "Add dark mode".
   Remember their numbers.
3. Open [a new personal access token](https://github.com/settings/personal-access-tokens/new). Under
   *Repository access* pick *Only select repositories* and choose that one. Under *Permissions* add *Issues*, and set
   it to *Read and write*.
4. Choose when it expires. CKA cannot reach your tickets after that day, until you give it a new one.
5. Make the token and copy it. GitHub shows it once.

If the repository belongs to an organisation, choose the organisation as the *Resource owner*. One of its owners may
have to approve the token before it works.

### Google

Use the Google account that hosts your meetings for all of this.

1. Make an empty folder in [Google Drive](https://drive.google.com), such as "CKA trial". Open it, and copy the
   address from the browser. Do not use Meet's own folder yet: CKA reads every meeting already in the folder, pays for
   each, and comments on the tickets it finds.
2. Make a client, which is what lets CKA ask Google for permission. Open Google's
   [quick setup for personal use](https://console.cloud.google.com/auth/overview/personal), choose *Desktop app* as
   the *Application type*, and continue. Copy the *Client ID* and the *Client secret*. Google shows the secret once.
3. Switch on the Drive API on [its page](https://console.cloud.google.com/apis/library/drive.googleapis.com).
   Check first that the project named at the top is the one you just made: *personal-mode-app*, unless you renamed it.

This client works only for the Google account that made it. For one that colleagues can use too, see
[the longer way](#a-google-client-that-colleagues-can-use).

## 4. Give CKA the keys

```bash
./app/setup.sh
```

It asks five things. Keys do not show as you type or paste them. Enter skips a question, and you can run it again at any
time: it changes only what you answer. After a new Google ID or secret, it connects to Google again.

| It says | You give it |
|---|---|
| **1 of 5. Summaries, by Claude** | The Anthropic key. Then read what it says about your meetings, and type `yes` if you agree |
| **2 of 5. Which tickets a meeting discussed** | Enter. Claude decides unless you have a key for TypeSafe's Jev |
| **3 of 5. Tickets, in GitHub** | The token, then the repository, such as `your-name/cka-trial`. Then `y` |
| **4 of 5. The phrase that asks for a change** | Enter keeps "for the rubber duck". Step 6 uses it |
| **5 of 5. Meetings, from Google Drive** | The client's ID, its secret, and the folder's address |

After the last one it says **Connecting to Google.** The first time takes a few minutes, and then it prints a long
link. Open it in a browser on this computer, choose the account from step 3, and allow CKA to see your Drive files,
all within five minutes. The browser then says **CKA has Google's answer**, and the terminal says
**CKA is connected to Google Drive.**

Google's permission covers reading all of your Drive, because Google has none for a single folder. CKA cannot change
anything there, and looks only in the folder you gave it and the folders directly inside that.

Last, answer `y` to **Let CKA read the meetings in that folder?**

## 5. Start CKA

```bash
./app/start.sh
```

The first time takes several minutes. When it is ready it says **CKA is running at**, with the address, which is
normally <http://localhost:3000>. A line that starts with **Off:** names something you skipped, and why it is off.

It made you a password. This shows it:

```bash
cat app/data/secrets/cka.access.local-password; echo
```

Open the address, choose **Sign in**, and sign in as `local` with that password. You come back to the **Status** page.
Under **Connections**, these should say **Working**:

- **Meeting recordings**, **Notes**, **Tickets**, **Message queue** and **Audit log**, within a minute or so.
- **Summaries** and **Ticket matching**, after about five minutes. Until then they say **Not checked yet**, because each
  check costs a little money.

If one says **Not working**, the reason is under it. See [When something is wrong](#when-something-is-wrong).

## 6. Hold a meeting

You can do this alone. Talk for a minute or two, and say something like this, with your own issues' titles and numbers:

> Let's look at the password reset emails, ticket 1. Customers still get them late. We think it is the mail queue.
> Then dark mode. That one shipped yesterday, so for the rubber duck, close ticket 2.

### With Meet transcripts

1. Start a meeting at [meet.google.com](https://meet.google.com) on a computer. Open *Meeting tools*, then
   *Transcribe*, then *Start transcription*, and confirm if it asks.
2. Say your piece, and leave.
3. Google makes a folder for the meeting, inside a folder called "Google Meet" in your Drive. Google says it
   usually takes a few hours, and can take a day. To see CKA work sooner, type the transcript yourself, as below.
4. When the transcript is in it, as a file of its own or as a tab in Gemini's notes, move that
   meeting's folder into the one you made in step 3.

### Without them

Make a Google Doc in the folder from step 3. Type what was said, with a name before each line, such as
`Sam: let's look at the password reset emails, ticket 1.` Then name the document `First meeting - Transcript`. CKA knows
a transcript by that ending.

## 7. See what CKA made of it

CKA looks in the folder once a minute. It waits up to ten minutes more for Gemini's notes on the meeting, which can
arrive after the transcript, and goes on without them if there are none.

1. On **Status**, the meeting appears under **Meetings**. Open it to read the note, and **What CKA did** underneath.
2. The same note is a file in `app/data/vault`. Any text editor opens it, and so does [Obsidian](https://obsidian.md).
   If you delete one while its transcript is still in the folder, CKA reads that meeting again and pays again.
3. In GitHub, a ticket that CKA was sure about has a comment naming the meeting.
4. On **Triage**, **Waiting for an answer** holds what CKA wants you to decide: comments it was less sure about, and
   closing ticket 2, which always waits for a person. If both are there for one ticket, answer the comment first.
   **Accept: close** closes it in GitHub at once. **Reject** leaves it alone.
5. **Unmatched mentions**, on the same page, holds what sounded like a ticket when CKA could not tell which. Link it to
   the right one, dismiss it, or leave it.

To try again, reopen ticket 2 if you closed it, and give the meeting another name. CKA reads each name once.

## Using it for real meetings

1. In **Triage**, accept or reject what is waiting, and dismiss the failures and unmatched mentions. They are about the
   trial repository. An unmatched mention left behind could later put a comment in the real one.
2. Make a GitHub token for your real repository, as in step 3.
3. Choose where CKA reads. Either move each meeting's folder into the one it reads now, or have it read Meet's own
   folder, "Google Meet". Then it reads every transcript already there, pays for each, and comments on the tickets it
   finds. That includes the older ones, directly inside "Legacy Meet Recordings".
4. Run `./app/setup.sh` again. Give the token and the repository at question 3, and the folder at question 5 if it
   changes. CKA does not ask you again before it comments in the new repository.
5. Run `./app/start.sh`.

A meeting then costs more. For each thousand letters or so of talk, CKA asks about every open ticket. So with many
tickets, start with one meeting, and look at what it cost.

CKA posts at most ten comments a meeting without asking. The rest wait in **Triage**.

## A Google client that colleagues can use

This takes a project of its own, because Google cannot turn a personal one into this kind.

1. Make a project at [console.cloud.google.com](https://console.cloud.google.com) and switch on the Drive API in it.
2. In *Google Auth Platform*, under *Audience*, choose *Internal*. It is offered only to organisations.
3. If it is not offered, choose *External* and then *Publish app*. Left in *Testing*, Google disconnects CKA after seven
   days. When you connect, Google will warn that it has not verified the app. It is your own, so choose *Advanced* and
   carry on.
4. Under *Clients*, make one of the type *Desktop app*.
5. If you are still setting up, go on to step 4 with this ID and secret. If not, run `./app/setup.sh` again and give the
   new ID and secret at question 5. It connects to Google again. Answer `y` at the end, then run `./app/start.sh`.

## When something is wrong

| What you see | What to do |
|---|---|
| **CKA cannot use Docker.** | Start Docker, wait until it says it is running, and try again |
| **CKA did not start.** | The reason is above that line. If it says a port is already allocated, another program uses it: change the setting with that number in `app/.env` |
| Google says access is blocked, with `org_internal` or `client_user_mismatch` | You chose a different Google account from the one the client belongs to |
| Google says your administrator must allow the app | Your organisation limits which apps may read Drive. Ask its Google administrator |
| **Google is not connected.** | Run `./app/setup.sh` again and press Enter until question 5. If Google refused the ID or secret, give both again. It then asks Google again. Answer `y` at the end, and run `./app/start.sh` |
| **Meeting recordings** says **Not working** | Often the Drive API is not switched on, or the folder belongs to another account. If it worked for a week and stopped, the client is still in *Testing*: publish it. Then, or if Google's permission has ended, run `./app/scripts/google-consent.sh`, then `./app/start.sh` |
| **Tickets** says **Not working**, or a failure mentions 401, 403 or 404 | The token has expired, lacks *Issues*, may only read, or is for another repository. Make a new one and run `./app/setup.sh` |
| **Summaries** says **Not working** | The key is wrong, or the Anthropic account has no credit |
| The meeting never appears | Its transcript must be in the folder CKA reads, or in a folder directly inside it. It is a file ending in `- Transcript`, or a tab in Gemini's notes. Folders on a shared drive do not work yet |
| There is a comment, but nothing to close | CKA needs the phrase and the ticket's number in one sentence, with the number in digits. Meet may have written "two" for "2". The note shows what it wrote |
| Something is under **Meetings CKA could not finish**, or under **Failed** on **Triage** | The reason is beside it. Put that right, then choose **Try again**. If the ticket is already closed, choose **Dismiss** |
| It is under **Stuck meetings** | Its note was not written within ten minutes. When the connections all work, choose **Try again** |
| Something else | `docker logs cka-backend` prints what CKA has been doing. It includes meeting titles, so read it before you share it |

After changing a key or `app/.env`, run `./app/start.sh` again. It signs everybody out.

## Stopping, and taking it away

`docker stop cka-backend cka-frontend cka-event-bus` stops CKA and keeps everything. `./app/start.sh` starts it again.
After the computer has restarted, run that too. CKA works only while the computer is on.

To cut it off for good, delete the [GitHub token](https://github.com/settings/personal-access-tokens), the
[Anthropic key](https://platform.claude.com/settings/keys), TypeSafe's if you gave one, and CKA's
[access to your Google account](https://myaccount.google.com/permissions). What it wrote on your
tickets stays there.

On this computer, run `docker compose down -v` in `app/` to remove the containers and any meeting still queued. Your
notes, the database and the keys are in `app/data`, and your settings in `app/.env`. They stay until you delete them.

Running CKA in other ways, and changing its code: [the local environment](docker-environment.md).

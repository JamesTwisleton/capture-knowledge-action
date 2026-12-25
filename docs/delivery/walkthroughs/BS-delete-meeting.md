# Walkthrough: deleting one meeting everywhere

Beyond scope: no ticket asks for it now. T29 (data protection) would otherwise do it after the MVP.

## The brief

**Purpose.** A business will be asked to remove what a recording holds. Today nobody can: deleting the note makes CKA
capture the meeting again, and copies stay in the database. Now an administrator can delete one meeting.

**What changes when this merges.** Two new requests, both for administrators. There is no button yet.

- `POST /api/deleted-meetings` with `{"title": "…", "cannotBeUndone": true}`. The title must be exact, and without the
  second part nothing happens. The answer lists what CKA could not delete.
- `GET /api/deleted-meetings` lists what was deleted, by whom and when, and warns if a meeting has come back.

**Where a meeting's words are kept, and what happens to them**

| Place | After deleting |
|---|---|
| The note in the vault, wherever it was filed, with copies in hidden folders such as Obsidian's `.trash` | Deleted, with anything people added to it |
| Database: the meeting's title and addresses, passages behind comments, closes and unmatched mentions, a failed step's copy | Rows deleted |
| Database: the audit chain, which quotes passages, the title, addresses and error texts | Every recorded step stays, with its time, person, score and model. The words are replaced by "removed" |
| Database file: SQLite leaves deleted text in the file | The file is written again without it |
| Messages waiting in RabbitMQ, or set aside there | Thrown away when their turn comes, before any step sees them |

**The audit chain is not tamper-evident**, before this or after it: anybody who can write to the database file can change
it unnoticed. Nothing in CKA checks it.

**What CKA cannot delete.** The answer to the request says this too.

- Comments already on tickets. It names the tickets.
- The recording and transcript in Google Drive.
- Backups made before the deletion, for as long as they are kept: 14 days, with PR 68's script.
- What Anthropic, TypeSafe and people's own assistants were sent.
- **RabbitMQ's own files.** I checked: a message CKA has finished with stays in them, even after a restart, until
  RabbitMQ needs the space. So a whole transcript can stay there for months.
- CKA's logs, which hold titles and error texts, and copies of the vault that people synced elsewhere.

**Risks, and what limits each**

| Risk | Limit |
|---|---|
| The wrong meeting is deleted | The exact title must be sent, and only an administrator can. **It cannot be undone** |
| It comes back from Drive, a retry or a waiting message | CKA keeps a fingerprint of the title and refuses all three |
| It comes back from a restored backup | The fingerprints are also in a file outside the database and the vault. At the next start CKA logs a warning and lists the meeting as back. Whatever waited for a decision is deleted at once, so nobody acts on it by accident. The rest waits for an administrator |
| CKA is working on the meeting at that moment | Refused, and nothing is deleted. Try again when it has finished |
| Its note cannot be deleted, or was renamed inside | The rest is deleted, and the answer says what to look for |
| Two meetings have the same title | Both go. CKA has always treated them as one |

**One question for you.** Should CKA keep the title of a deleted meeting? **Suggested: no**, because a title can itself be
private ("Dismissing …"). The list then shows only who deleted it, and when. Built that way.

**Say it in your own words to merge:** why the fingerprints are kept outside the database.

# The walkthrough

## In what order it happens

1. The request is refused unless the title is exact, the confirmation is there, and nothing is working on the meeting.
2. In one database transaction, the words in its audit steps are replaced, one step says who deleted it, and its rows go.
3. The last act of that transaction writes its fingerprint to `app/data/deleted/meetings.tsv`. If that fails, nothing is
   deleted.
4. Its notes are deleted. This comes after the fingerprint is saved: a note that is gone while CKA still remembers the
   meeting makes it capture the meeting again, and pay for it.
5. SQLite writes its file again, without the deleted text.

If step 4 or 5 fails, the answer says what is left, and sending the request again finishes it.

A **fingerprint** is a SHA-256 of the title. CKA can check whether a title was deleted, but cannot read the title back.
Somebody who guesses the title can check the guess, so it is not a secret.

## How it stays deleted

| It could come back from | What stops it |
|---|---|
| Its files in Drive | The folder watcher counts a deleted title as captured |
| A message still waiting in RabbitMQ | It is checked before any step sees it, and thrown away |
| A failed step set aside in RabbitMQ | It is not added to the list, so nobody can retry it |
| A restored backup | Nothing. The next start warns, removes what people could act on, and the list shows its title until it is deleted again |

## Reading order

1. `V22__deleted_meeting.sql`, then `DeletedMeetings.delete`.
2. `MeetingDeletion`: `delete`, then `guarding`.
3. `AuditTrail.withoutWords`, for what is left of each step.
   People cannot type a reason anywhere, and an entry names a ticket by its ID, never by its title.
4. `MeetingDeletionTest.noneOfItsWordsIsLeft`, which searches every file CKA wrote in the test.

## Still weak

- **Whoever adds hashes to the audit chain must allow for this.** Deleting a meeting replaces the words in its entries, so
  a hash over those words would then fail. Hash the words apart from the rest, or sign the replacement.
- **RabbitMQ keeps handled messages in its files**, as the brief says. Emptying them means replacing its volume while
  nothing is waiting. CKA does not do that, and I have not tried it.
- **A step CKA cannot read has no title.** One from an older version is deleted with its meeting if it is in the list, and
  not if it arrives there later. A person has to dismiss it.
- **What came back is looked for in the visible notes and the database**, not in hidden folders of the vault.
- **A transcript waiting for a provider that is switched off stays in RabbitMQ** until that provider is on again.
- **A new meeting with a deleted title is never captured.** Rename its files first.
- **The logs keep the title**, and so does whoever has a copy of the vault.
- **Deleted is not shredded.** The disk may keep old blocks until they are used again.
- **Only the vault that is set up now is searched**, and only for notes CKA wrote that still have their title. A person's own note that quotes the
  meeting stays.
- **The production setup (PR 56) and the restore script (PR 68) are not on this line.** The first needs the new folder
  mounted, or a restored backup is not noticed there.
- **The suggestions on where the lines sit forget what people decided about this meeting.**

## Check yourself

1. Why is a meeting deleted by its title, and not by its chain?
2. What happens if a transcript arrives from RabbitMQ a second after the deletion?
3. You restore last night's backup. What does CKA know, and what does it leave to you?

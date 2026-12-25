# Walkthrough: deleting one meeting everywhere

Beyond scope: no ticket asks for it now. T29 (data protection) would otherwise do it after the MVP.

## The brief

**Purpose.** A business will be asked to remove what a recording holds. Today nobody can: deleting the note makes CKA
capture the meeting again, and copies stay in the database. Now an administrator can delete one meeting.

**What changes when this merges.** Two new requests, for administrators only. There is no button yet.

- `POST /api/deleted-meetings` with `{"title": "…", "cannotBeUndone": true}` deletes. Without the second part it does
  nothing, and says what would stay. The answer says what is left.
- `GET /api/deleted-meetings` lists who deleted what and when, and shows a meeting that has come back.

**Where a meeting's words are kept, and what happens to them**

| Place | After deleting |
|---|---|
| Notes in the vault, wherever they were filed, and in hidden folders such as Obsidian's trash | Deleted, with anything people added |
| Database: title, addresses, quoted passages, failed steps | Deleted, and the file is written again without them |
| Database: the history of what CKA did (the audit chain) | Every recorded step stays, with its time, person, score and model. The words become "removed" |
| Messages waiting in RabbitMQ | Thrown away before any step sees them |

**What CKA cannot delete.** The answer says this too.

- Comments already on tickets, and the recording in Google Drive.
- What Anthropic, TypeSafe and people's own assistants were sent.
- Earlier backups: 14 days, with PR 68's script.
- **RabbitMQ's own files. They can hold the whole transcript for months.** I measured it: see question 2.
- CKA's logs, which hold titles and error texts, and copies of the notes that people or Obsidian keep elsewhere.

**Risks, and what limits each**

| Risk | Limit |
|---|---|
| The wrong meeting is deleted. **It cannot be undone** | The title must be exact. Two meetings with one title both go: CKA has always treated them as one |
| It comes back from Drive or a waiting message | CKA keeps a **fingerprint** of the title: a code made from it, which cannot be turned back into it. It refuses whatever matches |
| It comes back from a restored backup | The fingerprints are also in a file of their own. The next start warns, and nobody can act on the meeting |
| CKA is working on the meeting | Refused. Try again later |

The history is not tamper-evident, before this or after it: whoever can write to the database file can change it unnoticed.

**Two questions for you**

1. Should CKA keep the title of a deleted meeting? **Suggested: no**, because a title can itself be private
   ("Dismissing …"). The list then shows only who deleted a meeting, and when. Built that way.
2. What about RabbitMQ's copy? No setting I tried removes it. **Suggested: say so for now, and before a customer is
   promised deletion, make it a ticket** to keep transcripts in the database and send only an ID through RabbitMQ.

**Say it in your own words to merge:** why the fingerprints are also kept outside the database.

# The walkthrough

## In what order it happens

1. The request is refused unless the title is exact, the confirmation is there, and nothing is working on the meeting.
2. In one database transaction, the words in its audit steps are replaced, one step says who deleted it, and its rows go.
3. Once that is saved, its fingerprint is added to `app/data/deleted/meetings.tsv`. Not before: a line there for a
   deletion the database refused would carry it out at the next start.
4. Its notes are deleted. This comes after the fingerprint is saved: a note that is gone while CKA still remembers the
   meeting makes it capture the meeting again, and pay for it.
5. SQLite writes its file again, without the deleted text.

If step 3, 4 or 5 fails, the answer says what is left, and sending the request again finishes it.

The fingerprint is a SHA-256. Somebody who guesses a title can check the guess, so it is not a secret.

## Reading order

1. `V30__deleted_meeting.sql`, then `DeletedMeetings.delete`.
2. `MeetingDeletion`: `delete`, then `guarding`.
3. `AuditTrail.withoutWords`, for what is left of each step.
   People cannot type a reason anywhere, and an entry names a ticket by its ID, never by its title.
4. `MeetingDeletionTest.noneOfItsWordsIsLeft`, which searches every file CKA wrote in the test.

## Still weak

- **Whoever adds hashes to the audit chain must allow for this.** Deleting a meeting replaces the words in its entries, so
  a hash over those words would then fail. Hash the words apart from the rest, or sign the replacement.
- **RabbitMQ's copy of handled messages.** Measured on the version CKA uses, with one marked message of 60 KB, handled:

  | Afterwards | Still in RabbitMQ's files? |
  |---|---|
  | 200 more messages handled | Yes |
  | 0, 1 or 20 more, then a restart | Yes |
  | 200 more, then a restart | No |
  | With a limit of 1 MB on its log: 60 more, then a restart | Yes |
  | With the older kind of queue: 40 more, then a restart | Yes |

  So a quiet installation keeps it, and nobody can say for how long. Sending only an ID would cure it, but every step,
  retry and saved failure reads the transcript from the message today, so it is a change of its own.
- **A step CKA cannot read has no title.** One from an older version is deleted with its meeting if it is in the list, and
  not if it arrives there later. A person has to dismiss it.
- **While the vault cannot be read, a note that came back is not listed.** The log says so.
- **A transcript waiting for a provider that is switched off stays in RabbitMQ** until that provider is on again.
- **A new meeting with a deleted title is never captured.** Rename its files first.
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

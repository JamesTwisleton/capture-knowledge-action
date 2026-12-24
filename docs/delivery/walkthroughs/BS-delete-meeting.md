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
| Database: the audit chain, which quotes passages, the title, addresses and error texts | Every step stays, with its time, person, score and model. The words are replaced by "removed" |
| Database file: SQLite leaves deleted text in the file | The file is written again without it |
| Messages waiting in RabbitMQ, or set aside there | Thrown away when their turn comes, before any step sees them |

**What CKA cannot delete.** The answer to the request says this too.

- Comments already on tickets. It names the tickets.
- The recording and transcript in Google Drive.
- Backups made before the deletion, which are kept for 14 days.
- What Anthropic, TypeSafe and people's own assistants were sent.
- CKA's logs, which hold titles and error texts, and copies of the vault that people synced elsewhere.

**Risks, and what limits each**

| Risk | Limit |
|---|---|
| The wrong meeting is deleted | The exact title must be sent, and only an administrator can. **It cannot be undone** |
| It comes back from Drive, a retry or a waiting message | CKA keeps a fingerprint of the title and refuses all three |
| It comes back from a restored backup | The fingerprints are also in a file outside the database and the vault. At the next start CKA logs a warning and lists the meeting as back. It is not deleted again by itself |
| CKA is working on the meeting at that moment | Refused, and nothing is deleted. Try again when it has finished |
| Two meetings have the same title | Both go. CKA has always treated them as one |

**One question for you.** Should CKA keep the title of a deleted meeting? **Suggested: no**, because a title can itself be
private ("Dismissing …"). The list then shows only when it was captured and deleted, and by whom. Built that way.

**Say it in your own words to merge:** why the fingerprints are kept outside the database.

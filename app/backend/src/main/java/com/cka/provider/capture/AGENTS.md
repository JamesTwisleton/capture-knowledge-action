# `com.cka.provider.capture` — content listeners

The Capture stage's provider: `ContentListener`, which finds new content and hands each item to
`CaptureStage` exactly once. `FolderWatcher` (T09) is the implementation.

| | |
|---|---|
| Polls | a `MeetingSource`, which says which meetings are there and whether each is complete |
| Meet | `GoogleMeetSource`, which knows how Meet names files, over a `RecordingFolder` |
| Drive | `GoogleDriveRecordingFolder`, built by `GoogleDriveConfiguration` from a refresh token |
| Consent | `GoogleConsent`, run once through `app/scripts/google-consent.sh` to get that token |
| Gemini | `GeminiNotes`, which splits a notes document into its summary and transcript tabs |
| Handed on | `CapturedItems`, in SQLite as `SqlCapturedItems` (the `captured_item` table), one for each pipeline |
| Never stored | `CapturedItems.unstored()` and `retry()`, read through `pipeline/Meetings`; served by `api/UnstoredCapturesController` |
| Interval | `cka.capture.poll-interval`, measured from the end of the previous poll |
| Status | `FolderWatcher.status()`, a `PollingStatus` for T16's activity log |

Grouping Meet's files into meetings, deciding which are ready and naming the content type is
`GoogleMeetSource`'s, is testable with no Google account, and is where the bugs are. Reaching Drive is
a `RecordingFolder` implementation and nothing else. When to look, what was handed on already and what
happens when that fails is `FolderWatcher`'s, for every source.

- **A new source passes `CaptureContract`**, in the tests of this package. Extend it, and supply only how a
  meeting gets there.
- **A meeting is known by `CapturedContent.sourceId`, never by its title** (T24): the provider's name, a
  colon, and an ID of its own. It must stay the same when a file arrives later or is moved, and differ for
  two meetings with one title. Meet has no such ID. A title with Meet's date and time in it will do; any other also
  needs the folder it is in. So moving an undated meeting to another folder captures it again, and two
  undated ones with one name in one folder count as one.
- **A meeting captured before T24 is recorded under its title alone**, so `Found.sourceIdBefore` is looked up
  too. A new undated meeting with an old one's title is therefore still skipped.
- **`listen(Consumer)` is push-shaped on purpose.** A folder watcher polls on its own schedule and
  calls the consumer; a webhook receiver would call it from a request. Both fit, and neither
  leaks its mechanism into the stage. Don't add a `poll()` to the interface for one of them.
- **"Exactly once" is the implementation's job.** The listener remembers what it has already
  handed over — a re-delivered recording would start a second action decision chain and comment
  on every ticket twice.
- **A listener is used once, and can be stopped** (T25), because the settings can name another folder while CKA runs.
  `stop()` lets the meeting being handed on finish, and begins no other.
- **Meetings that were in a new folder already are skipped**, unless whoever approves the folder asks for them. One
  from the last day that is not complete, or still waits for Gemini's notes, counts as new.
  They are rows in `captured_item` marked `skipped`, which count as captured and are on no list. A source that says
  when each meeting's newest part arrived (`Found.newestPart`) spares CKA reading all of them to find that out.
- **Assign the content type here** (`CapturedContent.contentType`, PRD 7.6), from what the source
  knows — for Meet, the meeting title. The LLM provider picks its prompt by it.
- Polling status for the front end (T09) is an addition to the implementation, not to this
  interface, unless a second listener needs it too. `ProviderSet.watcher()` finds the watcher for those who ask.

## The folder watcher and Meet

- **Meet names a meeting's files alike**, with a suffix saying which is which, and grouping by
  that shared prefix is the whole mechanism. A `FolderFile` carries the id and link as well, so
  the note can link back to what it came from. The suffixes (Meet separates them with an en
  dash) are a vendor's naming convention rather than an API: re-check them against a real
  recording before trusting them.
- **Speech comes from a transcript file or from the notes document's transcript tab.** Gemini
  writes one document with both tabs and often no separate transcript file, so either counts.
- **A meeting with no speech yet is not handed on.** The transcript is what gets summarised, so
  publishing without one starts a chain the LLM provider cannot finish, and the failure surfaces
  two stages from the folder that caused it. Meet writes the recording first and the transcript
  minutes later, so an incomplete meeting is normal and must not be remembered as handed on —
  nor must one whose transcript is still empty.
- **The content type is the meeting's own name, and nothing maps it.** PRD 7.6 keys prompts by
  content type, says adding one is a row rather than code, and `PromptStore.current` already
  falls back to General for a type it has never seen. A table of known meeting names here would
  be a second place to add a type, and the one that silently wins. The name is the title with
  Drive's "Copy of" and Meet's timestamp ("started 2026/06/27 21:43 BST", "Jun 27, 2026 at …")
  removed. Brackets are left alone: "Planning (Q4)" is a name.
- **A failure is caught per meeting, not per poll.** The consumer is the bus and a publish can
  fail; catching around the loop means one failure skips every meeting after it, and since the
  failing one keeps its place at the front of the next poll, the folder stops making progress at
  all.
- **A meeting is claimed before it is handed on**, and the claim is given back if the hand-off
  throws, so that is retried. Claimed afterwards, a database that could be read but not written
  handed the same meeting on every poll, a paid summary each time. The price is a crash between
  the two: the meeting is then on the unstored list for a person rather than retried by itself. An
  `EventBus.UnconfirmedException` keeps the claim for the same reason: the event may have arrived.
- **A transcript waits up to `cka.capture.notes-wait` for Gemini's notes**, which arrive
  separately. A meeting is never looked at again once handed on, so without the wait late notes
  were lost.
- **A file that cannot be read throws; it does not read as empty.** An unreadable transcript means
  trying again. Unreadable notes are waited for like late ones, then gone without.
- **The first of two files with one name is kept, and shortcuts are listed last**, so one that
  cannot be opened does not hide a real file.
- **The configured folder and the folders directly inside it.** Since July 2026 Meet gives each
  meeting its own folder in "Google Meet" and moves "Meet Recordings" in beside them
  ([announcement](https://workspaceupdates.googleblog.com/2026/07/google-meet-now-organizes-your-meeting-notes-transcripts-and-recordings-in-your-Google-Drive.html)).
  Attendees get shortcuts, which are read as the file they point at. Built from the announcement,
  not yet checked against a real folder.
- **A poll never throws.** It runs on a timer with nothing above it to catch anything, so an
  unreachable folder is logged and the next poll still happens. A timer that dies on the first
  network blip takes the pipeline quiet with it and says so only once.
- **What it has handed on is in SQLite**, because DevTools restarts the backend on every class
  change and an in-memory set re-summarised the whole folder each time. The capture record is
  read inside the per-meeting catch: it is a query, and one thrown out of a poll cancels the
  timer. Deleting a note asks for its meeting again — see `pipeline/RecaptureDeletedNotes`.
- **`scheduleWithFixedDelay`, not `scheduleAtFixedRate`.** The delay runs from the end of the
  previous poll, so a slow folder spaces its own polls out instead of queueing a backlog the
  executor then runs back to back. One thread, so two polls never walk the folder at once.

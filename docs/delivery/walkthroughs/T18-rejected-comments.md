# T18 walkthrough: a rejected comment stays rejected

## The brief, on one page

**Why it exists.** You reject a comment on 142. Later the same meeting is judged again, and the model is more certain
this time. CKA then posted the comment you had rejected. An assistant can now start such a second judging, so this had
to be fixed.

**What changes for you.** Your "no" holds. If you rejected a comment, or gave it up after it failed, CKA no longer posts
it by itself for that meeting. The meeting's history then says "Did not comment on 142, because somebody had already
turned that down for this meeting". A line "Proposed" follows. Unless
the meeting was captured again, nothing new waits for you.

A meeting can be judged again in four ways:

| Way | What happens to a comment you rejected |
|---|---|
| CKA was stopped halfway, and starts again | It stays rejected |
| Somebody retries a failed judging | It stays rejected |
| Somebody switches provider for one meeting | It stays rejected |
| You delete the note, so the meeting is captured again | It is not posted. CKA asks you again |

**What could go wrong**

1. **You say no in the second the comment is on its way to GitHub.** It is posted, and CKA goes on showing it as
   rejected. CKA asks just before each comment, not during.
2. **CKA knows a meeting by its title.** Rename the meeting's files, or copy them, and CKA sees a new meeting. It does not
   know your "no" there, and may post. The other way round, if you delete a note, and a different meeting with exactly that title is
   captured, a comment you had rejected for the first one waits for you. The same goes for ticket 142 of another
   tracker, after you change trackers.
3. **It errs on the side of asking.** Even if you approve that comment the second time, a third capture asks again.

**What proves it.** `aNoHolds` rejects a comment and judges the meeting again in each of the four ways.
`whatCountsAsANo` checks that a comment that waits, was approved or failed does not count as a no. `aNoGivenMeanwhileCounts` says no while the meeting's other
comments are being posted. `anUnreadableNoStopsTheComment` checks that a comment is not posted if CKA cannot read whether you had said no.

**What the reviewers found.** The first version also compared where the recording came from. That can change between two
captures, for example when the recording arrives after the transcript, and your "no" was then lost. They also
found the history saying "did not comment" about a comment you had approved the second time.

**For you to decide.** After you delete a note, should CKA ask again about a comment you had rejected? *Suggested: yes,
as built. You asked for the meeting to be done again, and nothing is posted unless you say so.*

**Say it in your own words to merge:** why does CKA look for your "no" before each comment, and not once per meeting?

## Where to look

`ActionStage.handle` asks, and `TriageStore.turnedDown` answers. A comment turned down becomes a proposal. If the meeting
already has a row for that comment, the row stays as it is.

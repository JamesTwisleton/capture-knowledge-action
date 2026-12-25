# T18 walkthrough: a rejected comment stays rejected

## The brief, on one page

**Why it exists.** You reject a comment on 142. Later the same meeting is judged again, and the model is more certain
this time. CKA then posted the comment you had rejected. An assistant can now start such a second judging, so this had
to be fixed.

**What changes for you.** Your "no" holds. If you rejected a comment, or gave it up after it failed, CKA no longer posts
it by itself for that meeting. The meeting's history then says "Did not comment on 142, because somebody had already
turned that down for this meeting".

A meeting can be judged again in four ways:

| Way | What happens to a comment you rejected |
|---|---|
| CKA was stopped halfway, and starts again | It stays rejected |
| Somebody retries a failed judging | It stays rejected |
| Somebody switches provider for one meeting | It stays rejected |
| You delete the note, so the meeting is captured again | It is not posted. CKA asks you again |

**What could go wrong**

1. **You say no in the second the comment is on its way to GitHub.** It is posted. CKA asks just before each comment,
   not during.
2. **A new recording with the same file and the same title counts as the same meeting.** Its comment then waits for you
   instead of being posted.

**What proves it.** `aNoHolds` rejects a comment and judges the meeting again in each of the four ways.
`whatCountsAsANo` checks that nothing else counts as a no. `aNoGivenMeanwhileCounts` says no while the meeting's other
comments are being posted. `anUnreadableNoStopsTheComment` checks that when the database cannot answer, nothing is posted.

**For you to decide.** After you delete a note, should CKA ask again about a comment you had rejected? *Suggested: yes,
as built. You asked for the meeting to be done again, and nothing is posted unless you say so.*

**Say it in your own words to merge:** why does CKA look for your "no" before each comment, and not once per meeting?

## Where to look

`ActionStage.handle` asks, and `TriageStore.turnedDown` answers. A comment turned down becomes a proposal. If the meeting
already has a row for that comment, the row stays as it is.

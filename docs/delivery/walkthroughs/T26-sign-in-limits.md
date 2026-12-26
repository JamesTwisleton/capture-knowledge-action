# T26 walkthrough: how long a sign-in lasts

**Beyond scope.** No ticket asks for this and none depends on it. Closing it unmerged means that a page left open on a
shared or lost laptop stays signed in for as long as CKA runs.

## The brief, on one page

**Why it exists.** Pages check for updates every 3 seconds, and each check counted as activity. So the 30-minute
limit never ended anybody's sign-in while a page was showing.

**What changes for you.**

| When | What happens |
|---|---|
| Nobody touches a page for 30 minutes | You are signed out. Pressing, typing and scrolling with a finger or a wheel count. Moving the mouse does not, nor does the page refreshing itself |
| 12 hours after you signed in | You are signed out, whatever you are doing |
| 5 minutes before either | Your name in the header gives way to a warning, with a button to stay signed in, or to sign in again |
| You are signed out | What you were reading goes, and the page says which limit it was |
| You sign in again | You come back to the page you were on |

**What you could lose.** Nothing you had sent. A button pressed too late does nothing and the page says so, as before.
A ticket you had chosen for a mention, but not linked, has to be chosen again. A prompt you were
writing is kept in that browser tab for you alone, and is there when you sign in again.

**What could go wrong.**

1. **Reading without touching.** Somebody who reads a long transcript for 30 minutes without scrolling is signed out.
   So is somebody moving through it with a screen reader, which the browser does not report. Both get the warning first.
   A page behind another tab cannot warn: you find the reason when you return.
2. **Your identity provider may sign you straight back in.** CKA ends its own sign-in, not Google's or Okta's. So after
   12 hours one press may be enough, unless the provider asks for a password.
3. **Removing somebody's access still needs a restart.** The 12 hours limit how long someone removed only at the
   provider can go on.
4. **The time limits use the computer's clock.** Turning it back makes a sign-in last longer.

**What proves it.**

| Claim | Proof |
|---|---|
| Refreshing does not count | A test refreshes each minute, with a clock it moves, and is signed out at 30 |
| 12 hours is the end | A test is active every 20 minutes, and is signed out at 12 hours with the reason |
| It is too late once the time is up | Activity after 30 minutes does not bring the sign-in back, and a change is refused |
| The page tells CKA only about people | In Chrome and in Safari's engine, a page that refreshes itself says nothing, and each press, key or turn of the wheel is told once |
| The warning moves no button | A test compares a button's place before and during it, on the smallest iPhone too |
| You come back to the same page | A test signs in again from Triage and lands on Triage |

**For you to decide.** Are 30 minutes and 12 hours right? *Suggested: yes. They fit one working day, and the numbers are
two lines in `SignInLimits`, and the sentences in `sign-in.tsx`.*

**Say it in your own words to merge:** why can CKA not use the web server's own time limit?

## Where to look

1. `SignInLimits`: both limits, and why an ended session is kept but signs nobody in. It is kept so the page can be told
   why, even the next morning.
2. `SecurityConfiguration`: the check runs before the session is read, and both ways of signing in start the clock.
3. `lib/api.ts`: `touched`, sent as `X-Person-Active`. If the call fails, the next one says it.
4. `sign-in.tsx`: the warning, the reason and the way back.

## Not proven

- **What you were reading goes only once CKA answers.** A laptop that wakes with CKA stopped still shows the last page.
- A real identity provider.
- A laptop that sleeps past the limit. The test moves a clock instead.

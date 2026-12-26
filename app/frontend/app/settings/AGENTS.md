# `app/settings/` — the settings page

The settings in use, what somebody proposed instead, and an administrator's answer (T25). Only an administrator sees it.

- **`words.ts` says what the settings mean**: what is read, which companies get it, and what may happen to a ticket. The
  card of a proposal shows the same sentences for the settings it would bring, and marks each that differs. So a new
  setting that changes where something goes needs a word in `inWords`, or the person who approves is not told.
- **A card shows each value exactly as it was proposed too**, because an assistant may have been talked into it.
- **A folder and a repository have a link**, so that a person can see which one an ID means.
- **"Approve" waits for the number of older recordings**, if the proposal changes the folder. It is asked once, because
  CKA has to look in the folder. The number that was ticked is sent, and CKA refuses if there are more by then.
- **It also waits while the settings in use cannot be read**, because a card compares with them.
- **Never ask for a key here.** Keys are in files, and no request accepts one.

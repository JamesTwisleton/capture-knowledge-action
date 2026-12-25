# `app/trial/` — the trial page

Switches trial mode, and compares what CKA would have done with what people say was discussed (T28).

- **`compared.tsx` has nothing to show until somebody has listed the tickets.** The back end leaves out CKA's answer until
  then, so do not fetch it from `/api/actions` to fill the gap.
- **A list is saved once.** `list-tickets.tsx` says so before the button is pressed.
- The banner on every page is [`trial-banner.tsx`](../trial-banner.tsx). It reads `trialMode` from `/api/me`.

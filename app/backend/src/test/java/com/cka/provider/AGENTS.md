# `com.cka.provider` — tests for what every provider shares

Tests for [`main/.../provider`](../../../../../main/java/com/cka/provider/AGENTS.md). Each capability's
own tests are in its folder.

| Class | Covers |
|---|---|
| `ProviderChecksTest` | when providers are checked, what a slow or broken one shows, and that paid checks are rare |

- **The clock is a field and checks run on the calling thread**, so an hour passes in one line. Only the
  hanging provider's test uses real threads and real time.
- **`StatusControllerTest` covers the real wiring**: that every provider has its row, and that the timer starts.

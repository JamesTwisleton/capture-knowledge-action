# `com.cka.provider.decision.questions` — question provider tests

- **`FakeModelServer` is a real HTTP server, not a mocked `ChatModel`.** What matters here is the
  bytes: that the schema is sent, and that untrusted text is in the user message and nowhere else.
- **`*LiveTest` calls a paid API, and is skipped unless two variables are set**: the provider's key
  and `CKA_LIVE_TESTS=true`. The key alone is not enough, because Compose gives the backend container
  every key in `app/.env`. Send only invented text. Results go in the walkthrough, with the date.

  ```sh
  CKA_LIVE_TESTS=true LLM_API_KEY=… ./mvnw test -Dtest=LlmQuestionProviderLiveTest
  CKA_LIVE_TESTS=true TYPESAFE_API_KEY=… ./mvnw test -Dtest=JevQuestionProviderLiveTest
  ```

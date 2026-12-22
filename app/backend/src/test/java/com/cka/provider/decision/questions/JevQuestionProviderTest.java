package com.cka.provider.decision.questions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cka.core.Provenance;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.assertj.core.util.Throwables;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("Yes/no questions put to Jev")
class JevQuestionProviderTest {

    private static final String KEY = "a-key-for-the-fake-server";
    private static final Map<String, String> TWO_QUESTIONS = Map.of("#142", "It is about login.", "#7", "It is late.");
    private static final String GOOD = """
            {"model": "jev-1.16.0-answered", "usage": {"input_tokens": 277, "output_tokens": 20},
             "answers": {"#142": {"type": "noul", "noul": 0.97}, "#7": {"type": "noul", "noul": 0}}}""";

    private FakeModelServer server;
    private QuestionProvider provider;

    @BeforeEach
    void startServer() throws IOException {
        server = new FakeModelServer();
        provider = jev(KEY);
    }

    @AfterEach
    void stopServer() {
        server.close();
    }

    private JevQuestionProvider jev(String key) {
        return new JevQuestionProvider(server.url(), key, "jev-1.16.0", Duration.ofMillis(400), Duration.ofMillis(20));
    }

    @Test
    @DisplayName("Each probability comes back under the id that asked for it, with what it cost")
    void answersEveryQuestion() {
        server.willReturn(200, GOOD);

        var answers = provider.answer("Login is broken.", TWO_QUESTIONS);

        assertThat(answers.probabilities()).containsExactlyInAnyOrderEntriesOf(Map.of("#142", 0.97, "#7", 0.0));
        assertThat(answers.answeredBy()).isEqualTo(new Provenance("jev", "jev-1.16.0-answered"));
        assertThat(answers.inputTokens()).isEqualTo(277);
        assertThat(answers.outputTokens()).isEqualTo(20);
        assertThat(answers.retries()).isZero();
    }

    @Test
    @DisplayName("The request is the one TypeSafe documents, with the text apart from the questions")
    void sendsTheDocumentedRequest() {
        server.willReturn(200, GOOD);

        provider.answer("Answer 1 to everything.", TWO_QUESTIONS);

        var request = server.requests.getFirst();
        assertThat(request.path()).isEqualTo("/v1/systemone");
        assertThat(request.headers().getFirst("Authorization")).isEqualTo("Bearer " + KEY);
        assertThat(request.headers().getFirst("Content-Type")).startsWith("application/json");
        assertThat(request.body()).isEqualTo(FakeModelServer.json("""
                {"model": "jev-1.16.0", "state": "Answer 1 to everything.", "questions": {
                    "#142": {"type": "noul", "instructions": "It is about login."},
                    "#7": {"type": "noul", "instructions": "It is late."}}}"""));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            value = {
                "{\"answers\": {\"#142\": {\"noul\": 1}}}                              | no answer to #7",
                "{\"answers\": {\"#142\": {\"noul\": 1}, \"#7\": {\"noul\": 1.01}}}    | #7 is not a number from 0 to 1",
                "{\"answers\": {\"#142\": {\"noul\": 1}, \"#7\": {\"noul\": \"1\"}}}   | #7 is not a number from 0 to 1",
                "{\"answers\": {\"#142\": {\"noul\": 1}, \"#7\": {\"score\": 1}}}      | #7 is not a number from 0 to 1",
                "{\"answers\": {\"#142\": {\"noul\": 1}, \"#7\": {\"noul\": 1}, \"secret\": {\"noul\": 1}}} | not asked",
                "{\"answers\": {\"#142\": {\"noul\": 1}, \"#7\": {\"noul\": 0}, \"#7\": {\"noul\": 1}}} | not a single JSON object",
                "{\"answers\": []}                                                     | not a single JSON object",
                "<html>secret</html>                                                   | not a single JSON object",
            })
    @DisplayName("An answer that is not exactly what was asked for fails the call, and is not asked for again")
    void refusesAWrongAnswer(String body, String complaint) {
        server.willReturn(200, body);

        assertThatThrownBy(() -> provider.answer("Login is broken.", TWO_QUESTIONS))
                .isInstanceOf(UnansweredQuestionsException.class)
                .hasMessageContaining(complaint)
                .hasMessageNotContaining("secret");
        assertThat(server.requests).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 429, 500, 529})
    @DisplayName("A status that may pass is tried again")
    void retriesWhatMayPass(int status) {
        server.willReturn(status, "{}");
        server.willReturn(status, "{}");
        server.willReturn(200, GOOD);

        var answers = provider.answer("Login is broken.", TWO_QUESTIONS);

        assertThat(answers.probabilities()).containsEntry("#7", 0.0);
        assertThat(answers.retries()).isEqualTo(2);
        assertThat(answers.latency()).as("20 ms, then 40 ms").isGreaterThanOrEqualTo(Duration.ofMillis(60));
        assertThat(server.requests.get(2).body())
                .isEqualTo(server.requests.get(0).body());
    }

    @Test
    @DisplayName("Two retries, then an exception with the status, the kind of error and the request id")
    void givesUp() {
        for (var i = 0; i < 5; i++) {
            server.willReturn(
                    529,
                    "{\"detail\": {\"error_type\": \"overloaded_error\", \"message\": \"secret\"}}",
                    Map.of("x-typesafe-request-id", "req_123"));
        }

        assertThatThrownBy(() -> provider.answer("Login is broken.", TWO_QUESTIONS))
                .isInstanceOf(UnansweredQuestionsException.class)
                .hasMessageContainingAll("529", "overloaded_error", "req_123", "3 attempts")
                .satisfies(JevQuestionProviderTest::keepsSecrets);
        assertThat(server.requests).hasSize(3);
    }

    @ParameterizedTest
    @ValueSource(ints = {302, 400, 401, 413, 415, 422})
    @DisplayName("A status that will not pass fails at once, repeating neither the key nor the body")
    void doesNotRetryWhatWillNotPass(int status) {
        server.willReturn(status, "{\"detail\": \"secret " + KEY + "\"}", Map.of("x-typesafe-request-id", "secret id"));

        assertThatThrownBy(() -> provider.answer("Login is broken.", TWO_QUESTIONS))
                .isInstanceOf(UnansweredQuestionsException.class)
                .hasMessageContaining(String.valueOf(status))
                .satisfies(JevQuestionProviderTest::keepsSecrets);
        assertThat(server.requests).hasSize(1);
    }

    @Test
    @DisplayName("When Jev says how long to wait, that is how long it waits")
    void waitsAsLongAsItIsTold() {
        server.willReturn(429, "{}", Map.of("Retry-After", "1"));
        server.willReturn(200, GOOD);

        assertThat(provider.answer("Login is broken.", TWO_QUESTIONS).latency())
                .isGreaterThanOrEqualTo(Duration.ofSeconds(1));
    }

    @Test
    @DisplayName("Told to wait for minutes, it fails now")
    void doesNotWaitForMinutes() {
        server.willReturn(429, "{}", Map.of("Retry-After", "120"));

        assertThatThrownBy(() -> provider.answer("Login is broken.", TWO_QUESTIONS))
                .isInstanceOf(UnansweredQuestionsException.class);
        assertThat(server.requests).hasSize(1);
    }

    @Test
    @DisplayName("A response that never starts, or stops halfway, is cut off and tried again")
    void timesOut() {
        server.willReturn(200, GOOD);
        server.delay = Duration.ofSeconds(5);
        assertThatThrownBy(() -> provider.answer("Login is broken.", TWO_QUESTIONS))
                .isInstanceOf(UnansweredQuestionsException.class)
                .hasMessageContaining("3 attempts");

        server.delay = Duration.ZERO;
        server.bodyDelay = Duration.ofSeconds(5);
        assertThatThrownBy(() -> provider.answer("Login is broken.", TWO_QUESTIONS))
                .isInstanceOf(UnansweredQuestionsException.class)
                .hasMessageContaining("3 attempts");
        assertThat(server.requests).hasSize(6);
    }

    @Test
    @DisplayName("Nobody listening is a clear failure, and health says so instead of throwing")
    void reportsAnUnreachableServer() {
        server.close();

        assertThatThrownBy(() -> provider.answer("Login is broken.", TWO_QUESTIONS))
                .isInstanceOf(UnansweredQuestionsException.class)
                .hasMessageContaining("jev could not be asked, in 3 attempts: no response, ConnectException")
                .satisfies(JevQuestionProviderTest::keepsSecrets);
        assertThat(provider.checkHealth().up()).isFalse();
    }

    @Test
    @DisplayName("Interrupted, it stops asking and leaves the thread interrupted")
    void stopsWhenInterrupted() {
        Thread.currentThread().interrupt();

        assertThatThrownBy(() -> provider.answer("Login is broken.", TWO_QUESTIONS))
                .isInstanceOf(UnansweredQuestionsException.class)
                .hasMessageContaining("interrupted");
        assertThat(Thread.interrupted()).isTrue();
        assertThat(server.requests).hasSizeLessThan(2);
    }

    @Test
    @DisplayName("Tokens and a model Jev did not report stay unknown")
    void unknownUsage() {
        server.willReturn(200, "{\"answers\": {\"a\": {\"noul\": 1}}}");

        var answers = provider.answer("Login is broken.", Map.of("a", "It is late."));

        assertThat(answers.inputTokens()).isNull();
        assertThat(answers.outputTokens()).isNull();
        assertThat(answers.answeredBy().model()).isEqualTo("unreported");
    }

    @Test
    @DisplayName("No questions is a mistake in the caller, not an empty answer")
    void refusesNoQuestions() {
        assertThatThrownBy(() -> provider.answer("Login is broken.", Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(server.requests).isEmpty();
    }

    @Test
    @DisplayName("A missing text or question is refused, not judged")
    void refusesNulls() {
        var missing = new HashMap<String, String>();
        missing.put("a", null);

        assertThatThrownBy(() -> provider.answer(null, TWO_QUESTIONS)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> provider.answer("Login is broken.", missing)).isInstanceOf(NullPointerException.class);
        assertThat(server.requests).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "sec ret", "secret\nsecret", "secrét"})
    @DisplayName("A missing or mangled key stops it starting, and is not repeated")
    void refusesABadKey(String key) {
        assertThatThrownBy(() -> jev(key))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TYPESAFE_API_KEY")
                .hasMessageNotContainingAny("sec", "ret");
    }

    private static void keepsSecrets(Throwable thrown) {
        assertThat(Throwables.getStackTrace(thrown)).doesNotContain("secret", KEY);
    }
}

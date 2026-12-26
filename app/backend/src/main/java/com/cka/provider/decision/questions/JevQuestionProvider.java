package com.cka.provider.decision.questions;

import com.cka.core.Provenance;
import com.cka.provider.llm.ModelCalls;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.core.env.PropertyResolver;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/**
 * Yes/no questions put to Jev, over TypeSafe's HTTP API because they publish no Java SDK. The
 * questions go in as few requests as Jev's limit allows: TypeSafe says each is judged on its own.
 *
 * <p>The statuses that are retried, and how many times, follow their {@code typesafe-sdk-python}.
 * The waits do not: a {@code Retry-After} that is unreadable or too long ends the call. A wrong
 * answer is never retried, because Jev holds no conversation and there is nobody to correct.
 */
class JevQuestionProvider implements QuestionProvider {

    private static final int MAX_RETRIES = 2;

    /** Told to wait for longer than this, it is better to fail than to hold up the pipeline. */
    private static final Duration LONGEST_WAIT = Duration.ofSeconds(30);

    /**
     * Jev refuses a request of more than 64,000 tokens. English takes about 4 bytes a token, and this is
     * right for 2, because ticket numbers and other languages take fewer.
     */
    static final int MOST_BYTES = 120_000;

    private static final JsonMapper JSON = new JsonMapper();

    private final RestClient http;
    private final String model;
    private final Duration firstWait;

    JevQuestionProvider(PropertyResolver settings) {
        this(
                settings.getRequiredProperty("cka.jev.url"),
                settings.getProperty("cka.jev.api-key", ""),
                settings.getRequiredProperty("cka.jev.model"),
                Duration.ofSeconds(settings.getRequiredProperty("cka.jev.timeout-seconds", Long.class)),
                Duration.ofMillis(500));
    }

    JevQuestionProvider(String url, String apiKey, String model, Duration timeout, Duration firstWait) {
        // Checked here because the JDK's own complaint about a bad header quotes the whole value.
        if (!apiKey.matches("[!-~]+")) {
            throw new IllegalStateException("CKA_PROVIDER_DECISION=jev needs a key, and it is missing or has a "
                    + "character in it that no key has. Run app/setup.sh, or set TYPESAFE_API_KEY.");
        }
        var requests = new JdkClientHttpRequestFactory();
        requests.setReadTimeout(timeout);
        this.http = RestClient.builder()
                .baseUrl(url)
                .requestFactory(requests)
                .defaultHeaders(headers -> headers.setBearerAuth(apiKey))
                .build();
        this.model = model;
        this.firstWait = firstWait;
    }

    /** Jev takes 32,000 tokens for one and the text together. This is right for 2 bytes a token and 10,000 of text. */
    @Override
    public int longestQuestion() {
        return 50_000;
    }

    @Override
    public Answers answer(String state, Map<String, String> questions) {
        if (questions.isEmpty()) {
            throw new IllegalArgumentException("at least one question is needed");
        }
        Answers answers = null;
        var text = JSON.writeValueAsBytes(state).length;
        var ids = new ArrayList<String>();
        var bytes = text;
        for (var question : questions.entrySet()) {
            // 50 for what goes around it.
            var size = JSON.writeValueAsBytes(question.getValue()).length + 50;
            if (!ids.isEmpty() && bytes + size > MOST_BYTES) {
                answers = both(answers, ask(state, ids, questions));
                ids.clear();
                bytes = text;
            }
            ids.add(question.getKey());
            bytes += size;
        }
        return both(answers, ask(state, ids, questions));
    }

    private static Answers both(Answers first, Answers second) {
        if (first == null) {
            return second;
        }
        var probabilities = new HashMap<>(first.probabilities());
        probabilities.putAll(second.probabilities());
        return new Answers(
                probabilities,
                second.answeredBy(),
                LlmQuestionProvider.plus(first.inputTokens(), second.inputTokens()),
                LlmQuestionProvider.plus(first.outputTokens(), second.outputTokens()),
                first.latency().plus(second.latency()),
                first.retries() + second.retries());
    }

    /** One request, and its retries. */
    private Answers ask(String state, List<String> ids, Map<String, String> questions) {
        var startedAt = System.nanoTime();
        var keyed = new LinkedHashMap<String, Map<String, String>>();
        ids.forEach(
                id -> keyed.put("q" + (keyed.size() + 1), Map.of("type", "noul", "instructions", questions.get(id))));
        // Bytes and not a String, because at DEBUG Spring logs a String, and this one holds the meeting.
        var request = JSON.writeValueAsBytes(Map.of("model", model, "state", state, "questions", keyed));

        for (var retries = 0; ; retries++) {
            var sentAt = System.nanoTime();
            var reply = send(request);
            var body = reply.status() == 200 ? StrictAnswers.parse(reply.body()) : MissingNode.getInstance();
            var inputTokens = count(body.at("/usage/input_tokens"));
            var outputTokens = count(body.at("/usage/output_tokens"));
            ModelCalls.record(
                    "jev",
                    reply.kindOfError(),
                    Duration.ofNanos(System.nanoTime() - sentAt),
                    inputTokens,
                    outputTokens);
            if (reply.status() == 200) {
                return Answers.builder()
                        .probabilities(probabilities(body.path("answers"), ids, keyed.keySet()))
                        .answeredBy(new Provenance("jev", body.path("model").asString("unreported")))
                        .inputTokens(inputTokens)
                        .outputTokens(outputTokens)
                        .latency(Duration.ofNanos(System.nanoTime() - startedAt))
                        .retries(retries)
                        .build();
            }
            var wait = reply.retryAfter(firstWait.multipliedBy(1L << retries));
            if (!reply.mayPass() || retries == MAX_RETRIES || wait.compareTo(LONGEST_WAIT) > 0) {
                throw new UnansweredQuestionsException(
                        "jev could not be asked, in %d attempts: %s".formatted(retries + 1, reply.problem()));
            }
            pause(wait);
        }
    }

    private Reply send(byte[] request) {
        try {
            return http.post()
                    .uri("/v1/systemone")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .exchange((sent, response) -> new Reply(
                            response.getStatusCode().value(),
                            new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8),
                            response.getHeaders()));
        } catch (ResourceAccessException e) {
            return new Reply(0, e.getCause().getClass().getSimpleName(), HttpHeaders.EMPTY);
        }
    }

    private static Map<String, Double> probabilities(JsonNode answers, List<String> ids, Set<String> keys) {
        var numbers = JSON.createObjectNode();
        answers.forEachEntry((key, answer) -> numbers.set(key, answer.path("noul")));
        var problems = StrictAnswers.problemsWith(answers.isObject() ? numbers : answers, keys);
        if (!problems.isEmpty()) {
            throw new UnansweredQuestionsException("jev gave no usable answer: " + problems);
        }
        var probabilities = new HashMap<String, Double>();
        for (var id : ids) {
            probabilities.put(id, numbers.get("q" + (probabilities.size() + 1)).asDouble());
        }
        return probabilities;
    }

    private static Integer count(JsonNode tokens) {
        return tokens.isInt() ? tokens.asInt() : null;
    }

    private static void pause(Duration wait) {
        try {
            Thread.sleep(wait);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UnansweredQuestionsException("interrupted while waiting to ask jev again");
        }
    }

    /** Status 0 is a connection that failed or ran out of time, and the body then names the error. */
    private record Reply(int status, String body, HttpHeaders headers) {

        boolean mayPass() {
            return status == 0 || status == 408 || status == 429 || status >= 500;
        }

        Duration retryAfter(Duration otherwise) {
            var seconds = headers.getFirst("Retry-After");
            if (seconds == null) {
                return otherwise;
            }
            // A date, or anything else unreadable, counts as too long: guessing would mean asking too soon.
            return seconds.matches("\\d{1,9}") ? Duration.ofSeconds(Long.parseLong(seconds)) : Duration.ofDays(1);
        }

        /** For a metric's label, so from a short list. */
        String kindOfError() {
            return status == 200 ? ModelCalls.NO_ERROR : status == 0 ? body : "http " + status;
        }

        /** Not the body, which can quote the request: only what looks like a code or an id. */
        String problem() {
            if (status == 0) {
                return "no response, " + body;
            }
            var kind = StrictAnswers.parse(body).at("/detail/error_type").asString("");
            var id = Objects.requireNonNullElse(headers.getFirst("x-typesafe-request-id"), "");
            return "status %d %s (request %s)"
                    .formatted(status, kind.matches("[a-z_]+") ? kind : "", id.matches("[\\w-]+") ? id : "unknown");
        }
    }
}

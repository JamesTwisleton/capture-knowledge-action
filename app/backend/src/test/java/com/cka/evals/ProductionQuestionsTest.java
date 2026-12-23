package com.cka.evals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cka.core.Provenance;
import com.cka.provider.decision.QuestionDecisionProvider;
import com.cka.provider.decision.questions.Answers;
import com.cka.provider.decision.questions.FakeModelServer;
import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Reads keys from a file made here, never from {@code app/.env}. While it runs, this JVM can reach only
 * this computer: the shipped settings name the real Jev, and a broken line must not end up asking it.
 */
@DisplayName("Production's questions, as a contender")
class ProductionQuestionsTest {

    private static final String REPLY = """
            {"model": "jev-1.16.0", "usage": {"input_tokens": 2000000, "output_tokens": 500},
             "answers": {"q1": {"noul": 0.92}, "q2": {"noul": 0.04}, "q3": {"noul": 0.3}}}""";

    private static final Path CODE = Path.of("src/main/java/com/cka/provider/decision");

    private static final ProxySelector USUAL = ProxySelector.getDefault();

    @BeforeAll
    static void onlyThisComputer() {
        ProxySelector.setDefault(new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                if (!uri.getHost().equals("localhost")) {
                    throw new IllegalStateException("A test tried to reach " + uri.getHost());
                }
                return List.of(Proxy.NO_PROXY);
            }

            @Override
            public void connectFailed(URI uri, SocketAddress address, IOException e) {}
        });
    }

    @AfterAll
    static void anywhere() {
        ProxySelector.setDefault(USUAL);
    }

    @TempDir
    Path folder;

    @Test
    @DisplayName("Jev is asked what the pipeline asks, with the key from the file, and its scores come back unchanged")
    void jev() throws IOException {
        try (var server = new FakeModelServer()) {
            server.willReturn(200, REPLY);

            var jev = jevAt(server, "JEV_MODEL=jev-1.16.0");
            var scores = jev.score("Text of a.1", SmallSet.SET.tickets());

            assertThat(jev.version())
                    .isEqualTo("jev-1.16.0-" + ProductionQuestions.wording(CODE, "JevQuestionProvider"));
            assertThat(jev.calibrated()).isTrue();

            assertThat(scores.tickets()).isEqualTo(Map.of("1", 0.92, "2", 0.04));
            assertThat(scores.unlisted()).isEqualTo(0.3);
            assertThat(scores.costInUsd()).as("two million tokens at $0.042").isEqualTo(0.084);
            var request = server.requests.getFirst();
            assertThat(request.headers().getFirst("Authorization")).isEqualTo("Bearer a-key");
            assertThat(request.body().path("state").asString()).isEqualTo("Text of a.1");
            assertThat(request.body()
                            .path("questions")
                            .valueStream()
                            .map(it -> it.path("instructions").asString()))
                    .containsExactlyElementsOf(whatThePipelineAsks());
        }
    }

    @Test
    @DisplayName("The LLM is the one the application would use")
    void llm() throws IOException {
        var env = Files.writeString(folder.resolve(".env"), "LLM_API_KEY=a-key\nLLM_MODEL=claude-sonnet-5\n");
        assertThat(ProductionQuestions.llm(env).version())
                .isEqualTo("claude-sonnet-5-" + ProductionQuestions.wording(CODE, "LlmQuestionProvider"));
    }

    @Test
    @DisplayName("Refuses an answer from another model than the one the report will name")
    void anotherModel() {
        assertThat(answeredBy("claude-sonnet-5-20260630").tickets()).hasSize(2);
        for (var other : List.of("claude-sonnet-5-6", "unreported")) {
            assertThatThrownBy(() -> answeredBy(other)).hasMessageContaining("was answered by " + other);
        }
    }

    @Test
    @DisplayName("Without a file of keys, says what to do")
    void noKeys() {
        assertThatThrownBy(() -> ProductionQuestions.jev(folder.resolve(".env")))
                .hasMessageContaining("copy app/.env.example to app/.env");
    }

    @Test
    @DisplayName("Counts input and output at the model's own prices")
    void cost() {
        assertThat(costOf(1_000_000, 100_000)).isEqualTo(2 + 1);
    }

    @Test
    @DisplayName("A cost the vendor did not report is unknown in the report, not free")
    void unknownCost() throws IOException {
        assertThat(costOf(null, 5)).isNaN();
        assertThat(costOf(5, null)).isNaN();
        var file = folder.resolve("run.json");
        SmallSet.run(answering(null, 5), SmallSet.SET).write(file);
        assertThat(new Report(Run.read(file), SmallSet.SET, SmallSet.KEY).markdown())
                .contains("$NaN per meeting");
    }

    @Test
    @DisplayName("Refuses a model whose price is not known")
    void noPrice() throws IOException {
        try (var server = new FakeModelServer()) {
            assertThatThrownBy(() -> jevAt(server, "JEV_MODEL=jev-9.9.9"))
                    .hasMessageContaining("Add the price of \"jev-9.9.9\"");
        }
    }

    @Test
    @DisplayName("The commands' names start the model they say")
    void names() throws IOException {
        var env = Files.writeString(folder.resolve(".env"), "TYPESAFE_API_KEY=a-key\nLLM_API_KEY=another");
        assertThat(Evals.contenders(env).get("jev").make().version()).startsWith("jev-");
        assertThat(Evals.contenders(env).get("llm").make().version()).startsWith("claude-");
    }

    @Test
    @DisplayName("A changed question, or a changed way of asking it, is a new version")
    void versions() throws IOException {
        var question = folder.resolve("QuestionDecisionProvider.java");
        var asker = Files.createDirectory(folder.resolve("questions")).resolve("Asker.java");
        Files.writeString(question, "Is it?");
        Files.writeString(asker, "Judge.");
        var before = ProductionQuestions.wording(folder, "Asker");
        Files.writeString(question, "Is it so?");
        var reworded = ProductionQuestions.wording(folder, "Asker");
        Files.writeString(asker, "Judge well.");
        assertThat(List.of(before, reworded, ProductionQuestions.wording(folder, "Asker")))
                .doesNotHaveDuplicates();
        assertThat(answering(1, 1).version()).isEqualTo("claude-sonnet-5-wording");
    }

    private ProductionQuestions jevAt(FakeModelServer server, String setting) throws IOException {
        var env = Files.writeString(folder.resolve(".env"), "TYPESAFE_API_KEY=a-key\n" + setting);
        return ProductionQuestions.jev(env, "--cka.jev.url=" + server.url(), "--JEV_MODEL=not-the-one-in-the-file");
    }

    private static List<String> whatThePipelineAsks() {
        var asked = new ArrayList<String>();
        new QuestionDecisionProvider((state, questions) -> {
                    asked.addAll(questions.values());
                    return answers("fake", questions, 0, 0);
                })
                .scoreMentions("Text of a.1", SmallSet.SET.tickets());
        return asked;
    }

    private static double costOf(Integer in, Integer out) {
        return answering(in, out).score("Any", SmallSet.SET.tickets()).costInUsd();
    }

    private static ProductionQuestions answering(Integer in, Integer out) {
        return new ProductionQuestions(
                "LLM",
                "claude-sonnet-5",
                "wording",
                (state, questions) -> answers("claude-sonnet-5", questions, in, out));
    }

    private static Contender.Scores answeredBy(String model) {
        return new ProductionQuestions(
                        "LLM", "claude-sonnet-5", "wording", (state, questions) -> answers(model, questions, 1, 1))
                .score("Any", SmallSet.SET.tickets());
    }

    private static Answers answers(String model, Map<String, String> questions, Integer in, Integer out) {
        return Answers.builder()
                .probabilities(questions.keySet().stream().collect(Collectors.toMap(id -> id, id -> 0.5)))
                .answeredBy(new Provenance("fake", model))
                .inputTokens(in)
                .outputTokens(out)
                .latency(Duration.ZERO)
                .build();
    }
}

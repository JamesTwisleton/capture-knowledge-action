package com.cka.load;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.cka.CaptureKnowledgeActionApplication;
import com.cka.core.CapturedContent;
import com.cka.pipeline.FailedSteps;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderHealth;
import com.cka.provider.capture.ContentListener;
import com.cka.provider.eventbus.FailedEvent;
import com.cka.provider.llm.ChatModels;
import com.cka.provider.workitem.FakeGitHub;
import com.cka.testsupport.Browser;
import com.cka.testsupport.NoTestConfiguration;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.InternalServerException;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * The whole of CKA under load, with a real broker, database and vault, and stand-ins for what costs money: Claude, Jev
 * and GitHub. {@code CKA_LOAD=full} runs the sizes that docs/load-test.md reports. Without it the same tests run small,
 * except the 3-hour meeting, and assert what comes out but never how fast, which on a shared machine would fail by
 * chance.
 */
@Testcontainers
@DisplayName("CKA under load")
class LoadTest {

    private static final boolean FULL = "full".equals(System.getenv("CKA_LOAD"));
    /** A guess: nobody has timed Jev with requests of this size. */
    private static final Duration JEV_DELAY = Duration.ofMillis(700);

    @Container
    static final RabbitMQContainer BROKER = new RabbitMQContainer("rabbitmq:4.4-management-alpine");

    @TempDir
    Path data;

    private final StandInClaude claude = new StandInClaude();
    private StandInJev jev;
    private FakeGitHub github;
    private volatile Consumer<CapturedContent> capture;
    private ConfigurableApplicationContext cka;

    @BeforeEach
    void standIns() throws IOException {
        say(
                "This machine: %s, %d processors, load average %.1f",
                System.getProperty("os.arch"),
                Runtime.getRuntime().availableProcessors(),
                ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage());
        jev = new StandInJev();
        github = new FakeGitHub(100);
    }

    @AfterEach
    void stop() throws Exception {
        jev.close();
        github.close();
        if (cka != null) {
            cka.close();
        }
        BROKER.execInContainer("rabbitmqctl", "stop_app");
        BROKER.execInContainer("rabbitmqctl", "reset");
        BROKER.execInContainer("rabbitmqctl", "start_app");
    }

    @Test
    @DisplayName("Many ordinary meetings at once: all finish, with one comment each")
    void manyMeetings() {
        var meetings = FULL ? 3000 : 20;
        tickets(50);
        cka = start("jev");

        var memory = usedMemory();
        var began = System.nanoTime();
        IntStream.range(0, meetings).forEach(n -> capture.accept(meeting("Meeting " + n, 40, n % 50 + 1)));
        awaitJudged(meetings / 10);
        var firstTenth = since(began);
        awaitJudged(meetings - meetings / 10);
        var beforeLast = System.nanoTime();
        awaitJudged(meetings);
        var lastTenth = since(beforeLast);

        assertThat(github.comments.values())
                .hasSize(Math.min(meetings, 50))
                .allSatisfy(onTicket -> assertThat(onTicket).hasSize(Math.max(1, meetings / 50)));
        assertThat(cka.getBean(FailedSteps.class).open()).isEmpty();
        say("%d meetings of 40 minutes, 50 tickets, instant models: %s in all", meetings, since(began));
        say("  first tenth %s, last tenth %s", firstTenth, lastTenth);
        for (var step : new String[] {"summarise", "knowledge", "action", "audit", "triage"}) {
            var timer = cka.getBean(MeterRegistry.class)
                    .get("cka.step")
                    .tags("step", step, "error", "none")
                    .timer();
            say("  %s: %.0f ms on average, %.0f ms at worst", step, timer.mean(ms), timer.max(ms));
        }
        say("  memory after a collection: %d MB before, %d MB after", memory, usedMemory());
        say("  database %d kB, vault %d kB", size(data.resolve("cka.db")) / 1024, size(data.resolve("vault")) / 1024);
    }

    @Test
    @DisplayName("A 3-hour meeting is judged against 500 open tickets and 3,000 closed ones")
    void aLongMeetingAndManyTickets() {
        tickets(500);
        IntStream.rangeClosed(501, 3500)
                .forEach(number -> github.addIssue(
                        number, "Something about subject " + number + " that was dealt with", "", true));
        jev.delay = FULL ? JEV_DELAY : Duration.ZERO;
        cka = start("jev");
        var began = System.nanoTime();

        capture.accept(meeting("All day planning", 180, 499));
        awaitJudged(1);

        assertThat(github.comments.get("499")).hasSize(1);
        assertOneUnknownTicket();
        say(
                "A 3-hour meeting, 500 tickets and 3,000 closed, Jev at %s a request: %s, %d requests, %d kB each, %d MB in all",
                jev.delay,
                since(began),
                jev.requests.get(),
                jev.bytes.get() / jev.requests.get() / 1024,
                jev.bytes.get() / 1024 / 1024);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "CKA_LOAD", matches = "full")
    @DisplayName("The same meeting judged by Claude takes one call for every 50 tickets and each passage")
    void aLongMeetingJudgedByClaude() {
        tickets(500);
        cka = start("langchain4j");
        var began = System.nanoTime();

        capture.accept(meeting("All day planning", 180, 499));
        awaitJudged(1);

        assertThat(github.comments.get("499")).hasSize(1);
        assertOneUnknownTicket();
        say(
                "The same, judged by Claude answering at once: %s, %d calls one after another, %d kB each",
                since(began), claude.questions.get(), claude.characters.get() / claude.questions.get() / 1024);
    }

    @Test
    @DisplayName("While Claude is failing, every meeting is kept with its reason and none is lost")
    void aRefusingModel() {
        var meetings = FULL ? 100 : 5;
        tickets(50);
        cka = start("jev");
        claude.failing = true;
        IntStream.range(0, meetings).forEach(n -> capture.accept(meeting("Meeting " + n, 40, n % 50 + 1)));
        var steps = cka.getBean(FailedSteps.class);
        var began = System.nanoTime();
        await().atMost(Duration.ofMinutes(5)).until(() -> steps.open().size() == meetings);
        say("Claude failing: %d meetings set aside in %s", meetings, since(began));

        claude.failing = false;
        steps.open().forEach(step -> steps.retry(step.id(), "Sam"));
        awaitJudged(meetings);

        assertThat(comments()).isEqualTo(meetings);
        await().untilAsserted(() -> assertThat(steps.open()).isEmpty());
    }

    @Test
    @DisplayName("While the models take their time, new meetings wait their turn and the page still answers")
    void aSlowModel() {
        var meetings = FULL ? 20 : 3;
        tickets(50);
        cka = start("jev");
        claude.delay = Duration.ofSeconds(FULL ? 10 : 1);
        jev.delay = FULL ? JEV_DELAY : Duration.ZERO;
        var began = System.nanoTime();
        IntStream.range(0, meetings).forEach(n -> capture.accept(meeting("Meeting " + n, 40, n % 50 + 1)));

        var page = signedIn();
        assertThat(page.get("/api/meetings").statusCode()).isEqualTo(200);
        assertThat(comments()).as("meetings done while the page answered").isLessThan(meetings);
        awaitJudged(meetings);

        say(
                "Claude at %s an answer and Jev at %s: %d meetings of 40 minutes, 50 tickets, in %s, %d requests to Jev",
                claude.delay, jev.delay, meetings, since(began), jev.requests.get());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "CKA_LOAD", matches = "full")
    @DisplayName("A year of history: how long the page, a start and a search take")
    void aYearOfHistory() throws Exception {
        tickets(50);
        cka = start("jev");
        IntStream.range(0, 20).forEach(n -> capture.accept(meeting("Meeting " + n, 40, n % 50 + 1)));
        awaitJudged(20);
        var db = cka.getBean(JdbcTemplate.class);
        await().until(() -> db.queryForObject("SELECT count(*) FROM audit_entry", Integer.class) >= 80);
        measureHistory("20 meetings");

        multiply(db, 260);

        measureHistory("5,220 meetings");
        say(
                "  proposals nobody has decided: %d, unmatched mentions: %d",
                db.queryForObject("SELECT count(*) FROM action WHERE state = 'PENDING'", Integer.class),
                db.queryForObject("SELECT count(*) FROM unmatched_mention", Integer.class));
        cka.close();
        var began = System.nanoTime();
        cka = start("jev");
        say("  start with that history: %s", since(began));
        jev.requests.set(0);
        began = System.nanoTime();
        capture.accept(meeting("One more", 40, 1));
        await().until(() -> comments() == 21);
        say("  one more meeting: %s", since(began));
    }

    /** Every working day of a year like the one there is, by copying its rows with new identifiers and dates. */
    private void multiply(JdbcTemplate db, int days) throws IOException {
        var notes = Files.list(data.resolve("vault")).toList();
        for (var n = 1; n <= days; n++) {
            var day = n;
            var id = "'%08x' || substr(chain_id, 9)".formatted(day);
            var ago = day * 86_400_000L * 7 / 5;
            for (var table : new String[] {"audit_entry", "meeting", "action", "unmatched_mention"}) {
                var columns = db.queryForList("SELECT name FROM pragma_table_info(?)", String.class, table).stream()
                        .filter(column -> !column.equals("id"))
                        .toList();
                var values = columns.stream()
                        .map(column -> switch (column) {
                            case "chain_id" -> id;
                            case "title", "source_id" -> column + " || ' day " + day + "'";
                            case "page_id" -> "'%08x' || substr(page_id, 9)".formatted(day);
                            case "recorded_at", "created_at", "decided_at", "found_at" -> column + " - " + ago;
                            default -> column;
                        })
                        .collect(Collectors.joining(", "));

                db.update("INSERT INTO %s (%s) SELECT %s FROM %s WHERE chain_id NOT LIKE '0000%%'"
                        .formatted(table, String.join(", ", columns), values, table));
            }
            for (var note : notes) {
                Files.writeString(
                        Path.of(note.toString().replace(".md", " day " + day + ".md")),
                        Files.readString(note)
                                .replaceFirst("(?m)^(cka-id: \"?)[0-9a-f]{8}", "$1" + "%08x".formatted(day)));
            }
        }
    }

    private void measureHistory(String how) {
        say("With %s, database %d MB:", how, size(data.resolve("cka.db")) / 1024 / 1024);
        var page = signedIn();
        for (var path : new String[] {
            "/api/meetings?limit=50",
            "/api/actions?limit=100",
            "/api/actions?state=PENDING",
            "/api/unmatched-mentions",
            "/api/trust",
            "/api/suggestions",
            "/api/failed-steps",
            "/api/captures/unstored",
            "/api/status"
        }) {
            say(
                    "  %s: %s",
                    path, typical(() -> {
                        var answer = page.get(path);
                        assertThat(answer.statusCode()).as(path).isEqualTo(200);
                    }));
        }
        var db = cka.getBean(JdbcTemplate.class);
        var newest = db.queryForObject("SELECT chain_id FROM meeting ORDER BY chain_id DESC LIMIT 1", String.class);
        say(
                "  opening a note: %s",
                typical(() -> assertThat(
                                page.get("/api/meetings/" + newest + "/note").statusCode())
                        .isEqualTo(200)));
        var knowledge = cka.getBean(PipelineProviders.class).current("default").knowledge();
        var pages = Set.copyOf(db.queryForList("SELECT page_id FROM meeting", String.class));
        say(
                "  looking for all %d notes, in case one was deleted: %s",
                pages.size(),
                typical(() -> assertThat(knowledge.deleted("default", pages)).isEmpty()));
    }

    /** The middle one of 11, after a few to warm up. */
    private static String typical(Runnable work) {
        IntStream.range(0, 5).forEach(_ -> work.run());
        return "%d ms"
                .formatted(IntStream.range(0, 11)
                                .mapToLong(_ -> {
                                    var began = System.nanoTime();
                                    work.run();
                                    return System.nanoTime() - began;
                                })
                                .sorted()
                                .skip(5)
                                .findFirst()
                                .orElseThrow()
                        / 1_000_000);
    }

    /** Only the ticket that nobody has: a listed one taken for it would be a second. */
    private void assertOneUnknownTicket() {
        var db = cka.getBean(JdbcTemplate.class);
        await().untilAsserted(() -> assertThat(db.queryForList("SELECT excerpt FROM unmatched_mention", String.class))
                .singleElement()
                .asString()
                .contains("#99999"));
    }

    private static final TimeUnit ms = TimeUnit.MILLISECONDS;

    private void awaitJudged(int meetings) {
        await().atMost(FULL ? Duration.ofMinutes(30) : Duration.ofMinutes(3))
                .pollInterval(Duration.ofMillis(20))
                .until(() -> comments() >= meetings
                        || cka.getBean(FailedSteps.class).open().stream()
                                .anyMatch(step -> step.state() == FailedEvent.State.FAILED));
        assertThat(comments())
                .as("judged; %s", cka.getBean(FailedSteps.class).open())
                .isGreaterThanOrEqualTo(meetings);
    }

    /** Each meeting mentions one ticket, so there is one comment for each meeting judged. */
    private int comments() {
        synchronized (github.comments) {
            return github.comments.values().stream()
                    .mapToInt(java.util.List::size)
                    .sum();
        }
    }

    private void tickets(int howMany) {
        var description = "People see an error when they do this twice, and nobody knows why. ".repeat(5);
        IntStream.rangeClosed(1, howMany)
                .forEach(number -> github.addIssue(
                        number,
                        "Something about subject " + number + " does not work as it should",
                        description,
                        false));
    }

    /** About 150 words a minute, in turns of 40 words, one ticket named halfway, and one nobody has. */
    private static CapturedContent meeting(String title, int minutes, int ticket) {
        var turns = minutes * 150 / 40;
        var said = "and so we looked at the plan again because the numbers from last week did not match what "
                + "the team had expected to see. We agreed to keep going, and to ask the others what they think.";
        return CapturedContent.builder()
                .sourceUri("memory://" + title)
                .title(title)
                .contentType("General")
                .transcript(IntStream.range(0, turns)
                        .mapToObj(turn -> (turn % 2 == 0 ? "Tom: " : "Ana: ")
                                + (turn == turns / 2 ? "What about #" + ticket + " then? " : "")
                                + (turn == turns / 4 ? "Is #99999 the same thing? " : "")
                                + said)
                        .collect(Collectors.joining("\n")))
                .build();
    }

    private Browser signedIn() {
        return new Browser(Integer.parseInt(cka.getEnvironment().getProperty("local.server.port")))
                .signInAsLocal("made-up-for-this-test");
    }

    private ConfigurableApplicationContext start(String judge) {
        return new SpringApplicationBuilder(CaptureKnowledgeActionApplication.class)
                .initializers((GenericApplicationContext context) -> {
                    context.getBeanFactory().registerSingleton("noTests", new NoTestConfiguration());
                    context.registerBean(ContentListener.class, Listener::new);
                    context.registerBean(
                            "standInClaude", ChatModels.class, () -> _ -> claude, bean -> bean.setPrimary(true));
                })
                .run(
                        "--server.port=0",
                        "--spring.datasource.url=jdbc:sqlite:" + data.resolve("cka.db"),
                        "--spring.rabbitmq.host=" + BROKER.getHost(),
                        "--spring.rabbitmq.port=" + BROKER.getAmqpPort(),
                        "--spring.rabbitmq.username=" + BROKER.getAdminUsername(),
                        "--spring.rabbitmq.password=" + BROKER.getAdminPassword(),
                        "--cka.vault.path=" + data.resolve("vault"),
                        "--cka.access.local-password=made-up-for-this-test",
                        "--cka.api.allowed-origin=" + Browser.FRONT_END,
                        "--cka.provider.capture=none",
                        "--cka.provider.llm=langchain4j",
                        "--cka.provider.decision=" + judge,
                        "--cka.jev.url=" + jev.url(),
                        "--cka.jev.api-key=not-a-real-key",
                        "--cka.provider.workitem=github",
                        "--cka.workitem.github.api-url=" + github.url(),
                        "--cka.workitem.github.repository=acme/shop",
                        "--cka.workitem.github.token=not-a-real-token");
    }

    private static void say(String line, Object... values) {
        var said = line.formatted(values);
        System.out.println("LOAD " + said);
        try {
            Files.writeString(
                    Path.of("target", "load.txt"), said + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String since(long began) {
        return String.format(Locale.ROOT, "%.1f s", (System.nanoTime() - began) / 1e9);
    }

    private static long usedMemory() {
        System.gc();
        return (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1024 / 1024;
    }

    private static long size(Path path) {
        try (var files = Files.walk(path)) {
            return files.mapToLong(file -> file.toFile().length()).sum();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private class Listener implements ContentListener {
        @Override
        public void listen(Consumer<CapturedContent> onContent) {
            capture = onContent;
        }

        @Override
        public ProviderHealth checkHealth() {
            return ProviderHealth.up("test");
        }
    }

    /** Claude, as LangChain4j shows it. The real client's own waiting and repeating is not measured. */
    private static class StandInClaude implements ChatModel {

        private static final JsonMapper JSON = new JsonMapper();

        final AtomicInteger questions = new AtomicInteger();
        final AtomicLong characters = new AtomicLong();
        volatile Duration delay = Duration.ZERO;
        volatile boolean failing;

        /** Questions come with a schema for their answers, and a transcript to summarise does not. */
        private String answer(ChatRequest request) {
            if (request.responseFormat() == null) {
                return "The team agreed to keep going. ".repeat(60);
            }
            var asked = ((UserMessage) request.messages().getLast()).singleText();
            questions.incrementAndGet();
            characters.addAndGet(asked.length());
            var parts = asked.split("</?document>|</?questions>");
            var answers = new TreeMap<String, Double>();
            JSON.readTree(parts[3])
                    .properties()
                    .forEach(question -> answers.put(
                            question.getKey(),
                            StandInJev.score(parts[1], question.getValue().asString())));
            return JSON.writeValueAsString(answers);
        }

        @Override
        public ChatResponse doChat(ChatRequest request) {
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (failing) {
                throw new InternalServerException("overloaded");
            }
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from(answer(request)))
                    .modelName("stand-in")
                    .tokenUsage(new TokenUsage(10_000, 500))
                    .finishReason(FinishReason.STOP)
                    .build();
        }

        @Override
        public ModelProvider provider() {
            return ModelProvider.ANTHROPIC;
        }
    }
}

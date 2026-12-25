package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import com.cka.core.AuditEntry;
import com.cka.core.AuditStep;
import com.cka.core.CapturedContent;
import com.cka.core.ChainId;
import com.cka.core.Decider;
import com.cka.core.Knowledge;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.core.event.ContentCaptured;
import com.cka.core.event.ContentSummarised;
import com.cka.core.event.KnowledgeStored;
import com.cka.core.event.PipelineEvent;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.decision.DecisionFailedException;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.decision.questions.OtherQuestionProvider.Other;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.eventbus.FailedEvent.State;
import com.cka.provider.eventbus.FailedEvents;
import com.cka.testsupport.InMemoryEventBus;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.json.JsonMapper;

/** A person's clicks on steps that failed, on a real database. {@code PipelineRestartTest} has the real broker. */
@SpringBootTest(properties = "cka.provider.eventbus=none")
@DisplayName("A failed step is retried, switched or dismissed once, and nothing about it is lost (T17)")
class FailedStepsTest {

    private static final JsonMapper JSON = new JsonMapper();
    private static final Instant NOW = Instant.parse("2026-12-22T10:06:10Z");

    @Autowired
    private JdbcOperations jdbc;

    @Autowired
    private AuditStore entries;

    @Autowired
    private TransactionOperations transaction;

    private final UUID chain = ChainId.next();
    /** What each step was given, by the step's name. */
    private final List<String> done = new ArrayList<>();
    /** Retries wait here until the test runs them. */
    private final ConcurrentLinkedQueue<Runnable> waiting = new ConcurrentLinkedQueue<>();

    private RuntimeException failure;

    @Autowired
    private FailedSteps configured;

    private InMemoryEventBus bus;
    private FailedEvents failed;
    private FailedSteps steps;

    private static Path database;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) throws IOException {
        database = Files.createTempDirectory("cka-failed-steps-test").resolve("cka.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
    }

    @BeforeEach
    void nothingHasFailed() {
        List.of("failed_event", "meeting", "audit_entry", "sqlite_sequence")
                .forEach(table -> jdbc.update("DELETE FROM " + table));
        failed = new FailedEvents(jdbc, Clock.fixed(NOW, ZoneOffset.UTC));
        steps = service(entries);
    }

    /** As a start of CKA builds it. */
    private FailedSteps service(AuditStore store) {
        var service = new FailedSteps(
                "default", failed, store, new AuditTrail(store, null, Clock.systemUTC()), transaction, waiting::add);
        bus = new InMemoryEventBus();
        var remembered = service.remembering(bus);
        remembered.subscribe("summarise", ContentCaptured.class, _ -> step("summarise"));
        remembered.subscribe("knowledge", ContentSummarised.class, _ -> step("knowledge"));
        remembered.subscribe("action", KnowledgeStored.class, _ -> step("action"));
        service.useInstead(new Other("jev", null, null));
        service.judgeWith((_, _) -> step("jev"));
        service.failInterrupted();
        return service;
    }

    private void step(String name) {
        done.add(name);
        if (failure != null) {
            throw failure;
        }
    }

    @Test
    @DisplayName("Of two clicks at once one runs the step, and the chain names who did it")
    void aRaceHasOneWinner() throws Exception {
        fails("knowledge", summarised(), new IllegalStateException("The disk is full"));
        var together = new CyclicBarrier(2);
        try (var people = Executors.newFixedThreadPool(2)) {
            var clicks = new ArrayList<Future<FailedStep>>();
            for (var person : List.of("Sam", "Priya")) {
                clicks.add(people.submit(() -> {
                    together.await();
                    return steps.retry(1, person);
                }));
            }
            for (var click : clicks) {
                assertThat(click.get().state()).isEqualTo(State.RETRYING);
            }
        }
        assertThat(steps.open()).extracting(FailedStep::state).containsExactly(State.RETRYING);

        runRetries();

        assertThat(done).containsExactly("knowledge");
        assertThat(steps.open()).isEmpty();
        assertThat(chain()).singleElement().satisfies(entry -> {
            assertThat(entry.step()).isEqualTo(AuditStep.STEP_RETRIED);
            assertThat(entry.detail()).isEqualTo("Retried writing the note");
            assertThat(entry.decider().name()).isIn("Sam", "Priya");
        });
        assertThat(copiesOfTheMeeting()).as("kept after it worked").isZero();
        assertThat(steps.retry(1, "Sam").state()).as("a late click").isEqualTo(State.DONE);
        assertThat(waiting).isEmpty();
    }

    @Test
    @DisplayName("One that fails again shows the new reason, and can be tried again")
    void aRetryCanFailAgain() {
        fails("summarise", captured(), new IllegalStateException("The LLM is down"));
        failure = new IllegalStateException("The key was revoked");

        steps.retry(1, "Sam");
        runRetries();

        assertThat(steps.open())
                .extracting(FailedStep::state, FailedStep::error)
                .containsExactly(tuple(State.FAILED, "The key was revoked"));
        failure = null;
        steps.retry(1, "Sam");
        runRetries();
        assertThat(steps.open()).isEmpty();
        assertThat(done).containsExactly("summarise", "summarise");
    }

    @Test
    @DisplayName("A summary that could not be handed on is handed on, however often that fails, and never made again")
    void whatWasMadeIsOnlyHandedOn() {
        var made = summarised();
        var down = mock(EventBus.class);
        doThrow(new IllegalStateException("The broker is down")).when(down).publish(any());
        fails("summarise", captured(), thrownBy(() -> EventBus.handOver(down, made)));
        steps.remembering(down);
        steps.retry(1, "Sam");
        runRetries();
        assertThat(steps.open()).extracting(FailedStep::error).containsExactly("The broker is down");

        steps = service(entries);
        steps.retry(1, "Sam");
        // It reached the audit trail the first time, which does not say that it reached everybody.
        entries.record(AuditEntry.builder()
                .pipelineId("default")
                .chainId(chain)
                .step(AuditStep.CONTENT_SUMMARISED)
                .detail("done")
                .recordedAt(NOW)
                .decider(Decider.system())
                .build());
        runRetries();

        assertThat(bus.published()).containsExactly(made);
        assertThat(done)
                .as("the note is written, and the summary not paid for again")
                .containsExactly("knowledge");
        assertThat(steps.open()).isEmpty();
    }

    @Test
    @DisplayName("A step whose result is in the chain already is not done again")
    void aStepThatWasHandedOnIsNotDoneAgain() {
        fails("summarise", captured(), new IllegalStateException("CKA stopped twice before this finished"));
        fails("knowledge", summarised(), new IllegalStateException("CKA stopped twice before this finished"));
        for (var step : List.of(AuditStep.CONTENT_SUMMARISED, AuditStep.KNOWLEDGE_STORED)) {
            entries.record(AuditEntry.builder()
                    .pipelineId("default")
                    .chainId(chain)
                    .step(step)
                    .detail("done")
                    .recordedAt(NOW)
                    .decider(Decider.system())
                    .build());
        }

        steps.retry(1, "Sam");
        steps.retry(2, "Sam");
        runRetries();

        assertThat(done).isEmpty();
        assertThat(steps.open()).isEmpty();
    }

    @Test
    @DisplayName("A retry that CKA stopped during is listed after the restart, and can be tried again")
    void aRestartDuringARetry() {
        fails("action", stored(), new IllegalStateException("GitHub answered 502"));
        steps.retry(1, "Sam");
        waiting.clear(); // the process is gone

        steps = service(entries);

        assertThat(steps.open())
                .extracting(FailedStep::state, FailedStep::error)
                .containsExactly(tuple(State.FAILED, "CKA stopped while trying this again"));
        steps.retry(1, "Sam");
        runRetries();
        assertThat(done).containsExactly("action");
        assertThat(steps.open()).isEmpty();
    }

    @Test
    @DisplayName("A dismissed step stays dismissed when its message arrives again, and the copy of the meeting goes")
    void aDismissedStepStaysDismissed() {
        fails("knowledge", summarised(), new IllegalStateException("The disk is full"));

        assertThat(steps.dismiss(1, "Sam").state()).isEqualTo(State.DISMISSED);
        steps.dismiss(1, "Priya");
        failed.add("knowledge", message("m1", summarised()), new IllegalStateException("The disk is full"));

        assertThat(steps.open()).isEmpty();
        assertThat(steps.retry(1, "Priya").state()).isEqualTo(State.DISMISSED);
        assertThat(waiting).isEmpty();
        assertThat(copiesOfTheMeeting()).isZero();
        assertThat(chain())
                .extracting(
                        AuditEntry::step,
                        AuditEntry::detail,
                        entry -> entry.decider().name())
                .containsExactly(tuple(
                        AuditStep.STEP_DISMISSED,
                        "Gave up writing the note, which had failed: The disk is full",
                        "Sam"));
    }

    @Test
    @DisplayName("Nothing changes unless the chain can say who did it")
    void aClickAndItsEntryAreSavedTogether() {
        fails("knowledge", summarised(), new IllegalStateException("The disk is full"));
        var broken = mock(AuditStore.class);
        doThrow(new IllegalStateException("no space")).when(broken).record(any());
        steps = service(broken);

        assertThatThrownBy(() -> steps.retry(1, "Sam")).hasMessage("no space");
        assertThatThrownBy(() -> steps.dismiss(1, "Sam")).hasMessage("no space");

        assertThat(steps.open()).extracting(FailedStep::state).containsExactly(State.FAILED);
        assertThat(waiting).isEmpty();
        var unaudited = new FailedSteps("default", failed, null, null, transaction, waiting::add);
        unaudited.remembering(bus).subscribe("knowledge", ContentSummarised.class, _ -> step("knowledge"));
        assertRefused(() -> unaudited.retry(1, "Sam"), Refused.Why.NOT_CONFIGURED);
        assertRefused(() -> unaudited.dismiss(1, "Sam"), Refused.Why.NOT_CONFIGURED);
    }

    @Test
    @DisplayName("Another provider is offered where it can help, and otherwise the reason it is not")
    void switchingIsOfferedOnlyWhereItCanWork() {
        fails("action", stored(), new DecisionFailedException("Jev answered 503", null));
        fails("action", stored(), new IllegalStateException("GitHub answered 401"));
        fails("summarise", captured(), new IllegalStateException("The LLM is down"));

        assertThat(steps.open())
                .extracting(FailedStep::step, FailedStep::switchTo, FailedStep::whyNotSwitch)
                .containsExactly(
                        tuple("summarise", null, "CKA has no other provider for this step"),
                        tuple("action", null, "Another decision provider would not help: that is not what failed"),
                        tuple("action", "jev", null));
        assertRefused(() -> steps.switchProvider(2, "Sam"), Refused.Why.CONFLICT);
        assertRefused(() -> steps.switchProvider(3, "Sam"), Refused.Why.CONFLICT);

        steps.switchProvider(1, "Sam");
        runRetries();

        assertThat(done).containsExactly("jev");
        assertThat(chain())
                .extracting(AuditEntry::detail)
                .containsExactly("Retried judging the meeting, with jev instead");

        // The settings change between the click and the judging: the entry above named jev, so jev judges.
        fails("action", stored(), new DecisionFailedException("Jev answered 503", null));
        var jev = mock(DecisionProvider.class);
        var judges = new ArrayList<DecisionProvider>();
        steps.useInstead(new Other("jev", jev, null));
        steps.judgeWith((_, judge) -> judges.add(judge));
        steps.switchProvider(4, "Sam");
        steps.useInstead(new Other("langchain4j", mock(DecisionProvider.class), null));
        runRetries();
        assertThat(judges).containsExactly(jev);

        fails("action", stored(), new DecisionFailedException("Jev answered 503", null));
        steps.judgeWith(null);
        assertThat(steps.open().getFirst().whyNotSwitch()).contains("not looking for tickets");
        assertRefused(() -> steps.switchProvider(5, "Sam"), Refused.Why.CONFLICT);
        steps.judgeWith((_, _) -> {});
        steps.useInstead(new Other(null, null, "Jev needs a key"));
        assertThat(steps.open().getFirst().switchTo()).isNull();
        assertThat(steps.open().getFirst().whyNotSwitch()).isEqualTo("Jev needs a key");
        assertRefused(() -> steps.switchProvider(5, "Sam"), Refused.Why.CONFLICT);
    }

    @Test
    @DisplayName("An event CKA cannot read is listed and can be dismissed, and one with nobody to handle it waits")
    void whatCannotBeRetriedSaysWhy() {
        var old = message("old", captured());
        failed.add(
                "summarise",
                new Message("{\"chainId\":\"1\"}".getBytes(), old.getMessageProperties()),
                new IllegalStateException("Cannot read it"));
        fails("retired", captured(), new IllegalStateException("The LLM is down"));

        assertThat(steps.open())
                .extracting(FailedStep::id, FailedStep::chainId, FailedStep::meetingTitle)
                .containsExactly(tuple(2L, chain, "Stand-up"), tuple(1L, null, null));
        assertRefused(() -> steps.retry(1, "Sam"), Refused.Why.CONFLICT);
        assertRefused(() -> steps.retry(2, "Sam"), Refused.Why.NOT_CONFIGURED);
        assertRefused(() -> steps.retry(3, "Sam"), Refused.Why.UNKNOWN);

        steps.dismiss(1, "Sam");
        assertThat(steps.open()).extracting(FailedStep::id).containsExactly(2L);
    }

    @Test
    @DisplayName("The list is sent as the agreed example")
    void theListIsTheContract() throws IOException {
        jdbc.update("DELETE FROM meeting");
        steps.useInstead(new Other("langchain4j", null, null));
        new FailedEvents(jdbc, Clock.fixed(Instant.parse("2026-12-22T10:06:05Z"), ZoneOffset.UTC))
                .add(
                        "knowledge",
                        message(
                                "a",
                                summarised(
                                        UUID.fromString("01a29d37-8070-7000-8000-000000000003"), "Sprint 15 planning")),
                        new IllegalStateException("Could not write a note to the vault at /vault"));
        failed.add(
                "action",
                message("b", stored(UUID.fromString("01a29d36-9610-7000-8000-000000000002"))),
                new DecisionFailedException("Jev answered 503", null));

        try (var file = new ClassPathResource("api/failed-steps.json").getInputStream()) {
            assertThat(JSON.readTree(JSON.writeValueAsString(steps.open())))
                    .isEqualTo(JSON.readTree(file.readAllBytes()));
        }
    }

    @Test
    @DisplayName("A retry that worked while the database was locked is not listed, and not done again")
    void aRetryThatEndsWhileTheDatabaseIsLocked() throws Exception {
        fails("action", stored(), new IllegalStateException("GitHub answered 502"));
        steps.retry(1, "Sam");
        try (var other = DriverManager.getConnection("jdbc:sqlite:" + database);
                var statement = other.createStatement();
                var retries = Executors.newSingleThreadExecutor()) {
            statement.execute("BEGIN IMMEDIATE");
            var retry = retries.submit(this::runRetries);
            await().until(() -> done.contains("action"));
            Thread.sleep(4_500); // Longer than SQLite waits by itself.
            statement.execute("ROLLBACK");
            retry.get(20, TimeUnit.SECONDS);
        }

        assertThat(steps.open()).isEmpty();
        steps.retry(1, "Sam");
        runRetries();
        assertThat(done).containsExactly("action");
    }

    @Test
    @DisplayName("Judging that failed on GitHub the second time no longer offers another decision provider")
    void theLastFailureDecidesWhetherSwitchingHelps() {
        fails("action", stored(), new DecisionFailedException("Jev answered 503", null));
        failed.claim(1);

        failed.failedAgain(1, new IllegalStateException("GitHub answered 401"));

        assertThat(steps.open()).extracting(FailedStep::switchTo).containsExactly((String) null);
    }

    @Test
    @DisplayName("Retries run one at a time, as CKA wires them")
    void retriesRunOneAtATime() {
        var running = new AtomicInteger();
        var most = new AtomicInteger();
        configured.remembering(bus).subscribe("audit", PipelineEvent.class, _ -> {
            most.accumulateAndGet(running.incrementAndGet(), Math::max);
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            running.decrementAndGet();
        });
        for (var id = 1; id <= 3; id++) {
            fails("audit", captured(), new IllegalStateException("no space"));
            configured.retry(id, "Sam");
        }

        await().untilAsserted(() -> assertThat(configured.open()).isEmpty());
        assertThat(most).hasValue(1);
    }

    @Test
    @DisplayName("Another pipeline's failed steps are neither listed nor found")
    void anotherPipelinesFailuresAreNotShown() {
        fails("knowledge", summarised(), new IllegalStateException("no space"));
        jdbc.update("UPDATE failed_event SET pipeline_id = 'other'");

        assertThat(steps.open()).isEmpty();
        assertRefused(() -> steps.retry(1, "Sam"), Refused.Why.UNKNOWN);
    }

    private void fails(String subscriber, PipelineEvent event, Throwable error) {
        var next = jdbc.queryForObject("SELECT COUNT(*) + 1 FROM failed_event", Integer.class);
        failed.add(subscriber, message("m" + next, event), error);
    }

    private static Throwable thrownBy(Runnable handler) {
        try {
            handler.run();
        } catch (RuntimeException e) {
            return e;
        }
        throw new AssertionError("nothing was thrown");
    }

    private static Message message(String id, PipelineEvent event) {
        var properties = new MessageProperties();
        properties.setMessageId(id);
        properties.setHeader("__TypeId__", event.getClass().getSimpleName());
        return new Message(JSON.writeValueAsBytes(event), properties);
    }

    private void runRetries() {
        for (var next = waiting.poll(); next != null; next = waiting.poll()) {
            next.run();
        }
    }

    private int copiesOfTheMeeting() {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM failed_event WHERE body IS NOT NULL OR unsent_body IS NOT NULL", Integer.class);
    }

    private List<AuditEntry> chain() {
        return entries.chain(chain);
    }

    private static void assertRefused(Runnable click, Refused.Why why) {
        assertThatThrownBy(click::run)
                .isInstanceOfSatisfying(
                        Refused.class, refused -> assertThat(refused.why()).isEqualTo(why));
    }

    private ContentCaptured captured() {
        return ContentCaptured.builder()
                .pipelineId("default")
                .chainId(chain)
                .content(content("Stand-up"))
                .build();
    }

    private ContentSummarised summarised() {
        return summarised(chain, "Stand-up");
    }

    private static ContentSummarised summarised(UUID chainId, String title) {
        return ContentSummarised.builder()
                .pipelineId("default")
                .chainId(chainId)
                .content(content(title))
                .summary(summary())
                .build();
    }

    private KnowledgeStored stored() {
        return stored(chain);
    }

    private static KnowledgeStored stored(UUID chainId) {
        return KnowledgeStored.builder()
                .pipelineId("default")
                .chainId(chainId)
                .knowledge(Knowledge.builder()
                        .page(PageReference.builder()
                                .id("Stand-up.md")
                                .location("file:///vault/Stand-up.md")
                                .build())
                        .content(content("Stand-up"))
                        .summary(summary())
                        .build())
                .build();
    }

    private static CapturedContent content(String title) {
        return CapturedContent.builder()
                .title(title)
                .contentType("Unknown")
                .sourceUri("memory://stand-up")
                .transcript("Tom: 142 is done.")
                .build();
    }

    private static Summary summary() {
        return Summary.builder()
                .text("142 is done.")
                .producedBy(Provenance.builder().provider("test").model("test").build())
                .promptVersion(1)
                .build();
    }
}

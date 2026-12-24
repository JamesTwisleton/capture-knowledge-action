package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

import com.cka.CaptureKnowledgeActionApplication;
import com.cka.core.AuditEntry;
import com.cka.core.AuditStep;
import com.cka.core.CapturedContent;
import com.cka.core.MentionScores;
import com.cka.core.Provenance;
import com.cka.core.RequestedChange;
import com.cka.core.Summary;
import com.cka.core.WorkItem;
import com.cka.core.event.ActionApplied;
import com.cka.core.event.ContentCaptured;
import com.cka.core.event.ContentSummarised;
import com.cka.core.event.KnowledgeStored;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderHealth;
import com.cka.provider.ProviderSet;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.ContentListener;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.eventbus.FailedEvent;
import com.cka.provider.eventbus.FailedEvents;
import com.cka.provider.eventbus.FailedQueueReader;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.llm.LlmProvider;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.triage.TriagedAction;
import com.cka.provider.workitem.FakeGitHub;
import com.cka.provider.workitem.WorkItemProvider;
import com.cka.testsupport.InMemoryEventBus;
import com.cka.testsupport.TestProviders;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/**
 * T27: CKA itself is stopped inside each stage and started again, on a real broker, database and
 * vault. The models are stand-ins and GitHub is {@link FakeGitHub}.
 */
@Testcontainers
@DisplayName("A meeting survives a restart at every stage")
class PipelineRestartTest {

    @Container
    static final RabbitMQContainer BROKER = new RabbitMQContainer("rabbitmq:4.4-management-alpine");

    private static final Provenance MODEL =
            Provenance.builder().provider("test").model("test").build();
    private static final List<String> MEETINGS = List.of("Refinement", "Planning", "Retro");

    @TempDir
    Path data;

    private final CountDownLatch cutOff = new CountDownLatch(1);
    private final CountDownLatch testOver = new CountDownLatch(1);
    private FakeGitHub github;
    private volatile Moment cutOffAt;
    private volatile Failure failing;
    private final AtomicInteger summaries = new AtomicInteger();
    private volatile Consumer<CapturedContent> capture;
    private ConfigurableApplicationContext cka;

    /** Where the first run stops: the last thing it did, or was doing. */
    enum Moment {
        SUMMARISING(1),
        // Its price: the note is written again, because the first run never said it was done.
        NOTE_WRITTEN(2),
        JUDGING(1),
        COMMENT_POSTED(1);

        private final int notesOfTheFirstMeeting;

        Moment(int notesOfTheFirstMeeting) {
            this.notesOfTheFirstMeeting = notesOfTheFirstMeeting;
        }
    }

    @AfterEach
    void stop() throws Exception {
        testOver.countDown();
        cka.close();
        github.close();
        BROKER.execInContainer("rabbitmqctl", "stop_app");
        BROKER.execInContainer("rabbitmqctl", "reset");
        BROKER.execInContainer("rabbitmqctl", "start_app");
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource
    @DisplayName("The meeting being handled and those behind it all finish, with one comment each")
    void everyMeetingFinishes(Moment moment) throws Exception {
        github = new FakeGitHub();
        github.addIssue(142, "Login bug");
        cutOffAt = moment;
        cka = start();
        MEETINGS.forEach(title -> capture.accept(meeting(title)));
        assertThat(cutOff.await(30, TimeUnit.SECONDS))
                .as("the first run got there")
                .isTrue();

        cka.close();
        cka = start();

        // These names are permanent: renaming one would leave its old queue behind, with events nobody reads.
        assertThat(BROKER.execInContainer("rabbitmqctl", "-q", "--no-table-headers", "list_queues", "name")
                        .getStdout()
                        .lines()
                        .filter(queue -> queue.startsWith("cka.subscriber.")))
                .containsExactlyInAnyOrder(
                        "cka.subscriber.summarise",
                        "cka.subscriber.knowledge",
                        "cka.subscriber.action",
                        "cka.subscriber.audit",
                        "cka.subscriber.triage");

        // The first run's connections complain on their own threads as they close.
        await().dontCatchUncaughtExceptions()
                .atMost(Duration.ofSeconds(60))
                .untilAsserted(() -> assertThat(chains())
                        .hasSize(3)
                        .allSatisfy((_, steps) -> assertThat(steps)
                                .contains(
                                        AuditStep.CONTENT_CAPTURED,
                                        AuditStep.CONTENT_SUMMARISED,
                                        AuditStep.KNOWLEDGE_STORED,
                                        AuditStep.ACTION_APPLIED)));
        assertThat(github.comments.get("142"))
                .hasSize(3)
                .satisfiesExactlyInAnyOrder(
                        comment -> assertThat(comment).contains("Refinement"),
                        comment -> assertThat(comment).contains("Planning"),
                        comment -> assertThat(comment).contains("Retro"));
        // What people see: every meeting with its note, and a comment that was cut off as posted.
        var triage = cka.getBean(TriageStore.class);
        await().untilAsserted(() -> assertThat(triage.actions("default", null, 10))
                .extracting(TriagedAction::meetingTitle, TriagedAction::state)
                .containsExactlyInAnyOrder(
                        tuple("Refinement", ActionState.APPLIED),
                        tuple("Planning", ActionState.APPLIED),
                        tuple("Retro", ActionState.APPLIED)));
        assertThat(cka.getBean(FailedSteps.class).open()).as("set aside").isEmpty();
        assertThat(notesNamed("Refinement")).isEqualTo(moment.notesOfTheFirstMeeting);
        assertThat(notesNamed("Planning")).isEqualTo(1);
        assertThat(notesNamed("Retro")).isEqualTo(1);
    }

    /** What goes wrong until {@link #failing} is cleared. */
    enum Failure {
        SUMMARISING("summarise"),
        HANDING_ON_THE_SUMMARY("summarise"),
        WRITING_THE_NOTE("knowledge"),
        HANDING_ON_THE_NOTE("knowledge"),
        JUDGING("action"),
        SAYING_A_COMMENT_WAS_POSTED("action");

        private final String step;

        Failure(String step) {
            this.step = step;
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource
    @DisplayName(
            "A retry after a restart does only what failed: one summary, one note and one comment in the end (T17)")
    void aRetryRepeatsNothingThatWorked(Failure failure) throws Exception {
        github = new FakeGitHub();
        github.addIssue(142, "Login bug");
        failing = failure;
        cka = start();
        capture.accept(meeting("Refinement"));
        var step = awaitFailedStep(failure.step);
        assertThat(step.meetingTitle()).isEqualTo("Refinement");
        assertThat(step.error()).containsAnyOf("broken on purpose", "results could not be published");

        // As when CKA is killed during a retry.
        cka.getBean(FailedEvents.class).claim(step.id());
        cka.close();
        failing = null;
        cka = start();
        assertThat(cka.getBean(FailedSteps.class).open()).singleElement().satisfies(interrupted -> {
            assertThat(interrupted.state()).isEqualTo(FailedEvent.State.FAILED);
            assertThat(interrupted.error()).isEqualTo("CKA stopped while trying this again");
        });

        // Two clicks.
        cka.getBean(FailedSteps.class).retry(step.id(), "Sam");
        cka.getBean(FailedSteps.class).retry(step.id(), "Sam");

        await().untilAsserted(() -> assertThat(cka.getBean(TriageStore.class).actions("default", null, 10))
                .extracting(TriagedAction::state)
                .containsExactly(ActionState.APPLIED));
        await().untilAsserted(
                        () -> assertThat(cka.getBean(FailedSteps.class).open()).isEmpty());
        assertThat(summaries).as("summaries paid for").hasValue(1);
        assertThat(notesNamed("Refinement")).isEqualTo(1);
        assertThat(github.comments.get("142")).hasSize(1);
        await().untilAsserted(() -> assertThat(chains().values())
                .singleElement()
                .satisfies(steps -> assertThat(steps)
                        .containsOnlyOnce(
                                AuditStep.CONTENT_CAPTURED,
                                AuditStep.CONTENT_SUMMARISED,
                                AuditStep.KNOWLEDGE_STORED,
                                AuditStep.STEP_RETRIED,
                                AuditStep.ACTION_APPLIED)));
    }

    @Test
    @DisplayName("Closing CKA ends a retry that is running, and it is listed as interrupted at the next start (T17)")
    void closingEndsARunningRetry() throws Exception {
        github = new FakeGitHub();
        failing = Failure.SUMMARISING;
        cka = start();
        capture.accept(meeting("Refinement"));
        var step = awaitFailedStep("summarise");
        var steps = cka.getBean(FailedSteps.class);
        var running = new CountDownLatch(1);
        var ended = new CountDownLatch(1);
        // The same step, as one that takes long.
        steps.remembering(new InMemoryEventBus()).subscribe("summarise", ContentCaptured.class, _ -> {
            running.countDown();
            try {
                Thread.sleep(Duration.ofMinutes(5));
            } catch (InterruptedException e) {
                ended.countDown();
            }
            throw new IllegalStateException("interrupted");
        });
        steps.retry(step.id(), "Sam");
        assertThat(running.await(10, TimeUnit.SECONDS)).isTrue();

        cka.close();

        assertThat(ended.await(5, TimeUnit.SECONDS)).isTrue();
        cka = start();
        assertThat(cka.getBean(FailedSteps.class).open())
                .extracting(FailedStep::state)
                .containsExactly(FailedEvent.State.FAILED);
    }

    @Test
    @DisplayName("A meeting already set aside in cka.failed is listed once CKA starts, and can be retried (T17)")
    void aMeetingAlreadySetAsideIsListed() throws Exception {
        github = new FakeGitHub();
        github.addIssue(142, "Login bug");
        failing = Failure.WRITING_THE_NOTE;
        cka = start();
        // As it was before T17: only RabbitMQ has the meeting.
        cka.getBean(FailedQueueReader.class).stop();
        capture.accept(meeting("Refinement"));
        awaitFailedStep("knowledge");
        // It gets there a moment after CKA has saved the row.
        await().until(() ->
                cka.getBean(AmqpAdmin.class).getQueueInfo("cka.failed").getMessageCount() == 1);
        cka.getBean(JdbcTemplate.class).update("DELETE FROM failed_event");
        cka.close();
        failing = null;

        cka = start();

        var step = awaitFailedStep("knowledge");
        assertThat(step.meetingTitle()).isEqualTo("Refinement");
        assertThat(step.error()).isEqualTo("CKA could not finish this. Its log says why");
        cka.getBean(FailedSteps.class).retry(step.id(), "Sam");
        await().untilAsserted(() ->
                assertThat(github.comments.getOrDefault("142", List.of())).hasSize(1));
        assertThat(summaries).hasValue(1);
        assertThat(notesNamed("Refinement")).isEqualTo(1);
    }

    @Test
    @DisplayName("A deleted meeting does not come back from a waiting message, cka.failed or a restart")
    void aDeletedMeetingStaysDeleted() throws Exception {
        github = new FakeGitHub();
        github.addIssue(142, "Login bug");
        failing = Failure.WRITING_THE_NOTE;
        cka = start();
        cka.getBean(FailedQueueReader.class).stop();
        capture.accept(meeting("Refinement"));
        var step = awaitFailedStep("knowledge");
        await().until(() ->
                cka.getBean(AmqpAdmin.class).getQueueInfo("cka.failed").getMessageCount() == 1);

        assertThat(cka.getBean(MeetingDeletion.class)
                        .delete("Refinement", true, "Ada")
                        .chainIds())
                .containsExactly(step.chainId());
        failing = null;
        // Captured just before the deletion, and announced just after it.
        capture.accept(meeting("Refinement"));
        cka.close();
        cka = start();
        capture.accept(meeting("Planning"));

        // Each step takes its events in order, so whatever was waiting has been seen by the time this is done.
        await().untilAsserted(() ->
                assertThat(github.comments.getOrDefault("142", List.of())).hasSize(1));
        await().untilAsserted(() -> assertThat(
                        cka.getBean(AmqpAdmin.class).getQueueInfo("cka.failed").getMessageCount())
                .isZero());
        assertThat(summaries).as("one before the deletion, and Planning's").hasValue(2);
        assertThat(notesNamed("Refinement")).isZero();
        assertThat(cka.getBean(FailedSteps.class).open()).isEmpty();
        assertThat(cka.getBean(TriageStore.class).meetings("default", 10))
                .extracting(meeting -> meeting.title())
                .containsExactly("Planning");
        assertThat(chains().get(step.chainId()))
                .containsExactly(AuditStep.CONTENT_CAPTURED, AuditStep.CONTENT_SUMMARISED, AuditStep.MEETING_DELETED);
    }

    private FailedStep awaitFailedStep(String step) {
        return await().atMost(Duration.ofSeconds(30))
                .until(
                        () -> cka.getBean(FailedSteps.class).open(),
                        open -> open.size() == 1 && open.getFirst().step().equals(step))
                .getFirst();
    }

    private void failIf(Failure failure) {
        if (failing == failure) {
            throw new IllegalStateException("broken on purpose");
        }
    }

    /** Stops the thread as a killed process would: it goes no further, and nothing hears from it. */
    private void reached(Moment moment) {
        if (moment != cutOffAt || cutOff.getCount() == 0) {
            return;
        }
        cutOff.countDown();
        try {
            testOver.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        throw new IllegalStateException("this process is gone");
    }

    private ConfigurableApplicationContext start() {
        return new SpringApplicationBuilder(CaptureKnowledgeActionApplication.class)
                .web(WebApplicationType.NONE)
                .initializers((GenericApplicationContext context) -> {
                    context.getBeanFactory().registerSingleton("noTests", new NoTestConfiguration());
                    context.registerBean(ContentListener.class, Listener::new);
                    context.registerBean(LlmProvider.class, Llm::new);
                    context.registerBean(DecisionProvider.class, Decider::new);
                    context.registerBean(TestProviders.class);
                    context.registerBean(CutOff.class, CutOff::new);
                })
                .run(
                        "--spring.datasource.url=jdbc:sqlite:" + data.resolve("cka.db"),
                        "--spring.rabbitmq.host=" + BROKER.getHost(),
                        "--spring.rabbitmq.port=" + BROKER.getAmqpPort(),
                        "--spring.rabbitmq.username=" + BROKER.getAdminUsername(),
                        "--spring.rabbitmq.password=" + BROKER.getAdminPassword(),
                        "--cka.vault.path=" + data.resolve("vault"),
                        "--cka.deleted-meetings.file=" + data.resolve("deleted/meetings.tsv"),
                        "--cka.provider.capture=none",
                        "--cka.provider.llm=test",
                        "--cka.provider.decision=test",
                        "--cka.provider.workitem=github",
                        "--cka.workitem.github.api-url=" + github.url(),
                        "--cka.workitem.github.repository=acme/shop",
                        "--cka.workitem.github.token=not-a-real-token");
    }

    private static CapturedContent meeting(String title) {
        return CapturedContent.builder()
                .sourceUri("memory://" + title)
                .title(title)
                .contentType("General")
                .transcript("Tom: the login bug is fixed.")
                .build();
    }

    /** What the audit trail holds, by meeting. */
    private Map<UUID, List<AuditStep>> chains() {
        var audit = cka.getBean(AuditStore.class);
        return cka
                .getBean(JdbcTemplate.class)
                .queryForList("SELECT DISTINCT chain_id FROM audit_entry", String.class)
                .stream()
                .map(UUID::fromString)
                .collect(Collectors.toMap(
                        id -> id,
                        id -> audit.chain(id).stream().map(AuditEntry::step).toList()));
    }

    private long notesNamed(String title) throws Exception {
        try (var notes = Files.list(data.resolve("vault"))) {
            return notes.filter(note -> note.getFileName().toString().startsWith(title))
                    .count();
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

    private class Llm implements LlmProvider {
        @Override
        public Summary summarise(CapturedContent content) {
            reached(Moment.SUMMARISING);
            failIf(Failure.SUMMARISING);
            summaries.incrementAndGet();
            return Summary.builder()
                    .text("The login bug.")
                    .producedBy(MODEL)
                    .promptVersion(1)
                    .build();
        }

        @Override
        public ProviderHealth checkHealth() {
            return ProviderHealth.up("test");
        }
    }

    private class Decider implements DecisionProvider {
        @Override
        public MentionScores scoreMentions(String passage, List<WorkItem> candidatePool) {
            reached(Moment.JUDGING);
            failIf(Failure.JUDGING);
            return MentionScores.builder()
                    .byWorkItemId(Map.of("142", 1.0))
                    .notListed(0.0)
                    .scoredBy(MODEL)
                    .build();
        }

        @Override
        public Optional<RequestedChange> requestedChange(String sentence, WorkItem item) {
            return Optional.empty();
        }

        @Override
        public ProviderHealth checkHealth() {
            return ProviderHealth.up("test");
        }
    }

    /** Cuts the real vault and GitHub providers off just after they have done their work. */
    private class CutOff implements BeanPostProcessor {
        @Override
        public Object postProcessAfterInitialization(Object bean, String name) {
            return switch (bean) {
                case PipelineProviders real -> cutOff(real);
                case EventBus bus -> whichMayNotPublish(bus);
                default -> bean;
            };
        }

        private PipelineProviders cutOff(PipelineProviders real) {
            return pipeline -> {
                var set = real.current(pipeline);
                return new ProviderSet(
                        set.llm(),
                        after(KnowledgeProvider.class, set.knowledge(), "store", Moment.NOTE_WRITTEN),
                        set.decision(),
                        after(WorkItemProvider.class, set.workItems(), "comment", Moment.COMMENT_POSTED));
            };
        }

        /** The real bus by its own class, because Spring calls its listener methods too. */
        private Object whichMayNotPublish(EventBus bus) {
            var proxy = new ProxyFactory(bus);
            proxy.setProxyTargetClass(true);
            proxy.addAdvice((MethodInterceptor) call -> {
                if (call.getMethod().getName().equals("publish")) {
                    switch (call.getArguments()[0]) {
                        case ContentSummarised _ -> failIf(Failure.HANDING_ON_THE_SUMMARY);
                        case KnowledgeStored _ -> failIf(Failure.HANDING_ON_THE_NOTE);
                        case ActionApplied _ -> failIf(Failure.SAYING_A_COMMENT_WAS_POSTED);
                        default -> {}
                    }
                }
                return call.proceed();
            });
            return proxy.getProxy();
        }

        private <P> P after(Class<P> type, P bean, String method, Moment moment) {
            return type.cast(Proxy.newProxyInstance(
                    type.getClassLoader(), new Class<?>[] {type}, (_, called, arguments) -> {
                        if (called.getName().equals("store")) {
                            failIf(Failure.WRITING_THE_NOTE);
                        }
                        try {
                            var result = called.invoke(bean, arguments);
                            if (called.getName().equals(method)) {
                                reached(moment);
                            }
                            return result;
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    }));
        }
    }

    /** The application scans its own package, which on the test classpath holds other tests' beans. */
    private static class NoTestConfiguration extends TypeExcludeFilter {
        @Override
        public boolean match(MetadataReader reader, MetadataReaderFactory factory) {
            return reader.getClassMetadata().getClassName().contains("Test");
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof NoTestConfiguration;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }
}

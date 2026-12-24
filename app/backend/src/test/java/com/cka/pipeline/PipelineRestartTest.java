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
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderHealth;
import com.cka.provider.ProviderSet;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.ContentListener;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.llm.LlmProvider;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.triage.TriagedAction;
import com.cka.provider.workitem.FakeGitHub;
import com.cka.provider.workitem.WorkItemProvider;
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
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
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
        assertThat(cka.getBean(RabbitTemplate.class).receive("cka.failed"))
                .as("set aside")
                .isNull();
        assertThat(notesNamed("Refinement")).isEqualTo(moment.notesOfTheFirstMeeting);
        assertThat(notesNamed("Planning")).isEqualTo(1);
        assertThat(notesNamed("Retro")).isEqualTo(1);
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
            if (!(bean instanceof PipelineProviders real)) {
                return bean;
            }
            return (PipelineProviders) pipeline -> {
                var set = real.current(pipeline);
                return new ProviderSet(
                        set.llm(),
                        after(KnowledgeProvider.class, set.knowledge(), "store", Moment.NOTE_WRITTEN),
                        set.decision(),
                        after(WorkItemProvider.class, set.workItems(), "comment", Moment.COMMENT_POSTED));
            };
        }

        private <P> P after(Class<P> type, P bean, String method, Moment moment) {
            return type.cast(Proxy.newProxyInstance(
                    type.getClassLoader(), new Class<?>[] {type}, (_, called, arguments) -> {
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

package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cka.core.CapturedContent;
import com.cka.core.ChainId;
import com.cka.core.Knowledge;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.core.WorkItem;
import com.cka.core.WorkItemType;
import com.cka.core.event.ActionApplied;
import com.cka.core.event.KnowledgeStored;
import com.cka.provider.ProviderChecks;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.decision.QuestionDecisionProvider;
import com.cka.provider.decision.questions.Answers;
import com.cka.provider.decision.questions.OtherQuestionProvider;
import com.cka.provider.decision.questions.QuestionProvider;
import com.cka.provider.eventbus.FailedEvents;
import com.cka.provider.workitem.WorkItemProvider;
import com.cka.testsupport.InMemoryEventBus;
import com.cka.testsupport.TestProviders;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {"cka.provider.eventbus=none", "cka.provider.decision=test", "cka.provider.workitem=test"})
@Import(TestProviders.class)
@DisplayName("A meeting one decision provider could not judge is judged by the other, as CKA wires them (T17)")
class SwitchProviderTest {

    @TestConfiguration
    static class ABus {
        @Bean
        InMemoryEventBus bus() {
            return new InMemoryEventBus();
        }

        /** Not a mock: it is asked as the pipeline starts, before a test can say what it answers. */
        @Bean
        @Primary
        OtherQuestionProvider jev() {
            QuestionProvider certain = (_, questions) -> Answers.builder()
                    .probabilities(questions.keySet().stream()
                            .collect(Collectors.toMap(id -> id, id -> id.equals("not listed") ? 0.0 : 1.0)))
                    .answeredBy(new Provenance("jev", "test"))
                    .latency(Duration.ZERO)
                    .build();
            return new OtherQuestionProvider(null, null) {
                @Override
                public Other find() {
                    return new Other("jev", new QuestionDecisionProvider(certain), null);
                }
            };
        }
    }

    @Autowired
    private InMemoryEventBus bus;

    @Autowired
    private FailedEvents failed;

    @Autowired
    private FailedSteps steps;

    @Autowired
    private MeterRegistry metrics;

    @MockitoBean
    private DecisionProvider selected;

    @MockitoBean
    private WorkItemProvider tracker;

    /** Its timer would call the mocks while a test is setting them up, which Mockito cannot take. */
    @MockitoBean
    private ProviderChecks healthChecks;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) throws IOException {
        var database = Files.createTempDirectory("cka-switch-test").resolve("cka.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
    }

    @Test
    @DisplayName("Only that meeting goes to the other one, and only when somebody asks")
    void theOtherOneJudgesIt() {
        when(tracker.candidatePool())
                .thenReturn(List.of(WorkItem.builder()
                        .id("142")
                        .title("Login bug")
                        .type(WorkItemType.BUG)
                        .providerTypeName("Bug")
                        .url("x")
                        .build()));
        when(selected.scoreMentions(any(), any())).thenThrow(new IllegalStateException("the LLM is down"));

        fail("GitHub is fine");
        assertThat(bus.published()).noneMatch(ActionApplied.class::isInstance);
        var step = steps.open().getFirst();
        assertThat(step.error()).isEqualTo("the LLM is down");
        assertThat(step.switchTo()).isEqualTo("jev");

        steps.switchProvider(step.id(), "Sam");

        await().untilAsserted(() -> assertThat(steps.open()).isEmpty());
        verify(tracker, times(1)).comment(eq("142"), any());
        verify(selected, times(1)).scoreMentions(any(), any());
        assertThat(bus.published().getLast())
                .isInstanceOfSatisfying(
                        ActionApplied.class,
                        applied -> assertThat(applied.action().decidedBy().provider())
                                .isEqualTo("jev"));

        assertThat(metrics.get("cka.step")
                        .tags("step", "action", "error", "none")
                        .timer()
                        .count())
                .as("timed like any other")
                .isEqualTo(1);

        // The setting has not changed.
        fail("the next meeting");
        verify(selected, times(2)).scoreMentions(any(), any());
        verify(tracker, times(1)).comment(any(), any());
    }

    @Test
    @DisplayName("When GitHub is what failed, no other decision provider is offered")
    void anotherJudgeDoesNotHelpWithGitHub() {
        when(tracker.candidatePool()).thenThrow(new IllegalStateException("GitHub answered 401"));

        fail("GitHub is down");

        assertThat(steps.open().getFirst().switchTo()).isNull();
        verify(selected, never()).scoreMentions(any(), any());
    }

    /** Publishes a meeting, and keeps the failure as the real bus does. */
    private void fail(String title) {
        var stored = stored(title);
        var error = catchThrowable(() -> bus.publish(stored));
        assertThat(error).isNotNull();
        var properties = new MessageProperties();
        properties.setMessageId(title);
        properties.setHeader("__TypeId__", "KnowledgeStored");
        failed.add("action", new Message(new JsonMapper().writeValueAsBytes(stored), properties), error);
    }

    private static KnowledgeStored stored(String title) {
        return KnowledgeStored.builder()
                .pipelineId("default")
                .chainId(ChainId.next())
                .knowledge(Knowledge.builder()
                        .page(PageReference.builder().id("a.md").location("a").build())
                        .content(CapturedContent.builder()
                                .title(title)
                                .contentType("Unknown")
                                .sourceUri("memory://" + title)
                                .transcript("Tom: the login bug is fixed.")
                                .build())
                        .summary(Summary.builder()
                                .text("Fixed.")
                                .producedBy(new Provenance("test", "test"))
                                .promptVersion(1)
                                .build())
                        .build())
                .build();
    }
}

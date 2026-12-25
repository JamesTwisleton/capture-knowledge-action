package com.cka.provider.decision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cka.core.ActionType;
import com.cka.core.AuditEntry;
import com.cka.core.AuditStep;
import com.cka.core.CapturedContent;
import com.cka.core.ChainId;
import com.cka.core.Knowledge;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.core.WorkItem;
import com.cka.core.WorkItemType;
import com.cka.core.event.KnowledgeStored;
import com.cka.pipeline.ActionStage;
import com.cka.pipeline.AuditTrail;
import com.cka.pipeline.TriageRecorder;
import com.cka.pipeline.TriggerPhrase;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderChecks;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.decision.questions.FakeModelServer;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.triage.TrialStore;
import com.cka.provider.workitem.CommentPolicy;
import com.cka.provider.workitem.WorkItemProvider;
import com.cka.testsupport.InMemoryEventBus;
import com.cka.testsupport.TestProviders;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.assertj.core.util.Throwables;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * The whole application, configured as a person would configure it, except that Jev is a server on
 * localhost and GitHub is a mock. T08's parts each have tests; this is the one that fails if nothing
 * joins them.
 */
@SpringBootTest(
        properties = {
            "cka.provider.eventbus=none",
            "cka.provider.capture=none",
            "cka.provider.llm=none",
            "cka.provider.knowledge=none",
            "cka.provider.audit=sql",
            "cka.provider.decision=jev",
            "cka.provider.workitem=test",
            // Not TYPESAFE_API_KEY: a real key in the secrets folder would win over that, and be printed below.
            "cka.jev.api-key=" + QuestionsToGatesTest.KEY,
            "cka.jev.timeout-seconds=10",
            "cka.decision.trigger-phrase=for the rubber duck",
            "cka.decision.max-automatic-comments=10"
        })
@Import({QuestionsToGatesTest.AnEventBusThatNeedsNoBroker.class, TestProviders.class})
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("With a question provider chosen, a stored meeting is scored and acted on (T08)")
class QuestionsToGatesTest {

    static final String KEY = "synthetic-key";

    private static final FakeModelServer JEV = fakeJev();

    @Autowired
    private EventBus bus;

    @Autowired
    private AuditStore audit;

    @Autowired
    private PipelineProviders providers;

    @Autowired
    private SqlThresholds thresholds;

    @MockitoBean
    private WorkItemProvider workItems;

    /** Its timer would call the mocks while a test is setting them up, which Mockito cannot take. */
    @MockitoBean
    private ProviderChecks healthChecks;

    @DynamicPropertySource
    static void localServices(DynamicPropertyRegistry registry) throws IOException {
        var database = Files.createTempDirectory("cka-questions-to-gates-test").resolve("cka.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
        registry.add("cka.jev.url", JEV::url);
    }

    @AfterAll
    static void stop() {
        JEV.close();
    }

    @BeforeEach
    void oneOpenTicketAndOneClosed() {
        JEV.requests.clear();
        JEV.delay = Duration.ZERO;
        when(workItems.candidatePool())
                .thenReturn(List.of(ticket("142", "Login bug", false), ticket("7", "Dark mode", true)));
    }

    private static WorkItem ticket(String id, String title, boolean closed) {
        return WorkItem.builder()
                .id(id)
                .title(title)
                .type(WorkItemType.BUG)
                .providerTypeName("Issue")
                .closed(closed)
                .build();
    }

    @Test
    @DisplayName("The model's answers become a comment and a proposal to close")
    void theAnswersBecomeACommentAndAProposal() {
        JEV.willReturn(200, "{\"answers\": {\"q1\": {\"noul\": 0.97}, \"q2\": {\"noul\": 0.02}}}");
        JEV.willReturn(200, "{\"answers\": {\"q1\": {\"noul\": 0.88}}}");

        var chain = store("Tom: for the rubber duck, close 142.");

        verify(workItems).comment(eq("142"), any());
        assertThat(audit.chain(chain))
                .extracting(AuditEntry::step, AuditEntry::actionType, AuditEntry::confidence)
                .containsExactly(
                        tuple(AuditStep.KNOWLEDGE_STORED, null, null),
                        tuple(AuditStep.ACTION_PROPOSED, ActionType.CLOSE, 0.88),
                        tuple(AuditStep.ACTION_APPLIED, ActionType.COMMENT, 0.97));
        assertThat(JEV.requests)
                .extracting(request -> request.body().path("state").asString())
                .containsOnly("Tom: for the rubber duck, close 142.");
    }

    @Test
    @DisplayName("A closed ticket that is mentioned gets no comment, and is not recorded as one that does not exist")
    void aClosedTicketIsKnownAndLeftAlone() {
        JEV.willReturn(200, "{\"answers\": {\"q1\": {\"noul\": 0.02}, \"q2\": {\"noul\": 0.03}}}");

        var chain = store("Tom: for the rubber duck, close 7, dark mode.");

        verify(workItems, never()).comment(any(), any());
        assertThat(audit.chain(chain))
                .extracting(AuditEntry::step)
                .containsExactly(
                        AuditStep.KNOWLEDGE_STORED, AuditStep.REQUEST_NOT_PROPOSED, AuditStep.MENTIONS_IGNORED);
        assertThat(JEV.requests)
                .singleElement()
                .satisfies(request -> assertThat(request.body().toString()).containsOnlyOnce("Dark mode"));
    }

    @Test
    @DisplayName("A model that fails is recorded as a failure, not as a meeting that mentioned nothing")
    void aModelThatFailsIsRecorded() {
        JEV.willReturn(401, "{}");

        var chain = ChainId.next();
        assertThatThrownBy(() -> store(chain, "Tom: 142 is done.")).hasMessageContaining("401");

        verify(workItems, never()).comment(any(), any());
        assertThat(audit.chain(chain))
                .extracting(AuditEntry::step)
                .containsExactly(AuditStep.KNOWLEDGE_STORED, AuditStep.JUDGING_FAILED);
        assertThat(audit.chain(chain).getLast().detail()).contains("401");
    }

    @Test
    @DisplayName(
            "The key is sent to the model, and is in no event, audit entry, log or error, even if the model repeats it")
    void theKeyGoesNowhereElse(CapturedOutput output) {
        JEV.willReturn(200, "{\"answers\": {\"q1\": {\"noul\": 0.97}, \"q2\": {\"noul\": 0.02}}}");
        JEV.willReturn(200, "{\"answers\": {\"q1\": {\"noul\": 0.88}}}");
        var judged = store("Tom: for the rubber duck, close 142.");
        JEV.willReturn(401, "{\"detail\": \"" + KEY + " was refused\"}");
        var failed = ChainId.next();

        assertThatThrownBy(() -> store(failed, "Tom: 142 is done."))
                .satisfies(error -> assertThat(Throwables.getStackTrace(error))
                        .contains("401")
                        .doesNotContain(KEY));

        assertThat(JEV.requests.getLast().headers().getFirst("Authorization")).contains(KEY);
        assertThat(((InMemoryEventBus) bus).published().toString())
                .contains(judged.toString())
                .doesNotContain(KEY);
        assertThat(audit.chain(judged).toString() + audit.chain(failed)).doesNotContain(KEY);
        assertThat(output).doesNotContain(KEY);
    }

    @Test
    @Timeout(20)
    @DisplayName("A model too slow for the time limit is recorded as a failure, and asked nothing more")
    void aModelThatIsTooSlowIsRecorded() {
        JEV.delay = Duration.ofSeconds(2); // each answer in time for Jev's own limit, but not for the meeting's
        JEV.willReturn(200, "{\"answers\": {\"q1\": {\"noul\": 0.97}, \"q2\": {\"noul\": 0.02}}}");
        var hurried = new InMemoryEventBus();
        var trail = new AuditTrail(audit, hurried, Clock.systemUTC());
        new ActionStage(
                        providers,
                        new CommentPolicy(false),
                        thresholds::current,
                        10,
                        Duration.ofSeconds(1),
                        new TriggerPhrase("for the rubber duck"),
                        hurried,
                        trail,
                        new TriageRecorder(
                                mock(TriageStore.class), mock(CapturedItems.class), mock(TrialStore.class), hurried))
                .start();
        var chain = ChainId.next();

        assertThatThrownBy(() -> hurried.publish(stored(chain, "Tom: 142.\n".repeat(300))))
                .hasMessageContaining("took over");

        assertThat(audit.chain(chain)).extracting(AuditEntry::step).containsExactly(AuditStep.JUDGING_FAILED);
        verify(workItems, after(3_000).never()).comment(any(), any());
        assertThat(JEV.requests).hasSize(1);
    }

    private UUID store(String transcript) {
        var chain = ChainId.next();
        store(chain, transcript);
        return chain;
    }

    private void store(UUID chain, String transcript) {
        bus.publish(stored(chain, transcript));
    }

    private static KnowledgeStored stored(UUID chain, String transcript) {
        return KnowledgeStored.builder()
                .pipelineId("default")
                .chainId(chain)
                .knowledge(Knowledge.builder()
                        .page(PageReference.builder()
                                .id("a.md")
                                .location("a.md")
                                .build())
                        .content(CapturedContent.builder()
                                .sourceUri("memory://a")
                                .title("Refinement")
                                .contentType("Sprint Refinement")
                                .transcript(transcript)
                                .build())
                        .summary(Summary.builder()
                                .text("The login bug.")
                                .producedBy(Provenance.builder()
                                        .provider("test")
                                        .model("test")
                                        .build())
                                .promptVersion(1)
                                .build())
                        .build())
                .build();
    }

    private static FakeModelServer fakeJev() {
        try {
            return new FakeModelServer();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @TestConfiguration
    static class AnEventBusThatNeedsNoBroker {

        @Bean
        EventBus eventBus() {
            return new InMemoryEventBus();
        }
    }
}

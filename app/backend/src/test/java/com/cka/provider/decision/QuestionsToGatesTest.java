package com.cka.provider.decision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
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
import com.cka.provider.audit.AuditStore;
import com.cka.provider.decision.questions.FakeModelServer;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.workitem.WorkItemProvider;
import com.cka.testsupport.InMemoryEventBus;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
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
            "TYPESAFE_API_KEY=a-key",
            "cka.decision.trigger-phrase=for the rubber duck"
        })
@Import(QuestionsToGatesTest.AnEventBusThatNeedsNoBroker.class)
@DisplayName("With a question provider chosen, a stored meeting is scored and acted on (T08)")
class QuestionsToGatesTest {

    private static final FakeModelServer JEV = fakeJev();

    @Autowired
    private EventBus bus;

    @Autowired
    private AuditStore audit;

    @MockitoBean
    private WorkItemProvider workItems;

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
    void oneTicket() {
        JEV.requests.clear();
        when(workItems.candidatePool())
                .thenReturn(List.of(WorkItem.builder()
                        .id("142")
                        .title("Login bug")
                        .type(WorkItemType.BUG)
                        .providerTypeName("Issue")
                        .build()));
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
                        tuple(AuditStep.ACTION_APPLIED, ActionType.COMMENT, 0.97),
                        tuple(AuditStep.ACTION_PROPOSED, ActionType.CLOSE, 0.88));
        assertThat(JEV.requests)
                .extracting(request -> request.body().path("state").asString())
                .containsOnly("Tom: for the rubber duck, close 142.");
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

    private UUID store(String transcript) {
        var chain = ChainId.next();
        store(chain, transcript);
        return chain;
    }

    private void store(UUID chain, String transcript) {
        bus.publish(KnowledgeStored.builder()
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
                .build());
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

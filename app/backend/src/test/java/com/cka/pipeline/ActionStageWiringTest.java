package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.cka.core.ActionType;
import com.cka.core.AuditEntry;
import com.cka.core.AuditStep;
import com.cka.core.CapturedContent;
import com.cka.core.ChainId;
import com.cka.core.Knowledge;
import com.cka.core.MentionScores;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.RequestedChange;
import com.cka.core.Summary;
import com.cka.core.WorkItem;
import com.cka.core.WorkItemType;
import com.cka.core.event.KnowledgeStored;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.workitem.WorkItemProvider;
import com.cka.testsupport.InMemoryEventBus;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

/** The application itself starts the stage and the audit trail, which no hand-wired test can show. */
@SpringBootTest(
        properties = {
            "cka.provider.eventbus=none",
            "cka.provider.capture=none",
            "cka.provider.llm=none",
            "cka.provider.decision=none",
            "cka.provider.knowledge=none",
            "cka.provider.audit=sql",
            "cka.decision.trigger-phrase=for the rubber duck"
        })
@Import(ActionStageWiringTest.AnEventBusThatNeedsNoBroker.class)
@DisplayName("With a decision and a work item provider, the Action stage and the audit trail start (T08)")
class ActionStageWiringTest {

    @Autowired
    private EventBus bus;

    @Autowired
    private AuditStore audit;

    @MockitoBean
    private DecisionProvider decision;

    @MockitoBean
    private WorkItemProvider workItems;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) throws IOException {
        var database = Files.createTempDirectory("cka-action-wiring-test").resolve("cka.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
    }

    @Test
    @DisplayName(
            "Stored knowledge becomes proposals in the audit chain, using the configured phrase and seeded thresholds")
    void storedKnowledgeBecomesAProposalInTheAuditChain() {
        var model = Provenance.builder().provider("test").model("test").build();
        when(workItems.candidatePool())
                .thenReturn(List.of(WorkItem.builder()
                        .id("142")
                        .title("Login bug")
                        .type(WorkItemType.BUG)
                        .providerTypeName("Issue")
                        .build()));
        when(decision.scoreMentions(anyString(), any()))
                .thenReturn(MentionScores.builder()
                        .byWorkItemId(Map.of("142", 0.72))
                        .notListed(0.0)
                        .scoredBy(model)
                        .build());
        when(decision.requestedChange(anyString(), any()))
                .thenReturn(Optional.of(RequestedChange.builder()
                        .type(ActionType.CLOSE)
                        .confidence(0.95)
                        .scoredBy(model)
                        .build()));
        var chainId = ChainId.next();

        bus.publish(KnowledgeStored.builder()
                .chainId(chainId)
                .knowledge(Knowledge.builder()
                        .page(PageReference.builder()
                                .id("a.md")
                                .location("a.md")
                                .build())
                        .content(CapturedContent.builder()
                                .sourceUri("memory://a")
                                .title("Refinement")
                                .contentType("Sprint Refinement")
                                .transcript("Tom: for the rubber duck, close 142.")
                                .build())
                        .summary(Summary.builder()
                                .text("The login bug.")
                                .producedBy(model)
                                .promptVersion(1)
                                .build())
                        .build())
                .build());

        assertThat(audit.chain(chainId))
                .extracting(AuditEntry::step, AuditEntry::actionType, AuditEntry::threshold)
                .containsExactly(
                        tuple(AuditStep.KNOWLEDGE_STORED, null, null),
                        tuple(AuditStep.ACTION_PROPOSED, ActionType.COMMENT, 0.9),
                        tuple(AuditStep.ACTION_PROPOSED, ActionType.CLOSE, 0.9));
    }

    @TestConfiguration
    static class AnEventBusThatNeedsNoBroker {

        @Bean
        EventBus eventBus() {
            return new InMemoryEventBus();
        }
    }
}

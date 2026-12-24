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
import com.cka.provider.ProviderChecks;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.triage.TriagedAction;
import com.cka.provider.workitem.WorkItemProvider;
import com.cka.testsupport.InMemoryEventBus;
import com.cka.testsupport.TestProviders;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** The application itself starts the stage and the audit trail, which no hand-wired test can show. */
@SpringBootTest(
        properties = {
            "cka.provider.eventbus=none",
            "cka.provider.capture=none",
            "cka.provider.llm=none",
            "cka.provider.decision=test",
            "cka.provider.workitem=test",
            "cka.provider.knowledge=none",
            "cka.provider.audit=sql",
            "cka.decision.trigger-phrase=for the rubber duck",
            "CKA_MAX_AUTOMATIC_COMMENTS=2"
        })
@Import({ActionStageWiringTest.AnEventBusThatNeedsNoBroker.class, TestProviders.class})
@DisplayName(
        "With a decision and a work item provider, the Action stage, the audit trail and the triage recorder start (T08, T15)")
class ActionStageWiringTest {

    private static final Provenance MODEL =
            Provenance.builder().provider("test").model("test").build();

    @Autowired
    private EventBus bus;

    @Autowired
    private AuditStore audit;

    @Autowired
    private TriageStore triage;

    @MockitoBean
    private DecisionProvider decision;

    @MockitoBean
    private WorkItemProvider workItems;

    /** Its timer would call the mocks while a test is setting them up, which Mockito cannot take. */
    @MockitoBean
    private ProviderChecks healthChecks;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) throws IOException {
        var database = Files.createTempDirectory("cka-action-wiring-test").resolve("cka.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
    }

    @Test
    @DisplayName(
            "Stored knowledge becomes proposals in the audit chain, using the configured phrase and seeded thresholds")
    void storedKnowledgeBecomesAProposalInTheAuditChain() {
        when(workItems.candidatePool()).thenReturn(List.of(ticket("142")));
        when(decision.scoreMentions(anyString(), any()))
                .thenReturn(MentionScores.builder()
                        .byWorkItemId(Map.of("142", 0.72))
                        .notListed(0.0)
                        .scoredBy(MODEL)
                        .build());
        when(decision.requestedChange(anyString(), any()))
                .thenReturn(Optional.of(RequestedChange.builder()
                        .type(ActionType.CLOSE)
                        .confidence(0.95)
                        .scoredBy(MODEL)
                        .build()));
        var chainId = store("Tom: for the rubber duck, close 142.");

        assertThat(audit.chain(chainId))
                .extracting(AuditEntry::step, AuditEntry::actionType, AuditEntry::threshold)
                .containsExactly(
                        tuple(AuditStep.KNOWLEDGE_STORED, null, null),
                        tuple(AuditStep.ACTION_PROPOSED, ActionType.COMMENT, 0.9),
                        tuple(AuditStep.ACTION_PROPOSED, ActionType.CLOSE, 0.9));
        assertThat(triage.actions("default", ActionState.PENDING, 100))
                .filteredOn(action -> action.chainId().equals(chainId))
                .extracting(TriagedAction::meetingTitle, TriagedAction::type)
                .containsExactlyInAnyOrder(
                        tuple("Refinement", ActionType.COMMENT), tuple("Refinement", ActionType.CLOSE));
    }

    @Test
    @DisplayName("CKA_MAX_AUTOMATIC_COMMENTS is the most comments one meeting posts")
    void theVariableIsTheLimit() {
        assertThat(commentsPostedAbout(3)).isEqualTo(2);
    }

    @Test
    @DisplayName("Without it the limit is ten")
    void withoutItTheLimitIsTen() throws IOException {
        // The file alone, because the container this may run in passes the reader's own settings.
        var shipped = new MutablePropertySources();
        new YamlPropertySourceLoader()
                .load("shipped", new ClassPathResource("application.yaml"))
                .forEach(shipped::addLast);

        assertThat(new PropertySourcesPropertyResolver(shipped).getProperty("cka.decision.max-automatic-comments"))
                .isEqualTo("10");
    }

    /** The comments posted when a meeting surely mentions this many tickets. */
    private long commentsPostedAbout(int tickets) {
        var ids = IntStream.rangeClosed(1, tickets).mapToObj(String::valueOf).toList();
        when(workItems.candidatePool())
                .thenReturn(ids.stream().map(ActionStageWiringTest::ticket).toList());
        when(decision.scoreMentions(anyString(), any()))
                .thenReturn(MentionScores.builder()
                        .byWorkItemId(ids.stream().collect(Collectors.toMap(id -> id, _ -> 1.0)))
                        .notListed(0.0)
                        .scoredBy(MODEL)
                        .build());

        var chainId = store("Tom: all of them.");

        return audit.chain(chainId).stream()
                .filter(entry -> entry.step() == AuditStep.ACTION_APPLIED)
                .count();
    }

    private static WorkItem ticket(String id) {
        return WorkItem.builder()
                .id(id)
                .title("Login bug")
                .type(WorkItemType.BUG)
                .providerTypeName("Issue")
                .build();
    }

    private UUID store(String transcript) {
        var chainId = ChainId.next();
        bus.publish(KnowledgeStored.builder()
                .pipelineId("default")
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
                                .transcript(transcript)
                                .build())
                        .summary(Summary.builder()
                                .text("The login bug.")
                                .producedBy(MODEL)
                                .promptVersion(1)
                                .build())
                        .build())
                .build());
        return chainId;
    }

    @TestConfiguration
    static class AnEventBusThatNeedsNoBroker {

        @Bean
        EventBus eventBus() {
            return new InMemoryEventBus();
        }
    }
}

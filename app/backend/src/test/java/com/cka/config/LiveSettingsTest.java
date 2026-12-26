package com.cka.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cka.core.ActionType;
import com.cka.core.CapturedContent;
import com.cka.core.ChainId;
import com.cka.core.Knowledge;
import com.cka.core.MentionScores;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.RequestedChange;
import com.cka.core.Summary;
import com.cka.core.WorkItem;
import com.cka.core.event.KnowledgeStored;
import com.cka.pipeline.TriageService;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.ProviderChecks;
import com.cka.provider.ProviderHealth;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.triage.TriagedAction;
import com.cka.provider.workitem.FakeGitHub;
import com.cka.testsupport.InMemoryEventBus;
import com.cka.testsupport.TestProviders;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The whole application, whose settings change while it runs. */
@SpringBootTest(
        properties = {
            "cka.provider.eventbus=none",
            "cka.provider.capture=none",
            "cka.provider.llm=none",
            "cka.provider.decision=test",
            "cka.provider.workitem=none",
            "cka.provider.audit=sql",
            "cka.workitem.github.token=synthetic",
            "cka.decision.trigger-phrase="
        })
@Import({LiveSettingsTest.AnEventBusThatNeedsNoBroker.class, TestProviders.class})
@DisplayName("Settings that change while CKA runs are used by everything from the next meeting on (T25)")
class LiveSettingsTest {

    private static final Provenance MODEL = new Provenance("test", "test");
    private static final FakeGitHub GITHUB = gitHub();

    @Autowired
    private LivePipeline pipeline;

    @Autowired
    private ConfigurationVersions versions;

    @Autowired
    private EventBus bus;

    @Autowired
    private TriageService triage;

    @Autowired
    private TriageStore store;

    @Autowired
    private ProviderChecks checks;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) throws IOException {
        var folder = Files.createTempDirectory("cka-live-settings-test");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + folder.resolve("cka.db"));
        registry.add("cka.vault.path", () -> folder.resolve("vault").toString());
        registry.add("cka.workitem.github.api-url", GITHUB::url);
    }

    private static FakeGitHub gitHub() {
        try {
            var github = new FakeGitHub();
            github.addIssue(142, "Login bug");
            return github;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stop() {
        GITHUB.close();
    }

    @Test
    @DisplayName("A tracker can be added, given other rules and replaced, and a proposal is only accepted in its own")
    void whileItRuns() {
        assertThat(proposedBy(meeting())).as("no tracker").isEmpty();
        assertThat(shown("workitem")).isEqualTo("Not configured");

        change(Map.of("cka.provider.workitem", "github", "cka.workitem.github.repository", "acme/shop"));
        var first = proposedBy(meeting());
        assertThat(first)
                .as("the step has started")
                .extracting(TriagedAction::type)
                .containsExactly(ActionType.COMMENT);
        assertThat(shown("workitem")).isNotEqualTo("Not configured");

        change(Map.of("cka.decision.trigger-phrase", "for the rubber duck"));
        assertThat(proposedBy(meeting()))
                .as("judged once, by the new rule")
                .extracting(TriagedAction::type)
                .containsExactlyInAnyOrder(ActionType.COMMENT, ActionType.CLOSE);

        assertThat(triage.actions(ActionState.PENDING, 100))
                .hasSize(3)
                .allSatisfy(action ->
                        assertThat(store.tracker(action.id()).orElseThrow()).endsWith(" acme/shop"));

        change(Map.of("cka.workitem.github.repository", "acme/other"));
        assertThatThrownBy(() -> triage.accept(List.of(first.getFirst().id()), "Sam"))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("Ticket 142 is in the tracker CKA used before");
        assertThat(GITHUB.comments).isEmpty();

        change(Map.of("cka.workitem.github.repository", "acme/shop"));
        assertThat(triage.accept(List.of(first.getFirst().id()), "Sam"))
                .extracting(TriagedAction::state)
                .containsExactly(ActionState.APPLIED);
        assertThat(GITHUB.comments.get("142")).hasSize(1);

        assertThat(versions.all("default"))
                .extracting(ConfigurationVersions.Version::madeBy)
                .containsExactly("Pat", "Pat", "Pat", "Pat", "settings");
    }

    private void change(Map<String, String> changes) {
        var values = new HashMap<>(pipeline.current("default").settings().values());
        values.putAll(changes);
        pipeline.use(pipeline.build(values), "Pat", Runnable::run);
    }

    private String shown(String capability) {
        return checks.latest().stream()
                .filter(status -> status.capability().equals(capability))
                .findFirst()
                .orElseThrow()
                .detail();
    }

    private List<TriagedAction> proposedBy(UUID meeting) {
        return triage.actions(ActionState.PENDING, 100).stream()
                .filter(action -> action.chainId().equals(meeting))
                .toList();
    }

    private UUID meeting() {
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
                                .transcript("Tom: for the rubber duck, close 142.")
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

    /** Not a mock: the status timer asks it from a thread of its own, which breaks stubbing. */
    private static class Judge implements DecisionProvider {

        @Override
        public MentionScores scoreMentions(String passage, List<WorkItem> candidatePool) {
            return MentionScores.builder()
                    .byWorkItemId(Map.of("142", 0.72))
                    .notListed(0.0)
                    .scoredBy(MODEL)
                    .build();
        }

        @Override
        public Optional<RequestedChange> requestedChange(String sentence, WorkItem item) {
            return Optional.of(RequestedChange.builder()
                    .type(ActionType.CLOSE)
                    .confidence(0.95)
                    .scoredBy(MODEL)
                    .build());
        }

        @Override
        public ProviderHealth checkHealth() {
            return ProviderHealth.up("synthetic");
        }
    }

    @TestConfiguration
    static class AnEventBusThatNeedsNoBroker {

        @Bean
        DecisionProvider judge() {
            return new Judge();
        }

        @Bean
        EventBus eventBus() {
            return new InMemoryEventBus();
        }
    }
}

package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.cka.core.AuditEntry;
import com.cka.core.AuditStep;
import com.cka.core.CapturedContent;
import com.cka.core.ChainId;
import com.cka.core.MentionScores;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.core.Thresholds;
import com.cka.core.WorkItem;
import com.cka.core.WorkItemType;
import com.cka.core.event.ActionApplied;
import com.cka.core.event.ContentCaptured;
import com.cka.provider.Provider;
import com.cka.provider.ProviderSet;
import com.cka.provider.UnknownProvider;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.llm.LlmProvider;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.workitem.WorkItemProvider;
import com.cka.testsupport.InMemoryEventBus;
import com.cka.testsupport.TestSettings;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Every stage as CKA runs them, over providers that differ by pipeline and change while they run. */
@DisplayName("Each event uses the providers its pipeline has when it starts (T25)")
@Timeout(30)
class ProvidersPerEventTest {

    /** What each pipeline uses now. */
    private final Map<String, ProviderSet> pipelines = new ConcurrentHashMap<>();

    /** Which pipeline was asked about, each time a stage asked. */
    private final List<String> lookups = new CopyOnWriteArrayList<>();

    private final InMemoryEventBus bus = new InMemoryEventBus();
    private final List<AuditEntry> audited = new CopyOnWriteArrayList<>();

    @BeforeEach
    void startTheStages() {
        var store = mock(AuditStore.class);
        doAnswer(call -> audited.add(call.getArgument(0))).when(store).record(any());
        var audit = new AuditTrail(store, bus, Clock.systemUTC());
        new SummariseStage(this::current, bus).start();
        new KnowledgeStage(this::current, bus).start();
        new ActionStage(
                        this::current,
                        // The second pipeline comments on nothing it is not sure of.
                        pipeline -> Thresholds.builder()
                                .mention(pipeline.equals("cautious") ? 1.0 : 0.9)
                                .mentionFloor(0.5)
                                .close(0.9)
                                .build(),
                        Duration.ofMinutes(1),
                        bus,
                        audit,
                        new TriageRecorder(mock(TriageStore.class), mock(CapturedItems.class), bus))
                .start();
    }

    @Test
    @DisplayName("Two pipelines work at the same time, each with its own four providers")
    void twoPipelinesAtTheSameTime() throws Exception {
        var ours = providers("ours");
        var theirs = providers("theirs");
        pipelines.putAll(Map.of("team-a", ours, "team-b", theirs));
        // Neither summary is given until both have been asked for, nor any ticket scored.
        var together = new CyclicBarrier(2);
        for (var set : List.of(ours, theirs)) {
            when(set.llm().summarise(any())).thenAnswer(_ -> {
                together.await(10, TimeUnit.SECONDS);
                return summary("either");
            });
            when(set.decision().scoreMentions(any(), any())).thenAnswer(_ -> {
                together.await(10, TimeUnit.SECONDS);
                return sureOf142("either");
            });
        }

        // Not the common pool, which has one thread on a machine with two processors.
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            CompletableFuture.allOf(
                            CompletableFuture.runAsync(() -> capture("team-a", "Our stand-up"), threads),
                            CompletableFuture.runAsync(() -> capture("team-b", "Their stand-up"), threads))
                    .get(20, TimeUnit.SECONDS);
        }

        usedOnlyFor(ours, "team-a", "Our stand-up");
        usedOnlyFor(theirs, "team-b", "Their stand-up");
    }

    @Test
    @DisplayName("A meeting being judged when the providers change is finished with the ones it began with")
    void aChangeHalfWay() {
        var before = providers("before");
        var other = providers("after");
        // Another rule too: a comment now quotes what was said.
        var after = new ProviderSet(
                null,
                other.llm(),
                other.knowledge(),
                other.decision(),
                other.workItems(),
                TestSettings.rules(10, true));
        pipelines.put("team-a", before);
        // They change after the first question, with a second question and the comment still to come.
        when(before.decision().scoreMentions(any(), any())).thenAnswer(_ -> {
            pipelines.put("team-a", after);
            return sureOf142("before");
        });

        capture("team-a", "First");

        verify(before.decision()).requestedChange(anyString(), any());
        verify(before.workItems()).comment(eq("142"), argThat(comment -> comment.excerpt() == null));
        verifyNoMoreInteractions(after.decision(), after.workItems());
        assertThat(lookups).as("one each to summarise, store and judge").hasSize(3);

        capture("team-a", "Second");

        usedOnlyFor(after, "team-a", "Second");
        verify(after.workItems()).comment(any(), argThat(comment -> comment.excerpt() != null));
        verify(before.workItems()).comment(any(), any());
    }

    @Test
    @DisplayName("Each pipeline is judged by its own thresholds")
    void eachPipelineHasItsOwnThresholds() {
        pipelines.putAll(Map.of("team-a", providers("a"), "cautious", providers("b")));

        capture("team-a", "Stand-up");
        capture("cautious", "Stand-up");

        assertThat(bus.published())
                .filteredOn(ActionApplied.class::isInstance)
                .extracting("pipelineId")
                .containsExactly("team-a");
    }

    @Test
    @DisplayName("A meeting whose step has no provider fails, saying which setting, and the next one is handled")
    void aMissingProviderFailsOneMeeting() {
        var all = providers("all");

        pipelines.put(
                "team-a",
                new ProviderSet(null, null, all.knowledge(), all.decision(), all.workItems(), all.settings()));
        assertThatThrownBy(() -> capture("team-a", "No LLM")).hasMessageContaining("CKA_PROVIDER_LLM is none");
        pipelines.put(
                "team-a", new ProviderSet(null, all.llm(), null, all.decision(), all.workItems(), all.settings()));
        assertThatThrownBy(() -> capture("team-a", "No store")).hasMessageContaining("CKA_PROVIDER_KNOWLEDGE is none");
        pipelines.put(
                "team-a", new ProviderSet(null, all.llm(), all.knowledge(), null, all.workItems(), all.settings()));
        assertThatThrownBy(() -> capture("team-a", "No judge")).hasMessageContaining("CKA_PROVIDER_DECISION is none");
        pipelines.put(
                "team-a", new ProviderSet(null, all.llm(), all.knowledge(), all.decision(), null, all.settings()));
        assertThatThrownBy(() -> capture("team-a", "No tracker")).hasMessageContaining("CKA_PROVIDER_WORKITEM is none");
        // Gone by the time its meeting is stored.
        when(all.knowledge().store(any(), any(), any())).thenAnswer(_ -> {
            pipelines.remove("team-a");
            return PageReference.builder().id("a").location("a").build();
        });
        pipelines.put("team-a", all);
        assertThatThrownBy(() -> capture("team-a", "No pipeline")).hasMessageContaining("no pipeline called team-a");
        // A person can read why in the decision history, once there is a chain to judge.
        assertThat(audited).extracting(AuditEntry::step).containsOnly(AuditStep.JUDGING_FAILED);
        assertThat(audited)
                .extracting(AuditEntry::detail)
                .satisfiesExactly(
                        decision -> assertThat(decision).contains("CKA_PROVIDER_DECISION is none"),
                        tracker -> assertThat(tracker).contains("CKA_PROVIDER_WORKITEM is none"),
                        pipeline -> assertThat(pipeline).contains("no pipeline called team-a"));

        var next = providers("next");
        pipelines.put("team-a", next);
        capture("team-a", "All there");
        usedOnlyFor(next, "team-a", "All there");
    }

    @Test
    @DisplayName("A meeting whose step names an unknown provider fails, saying why, and the next one is handled")
    void anUnknownProviderFailsOneMeeting() {
        var all = providers("all");
        for (var set : List.of(
                new ProviderSet(
                        null,
                        unknown(LlmProvider.class),
                        all.knowledge(),
                        all.decision(),
                        all.workItems(),
                        all.settings()),
                new ProviderSet(
                        null,
                        all.llm(),
                        unknown(KnowledgeProvider.class),
                        all.decision(),
                        all.workItems(),
                        all.settings()),
                new ProviderSet(
                        null,
                        all.llm(),
                        all.knowledge(),
                        unknown(DecisionProvider.class),
                        all.workItems(),
                        all.settings()),
                new ProviderSet(
                        null,
                        all.llm(),
                        all.knowledge(),
                        all.decision(),
                        unknown(WorkItemProvider.class),
                        all.settings()))) {
            pipelines.put("team-a", set);
            assertThatThrownBy(() -> capture("team-a", "Misspelt")).hasMessageContaining("no such provider");
        }
        assertThat(audited)
                .hasSize(2)
                .allSatisfy(entry -> assertThat(entry.detail()).contains("no such provider"));

        var next = providers("next");
        pipelines.put("team-a", next);
        capture("team-a", "Corrected");
        usedOnlyFor(next, "team-a", "Corrected");
    }

    private static <P extends Provider> P unknown(Class<P> type) {
        return UnknownProvider.of(type, "no such provider");
    }

    private ProviderSet current(String pipelineId) {
        lookups.add(pipelineId);
        var set = pipelines.get(pipelineId);
        if (set == null) {
            throw new IllegalStateException("There is no pipeline called " + pipelineId);
        }
        return set;
    }

    private void capture(String pipeline, String title) {
        bus.publish(ContentCaptured.builder()
                .pipelineId(pipeline)
                .chainId(ChainId.next())
                .content(meeting(title))
                .build());
    }

    /** Each of the four did its one job, for this meeting and no other. */
    private static void usedOnlyFor(ProviderSet set, String pipeline, String title) {
        verify(set.llm()).summarise(meeting(title));
        verify(set.knowledge()).store(eq(pipeline), eq(meeting(title)), any());
        verify(set.workItems())
                .comment(eq("142"), argThat(comment -> comment.meeting().equals(title)));
        verify(set.workItems()).candidatePool();
        verify(set.workItems()).tracker();
        verify(set.decision()).scoreMentions(eq(meeting(title).transcript()), any());
        verify(set.decision()).requestedChange(any(), any());
        verifyNoMoreInteractions(set.llm(), set.knowledge(), set.decision(), set.workItems());
    }

    private static CapturedContent meeting(String title) {
        return CapturedContent.builder()
                .sourceUri("memory://" + title)
                .title(title)
                .contentType("Stand-up")
                .transcript("Tom: for the rubber duck, close 142.")
                .build();
    }

    /** Four stand-ins that are sure of ticket 142. */
    private static ProviderSet providers(String name) {
        var set = new ProviderSet(
                null,
                mock(LlmProvider.class),
                mock(KnowledgeProvider.class),
                mock(DecisionProvider.class),
                mock(WorkItemProvider.class),
                TestSettings.rules(10, false));
        when(set.llm().summarise(any())).thenReturn(summary(name));
        when(set.knowledge().store(any(), any(), any()))
                .thenReturn(PageReference.builder().id(name).location(name).build());
        when(set.workItems().candidatePool())
                .thenReturn(List.of(WorkItem.builder()
                        .id("142")
                        .title("Login")
                        .type(WorkItemType.BUG)
                        .providerTypeName("Issue")
                        .build()));
        when(set.decision().scoreMentions(any(), any())).thenReturn(sureOf142(name));
        return set;
    }

    private static Summary summary(String by) {
        return Summary.builder()
                .text(by)
                .producedBy(new Provenance(by, by))
                .promptVersion(1)
                .build();
    }

    private static MentionScores sureOf142(String by) {
        return MentionScores.builder()
                .byWorkItemId(Map.of("142", 0.95))
                .notListed(0.0)
                .scoredBy(new Provenance(by, by))
                .build();
    }
}

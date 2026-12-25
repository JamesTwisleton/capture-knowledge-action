package com.cka.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cka.core.CapturedContent;
import com.cka.core.MentionScores;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.core.Thresholds;
import com.cka.pipeline.FailedSteps;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderSet;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.ContentListener;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.decision.SqlThresholds;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.knowledge.KnowledgeProvider.StoredTitles;
import com.cka.provider.llm.LlmProvider;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.workitem.WorkItemProvider;
import com.cka.testsupport.InMemoryEventBus;
import com.cka.testsupport.TestSettings;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ContextConsumer;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;

@ExtendWith(OutputCaptureExtension.class)
@DisplayName("The pipeline is assembled so that nothing captured goes unheard")
class PipelineConfigurationTest {

    private static final CapturedContent RETRO = CapturedContent.builder()
            .sourceUri("https://drive.test/retro")
            .title("Retro")
            .contentType("Retro")
            .transcript("Priya: #142 is merged.")
            .build();

    private final ContentListener listener = mock(ContentListener.class);
    private ContentListener listening = listener;
    private Runnable changed;
    private final CapturedItems captured = mock(CapturedItems.class);
    private final LlmProvider llm = mock(LlmProvider.class);
    private KnowledgeProvider vault = mock(KnowledgeProvider.class);
    private final DecisionProvider decision = mock(DecisionProvider.class);
    private final SqlThresholds thresholds = mock(SqlThresholds.class);

    @Test
    @DisplayName("A meeting captured the moment capture starts is summarised, stored and judged")
    void aMeetingCapturedAtOnceIsStored() {
        // A folder that already holds a finished meeting hands it on in the first poll. Capture
        // starting before the other stages published it to nobody.
        Mockito.doAnswer(call -> {
                    call.<Consumer<CapturedContent>>getArgument(0).accept(RETRO);
                    return null;
                })
                .when(listener)
                .listen(any());
        var summary = Summary.builder()
                .text("Done.")
                .producedBy(Provenance.builder().provider("test").model("test").build())
                .promptVersion(1)
                .build();
        when(llm.summarise(any())).thenReturn(summary);
        when(vault.store(any(), any(), any()))
                .thenReturn(PageReference.builder().id("a").location("b").build());

        when(thresholds.current("default"))
                .thenReturn(Thresholds.builder()
                        .mention(0.9)
                        .mentionFloor(0.5)
                        .close(0.9)
                        .build());
        when(decision.scoreMentions(any(), any()))
                .thenReturn(MentionScores.builder()
                        .byWorkItemId(Map.of())
                        .notListed(0.0)
                        .scoredBy(summary.producedBy())
                        .build());

        started(true, _ -> {
            verify(vault).store("default", RETRO, summary);
            verify(decision).scoreMentions(RETRO.transcript(), List.of());
        });
    }

    @Test
    @DisplayName("A deleted note is captured again when that is switched on")
    void aDeletedNoteIsCapturedAgainWhenSwitchedOn() {
        aDeletedNote();

        started(true, _ -> verify(captured, timeout(5_000).atLeastOnce()).forget("Deleted"));
    }

    @Test
    @DisplayName("Switched off, stored meetings are still confirmed and deleted ones left alone")
    void switchedOffStoredMeetingsAreStillConfirmed() {
        aDeletedNote();

        started(false, _ -> {
            verify(captured, timeout(5_000).atLeast(2)).confirmStored("Stored");
            verify(captured, never()).forget(any());
        });
    }

    @Test
    @DisplayName("The check for deleted notes asks for the store each time, and does without one (T25)")
    void theStoreInUse(CapturedOutput log) {
        aDeletedNote();
        var other = mock(KnowledgeProvider.class);
        when(other.storedTitles("default")).thenReturn(new StoredTitles(Set.of("Stored"), true));

        started(false, _ -> {
            verify(vault, timeout(5_000).atLeastOnce()).storedTitles("default");
            vault = null;
            Mockito.clearInvocations(captured);
            verify(captured, timeout(5_000).atLeast(3)).allTitles();
            assertThat(log).doesNotContain("Could not reconcile");
            vault = other;
            verify(other, timeout(5_000).atLeastOnce()).storedTitles("default");
        });
    }

    @Test
    @DisplayName("Closing the application stops the checking")
    void closingTheApplicationStopsTheChecking() throws InterruptedException {
        aDeletedNote();
        started(true, _ -> verify(captured, timeout(5_000).atLeastOnce()).forget("Deleted"));
        // The context is closed once started returns.
        Mockito.clearInvocations(captured);

        Thread.sleep(200);

        verify(captured, never()).allTitles();
    }

    @Test
    @DisplayName("Capture goes over to a new folder and lets go of the old one, and can be switched on and off (T25)")
    void captureFollowsAChange() {
        var another = mock(ContentListener.class);
        started(false, _ -> {
            verify(listener).listen(any());
            changed.run();
            verify(listener, never()).stop();

            listening = another;
            changed.run();
            var order = Mockito.inOrder(listener, another);
            order.verify(listener).stop();
            order.verify(another).listen(any());

            listening = null;
            changed.run();
            verify(another).stop();

            listening = another;
            changed.run();
            verify(another, Mockito.times(2)).listen(any());
        });
        verify(another, Mockito.times(2)).stop(); // The second when CKA closed.
        verify(listener).listen(any());
    }

    private void aDeletedNote() {
        when(captured.allTitles()).thenReturn(Set.of("Deleted", "Stored"));
        when(captured.confirmedStored()).thenReturn(Set.of("Deleted"));
        when(vault.storedTitles("default")).thenReturn(new StoredTitles(Set.of("Stored"), true));
    }

    private void started(boolean recapture, ContextConsumer<ConfigurableApplicationContext> check) {
        new ApplicationContextRunner()
                .withInitializer(context ->
                        context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
                .withUserConfiguration(PipelineConfiguration.class)
                .withPropertyValues(
                        "cka.capture.recapture-deleted-notes=" + recapture, "cka.capture.poll-interval=20ms")
                .withBean(EventBus.class, InMemoryEventBus::new)
                .withBean(CapturedItems.class, () -> captured)
                .withBean(
                        PipelineProviders.class,
                        () -> new Changing(() -> new ProviderSet(
                                listening,
                                llm,
                                vault,
                                decision,
                                mock(WorkItemProvider.class),
                                TestSettings.rules("", 10, false))))
                .withBean(AuditStore.class, () -> mock(AuditStore.class))
                .withBean(TriageStore.class, () -> mock(TriageStore.class))
                .withBean(SqlThresholds.class, () -> thresholds)
                .withBean(FailedSteps.class, () -> new FailedSteps("default", null, null, null, null, null))
                .withBean(Clock.class, Clock::systemUTC)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var application = context.getSourceApplicationContext(ConfigurableApplicationContext.class);
                    application.publishEvent(new ApplicationReadyEvent(
                            new SpringApplication(), new String[0], application, Duration.ZERO));
                    check.accept(application);
                });
    }

    private class Changing implements PipelineProviders {

        private final Supplier<ProviderSet> using;

        Changing(Supplier<ProviderSet> using) {
            this.using = using;
        }

        @Override
        public ProviderSet current(String pipelineId) {
            return using.get();
        }

        @Override
        public void onEachChange(Runnable before, Runnable after) {
            changed = after;
            PipelineProviders.super.onEachChange(before, after);
        }
    }
}

package com.cka.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.cka.core.event.KnowledgeStored;
import com.cka.core.event.PipelineEvent;
import com.cka.pipeline.FailedSteps;
import com.cka.pipeline.MeetingDeletion;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderSet;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.decision.SqlThresholds;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.llm.LlmProvider;
import com.cka.provider.triage.DeletedMeetings;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.workitem.CommentPolicy;
import com.cka.provider.workitem.WorkItemProvider;
import java.time.Clock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
@DisplayName("A stage starts only with its providers, and the log names one that is missing (T08)")
class ActionStageProvidersTest {

    @ParameterizedTest
    @DisplayName("Without one of them it does not listen, and says which")
    @ValueSource(strings = {"cka.provider.decision", "cka.provider.workitem", "cka.provider.audit"})
    void withoutOneOfThemItDoesNotListen(String missing, CapturedOutput output) {
        var bus = mock(EventBus.class);
        var runner = pipelineOn(
                bus,
                new ProviderSet(
                        null,
                        null,
                        missing.equals("cka.provider.decision") ? null : mock(DecisionProvider.class),
                        missing.equals("cka.provider.workitem") ? null : mock(WorkItemProvider.class)));
        if (!missing.equals("cka.provider.audit")) {
            runner = runner.withBean(AuditStore.class, () -> mock(AuditStore.class));
        }

        runner.run(context -> context.publishEvent(mock(ApplicationReadyEvent.class)));

        verify(bus, never()).subscribe(any(), eq(KnowledgeStored.class), any());
        // The triage list is kept whatever is missing. The audit trail listens to every event too.
        verify(bus, times(missing.equals("cka.provider.audit") ? 1 : 2))
                .subscribe(any(), eq(PipelineEvent.class), any());
        assertThat(output).contains("Action stage not started: no provider (" + missing + ")");
    }

    @ParameterizedTest
    @DisplayName("The other stages need one provider each, and one without it does not stop the next")
    @CsvSource({"cka.provider.knowledge, Knowledge, Summarise", "cka.provider.llm, Summarise, Knowledge"})
    void eachOtherStageNeedsItsOwnProvider(String missing, String off, String on, CapturedOutput output) {
        var only = missing.equals("cka.provider.llm")
                ? new ProviderSet(null, mock(KnowledgeProvider.class), null, null)
                : new ProviderSet(mock(LlmProvider.class), null, null, null);

        pipelineOn(mock(EventBus.class), only).run(context -> context.publishEvent(mock(ApplicationReadyEvent.class)));

        assertThat(output)
                .contains(on + " stage listening")
                .contains(off + " stage not started: no provider (" + missing + ")");
    }

    private static ApplicationContextRunner pipelineOn(EventBus bus, ProviderSet providers) {
        return new ApplicationContextRunner()
                // Boot's own conversions, which read "60s" as a Duration.
                .withInitializer(context ->
                        context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
                .withUserConfiguration(PipelineConfiguration.class)
                .withPropertyValues(
                        "cka.capture.recapture-deleted-notes=false",
                        "cka.capture.poll-interval=60s",
                        "cka.decision.trigger-phrase=",
                        "cka.decision.max-automatic-comments=10")
                .withBean(EventBus.class, () -> bus)
                .withBean(PipelineProviders.class, () -> _ -> providers)
                .withBean(CapturedItems.class, () -> mock(CapturedItems.class))
                .withBean(TriageStore.class, () -> mock(TriageStore.class))
                .withBean(SqlThresholds.class, () -> mock(SqlThresholds.class))
                .withBean(CommentPolicy.class, () -> new CommentPolicy(false))
                .withBean(FailedSteps.class, () -> new FailedSteps("default", null, null, null, null, null))
                .withBean(
                        MeetingDeletion.class,
                        () -> new MeetingDeletion("default", mock(DeletedMeetings.class), null, null, null))
                .withBean(Clock.class, Clock::systemUTC);
    }
}

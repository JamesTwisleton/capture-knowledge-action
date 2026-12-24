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
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.decision.SqlThresholds;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.workitem.CommentPolicy;
import com.cka.provider.workitem.WorkItemProvider;
import java.time.Clock;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
@DisplayName("The Action stage needs three providers, and the log names one that is missing (T08)")
class ActionStageProvidersTest {

    private static final Map<String, Class<?>> PROVIDERS = Map.of(
            "cka.provider.decision", DecisionProvider.class,
            "cka.provider.workitem", WorkItemProvider.class,
            "cka.provider.audit", AuditStore.class);

    @ParameterizedTest
    @DisplayName("Without one of them it does not listen, and says which")
    @ValueSource(strings = {"cka.provider.decision", "cka.provider.workitem", "cka.provider.audit"})
    void withoutOneOfThemItDoesNotListen(String missing, CapturedOutput output) {
        var bus = mock(EventBus.class);
        var runner = new ApplicationContextRunner()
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
                .withBean(CapturedItems.class, () -> mock(CapturedItems.class))
                .withBean(TriageStore.class, () -> mock(TriageStore.class))
                .withBean(SqlThresholds.class, () -> mock(SqlThresholds.class))
                .withBean(CommentPolicy.class, () -> new CommentPolicy(false))
                .withBean(FailedSteps.class, () -> new FailedSteps("default", null, null, null, null, null))
                .withBean(Clock.class, Clock::systemUTC);
        for (var provider : PROVIDERS.entrySet()) {
            if (!provider.getKey().equals(missing)) {
                runner = withMock(runner, provider.getValue());
            }
        }

        runner.run(context -> context.publishEvent(mock(ApplicationReadyEvent.class)));

        verify(bus, never()).subscribe(any(), eq(KnowledgeStored.class), any());
        // The triage list is kept whatever is missing. The audit trail listens to every event too.
        verify(bus, times(missing.equals("cka.provider.audit") ? 1 : 2))
                .subscribe(any(), eq(PipelineEvent.class), any());
        assertThat(output).contains("Action stage not started: no provider (" + missing + ")");
    }

    private static <T> ApplicationContextRunner withMock(ApplicationContextRunner runner, Class<T> type) {
        return runner.withBean(type, () -> mock(type));
    }
}

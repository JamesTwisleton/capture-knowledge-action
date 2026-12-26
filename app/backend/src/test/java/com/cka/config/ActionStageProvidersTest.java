package com.cka.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cka.core.event.ContentCaptured;
import com.cka.core.event.ContentSummarised;
import com.cka.core.event.KnowledgeStored;
import com.cka.core.event.PipelineEvent;
import com.cka.pipeline.FailedSteps;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderSet;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.decision.SqlThresholds;
import com.cka.provider.decision.questions.OtherQuestionProvider;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.llm.LlmProvider;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.workitem.WorkItemProvider;
import com.cka.testsupport.TestSettings;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;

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
                        null,
                        missing.equals("cka.provider.decision") ? null : mock(DecisionProvider.class),
                        missing.equals("cka.provider.workitem") ? null : mock(WorkItemProvider.class),
                        TestSettings.rules(10, false)));
        if (!missing.equals("cka.provider.audit")) {
            runner = runner.withBean(AuditStore.class, () -> mock(AuditStore.class));
        }

        runner.run(context -> ready(context));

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
                ? new ProviderSet(null, null, mock(KnowledgeProvider.class), null, null, TestSettings.rules(10, false))
                : new ProviderSet(null, mock(LlmProvider.class), null, null, null, TestSettings.rules(10, false));

        pipelineOn(mock(EventBus.class), only).run(context -> ready(context));

        assertThat(output)
                .contains(on + " stage listening")
                .contains(off + " stage not started: no provider (" + missing + ")");
    }

    @Test
    @DisplayName(
            "After a change a stage that has its providers now starts, once, and the other provider is found again")
    void afterAChange() {
        var bus = mock(EventBus.class);
        var failed = mock(FailedSteps.class);
        when(failed.remembering(bus)).thenReturn(bus);
        var using = new AtomicReference<>(new ProviderSet(null, null, null, null, null, TestSettings.rules(10, false)));
        var change = new AtomicReference<Runnable>();
        var providers = new PipelineProviders() {
            @Override
            public ProviderSet current(String pipelineId) {
                return using.get();
            }

            @Override
            public void onEachChange(Runnable listener, Runnable after) {
                listener.run();
                change.set(listener);
            }
        };

        pipelineOn(bus, null)
                .withAllowBeanDefinitionOverriding(true)
                .withBean(PipelineProviders.class, () -> providers)
                .withBean(FailedSteps.class, () -> failed)
                .withBean(OtherQuestionProvider.class, () -> mock(OtherQuestionProvider.class))
                .withBean(AuditStore.class, () -> mock(AuditStore.class))
                .run(context -> {
                    ready(context);
                    verify(bus, never()).subscribe(any(), eq(KnowledgeStored.class), any());

                    using.set(new ProviderSet(
                            null,
                            mock(LlmProvider.class),
                            mock(KnowledgeProvider.class),
                            mock(DecisionProvider.class),
                            mock(WorkItemProvider.class),
                            TestSettings.rules(10, false)));
                    change.get().run();
                    change.get().run();
                    for (var event : List.of(ContentCaptured.class, ContentSummarised.class, KnowledgeStored.class)) {
                        verify(bus, times(1)).subscribe(any(), eq(event), any());
                    }
                    verify(failed, times(3)).useInstead(any());
                });
    }

    private static ApplicationContextRunner pipelineOn(EventBus bus, ProviderSet providers) {
        return new ApplicationContextRunner()
                // Boot's own conversions, which read "60s" as a Duration.
                .withInitializer(context ->
                        context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
                .withUserConfiguration(PipelineConfiguration.class)
                .withPropertyValues("cka.capture.recapture-deleted-notes=false", "cka.capture.poll-interval=60s")
                .withBean(EventBus.class, () -> bus)
                .withBean(PipelineProviders.class, () -> _ -> providers)
                .withBean(CapturedItems.class, () -> mock(CapturedItems.class))
                .withBean(TriageStore.class, () -> mock(TriageStore.class))
                .withBean(SqlThresholds.class, () -> mock(SqlThresholds.class))
                .withBean(FailedSteps.class, () -> new FailedSteps("default", null, null, null, null, null))
                .withBean(Clock.class, Clock::systemUTC);
    }

    private static void ready(AssertableApplicationContext context) {
        var event = mock(ApplicationReadyEvent.class);
        when(event.getApplicationContext())
                .thenReturn(context.getSourceApplicationContext(ConfigurableApplicationContext.class));
        context.publishEvent(event);
    }
}

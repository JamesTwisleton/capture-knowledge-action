package com.cka.pipeline;

import com.cka.core.event.ContentCaptured;
import com.cka.core.event.ContentSummarised;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderSet;
import com.cka.provider.eventbus.EventBus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** Knowledge, first half: content captured in, content summarised out. */
@Slf4j
@RequiredArgsConstructor
public class SummariseStage {

    private final PipelineProviders providers;
    private final EventBus bus;

    public void start() {
        bus.subscribe("summarise", ContentCaptured.class, captured -> {
            var llm = ProviderSet.required(
                    providers.current(captured.pipelineId()).llm(), "CKA_PROVIDER_LLM");
            var summary = llm.summarise(captured.content());
            // The model and prompt version are what the audit chain records, so a reader can
            // match a line here against an entry there without opening the database.
            log.info(
                    "Summarised with prompt v{} via {}/{} — {} characters [chain {}]",
                    summary.promptVersion(),
                    summary.producedBy().provider(),
                    summary.producedBy().model(),
                    summary.text().length(),
                    captured.chainId());
            EventBus.handOver(
                    bus,
                    ContentSummarised.builder()
                            .pipelineId(captured.pipelineId())
                            .chainId(captured.chainId())
                            .content(captured.content())
                            .summary(summary)
                            .build());
        });
    }
}

package com.cka.provider.llm;

import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import io.micrometer.core.instrument.Metrics;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Counts and times calls to a model, and the tokens used (T27). The labels are the vendor and a kind of error,
 * never the model's name: that is typed by a person, who may have pasted a key there.
 */
public final class ModelCalls implements ChatModelListener {

    public static final String NO_ERROR = "none";

    private static final Object STARTED = new Object();

    @Override
    public void onRequest(ChatModelRequestContext call) {
        call.attributes().put(STARTED, System.nanoTime());
    }

    @Override
    public void onResponse(ChatModelResponseContext call) {
        var response = call.chatResponse();
        var end = Optional.ofNullable(response.finishReason()).orElse(FinishReason.STOP);
        var used = Optional.ofNullable(response.tokenUsage());
        record(
                call.modelProvider().name().toLowerCase(Locale.ROOT),
                // A refusal, or an answer that was cut off, is paid for and cannot be used.
                end == FinishReason.STOP ? NO_ERROR : end.name(),
                took(call.attributes()),
                used.map(TokenUsage::inputTokenCount).orElse(null),
                used.map(TokenUsage::outputTokenCount).orElse(null));
    }

    @Override
    public void onError(ChatModelErrorContext call) {
        record(
                call.modelProvider().name().toLowerCase(Locale.ROOT),
                call.error().getClass().getSimpleName(),
                took(call.attributes()),
                null,
                null);
    }

    private static Duration took(Map<Object, Object> attributes) {
        return Duration.ofNanos(System.nanoTime() - (long) attributes.get(STARTED));
    }

    /**
     * @param error        a kind, never a message, or {@link #NO_ERROR}
     * @param inputTokens  {@code null} if the vendor did not say, as with {@code outputTokens}
     */
    public static void record(String vendor, String error, Duration took, Integer inputTokens, Integer outputTokens) {
        Metrics.timer("cka.model.calls", "vendor", vendor, "error", error).record(took);
        count(vendor, "input", inputTokens);
        count(vendor, "output", outputTokens);
    }

    private static void count(String vendor, String direction, Integer tokens) {
        if (tokens != null) {
            Metrics.counter("cka.model.tokens", "vendor", vendor, "direction", direction)
                    .increment(tokens);
        }
    }
}

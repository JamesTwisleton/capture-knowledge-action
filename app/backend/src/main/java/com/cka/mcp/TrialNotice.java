package com.cka.mcp;

import com.cka.provider.triage.TrialStore;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Has every tool say that trial mode is on (T28), in its answer and beside an error. Done to the tools as Spring
 * AI has built them, so that no tool can forget.
 */
@Component
class TrialNotice implements BeanPostProcessor {

    static final String FIELD = "trialMode";

    private static final TypeReference<LinkedHashMap<String, Object>> OBJECT = new TypeReference<>() {};

    /** Asked for only when a tool is called, or the database would be opened before CKA's own settings are ready. */
    private final ObjectProvider<TrialStore> trial;

    private final JsonMapper json = new JsonMapper();

    TrialNotice(ObjectProvider<TrialStore> trial) {
        this.trial = trial;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String name) {
        return bean instanceof List<?> tools && !tools.isEmpty() && tools.getFirst() instanceof SyncToolSpecification
                ? tools.stream()
                        .map(tool -> speaking((SyncToolSpecification) tool))
                        .toList()
                : bean;
    }

    private SyncToolSpecification speaking(SyncToolSpecification tool) {
        return new SyncToolSpecification(withTheField(tool.tool()), (context, request) -> {
            var answer = tool.callHandler().apply(context, request);
            var mode = trial.getObject().mode();
            return mode.on()
                    ? withTheNotice(answer, mode.why() + ": CKA records what it would do, and changes no ticket.")
                    : answer;
        });
    }

    @SuppressWarnings("unchecked")
    private static Tool withTheField(Tool tool) {
        var schema = new LinkedHashMap<>(tool.outputSchema());
        var fields = new LinkedHashMap<>((Map<String, Object>) schema.get("properties"));
        fields.put(FIELD, Map.of("type", "string", "description", "Only there while trial mode is on. Tell the user."));
        schema.put("properties", fields);
        return new Tool(
                tool.name(),
                tool.title(),
                tool.description(),
                tool.inputSchema(),
                schema,
                tool.annotations(),
                tool.meta());
    }

    private CallToolResult withTheNotice(CallToolResult answer, String notice) {
        var words = new ArrayList<>(answer.content());
        words.add(new io.modelcontextprotocol.spec.McpSchema.TextContent(notice));
        var fields = answer.structuredContent() == null ? null : json.convertValue(answer.structuredContent(), OBJECT);
        if (fields != null) {
            fields.put(FIELD, notice);
        }
        return new CallToolResult(words, answer.isError(), fields, answer.meta());
    }
}

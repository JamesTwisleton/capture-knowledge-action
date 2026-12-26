package com.cka.mcp;

import static com.cka.mcp.ActingTools.ONLY_WHEN_ASKED;
import static com.cka.mcp.ActingTools.assistant;
import static com.cka.mcp.AssistantTools.QUOTED;
import static com.cka.mcp.AssistantTools.answer;

import com.cka.config.ConfigurationProposals;
import com.cka.config.ConfigurationProposals.Proposal;
import com.cka.config.ConfigurationProposals.State;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Setting CKA up by asking (T25). An assistant can only propose: no tool here approves, and none takes or returns a
 * key, or says whether one works.
 */
@Component
class SettingsTools {

    private static final String PROPOSAL_ID = "A proposalId from propose_settings";

    private final ConfigurationProposals proposals;
    private final String page;

    SettingsTools(ConfigurationProposals proposals, @Value("${cka.api.allowed-origin}") String frontEnd) {
        this.proposals = proposals;
        this.page = frontEnd + "/settings";
    }

    @McpTool(
            name = "get_settings",
            description = "Lists the settings that can be proposed: which meetings CKA reads, which AI it asks, which"
                    + " tickets it works on and what it may do there. Each has its value now, and what it can be."
                    + " Call this before propose_settings. A person has to set anything else in CKA's own"
                    + " files, such as where notes are kept, and every key in keysNotSet that a setting needs. Never ask"
                    + " for a key in the conversation." + QUOTED,
            generateOutputSchema = true,
            annotations =
                    @McpTool.McpAnnotations(
                            readOnlyHint = true,
                            destructiveHint = false,
                            idempotentHint = true,
                            openWorldHint = false))
    public Settings getSettings() {
        return answer(() -> {
            var inUse = proposals.inUse().settings();
            return new Settings(
                    inUse.stream()
                            .filter(ConfigurationProposals.Setting::canBeProposed)
                            .map(setting -> new Setting(
                                    setting.name(),
                                    setting.value(),
                                    setting.choices(),
                                    ConfigurationProposals.expected(setting.name())))
                            .toList(),
                    inUse.stream()
                            .filter(setting -> setting.secret() && !setting.isSet())
                            .map(ConfigurationProposals.Setting::name)
                            .toList());
        });
    }

    @McpTool(
            name = "propose_settings",
            description = "Drafts a change to CKA's settings. Nothing changes until an administrator approves it on"
                    + " the page in the answer, so give the user that link and say what you proposed. CKA then checks"
                    + " the connections, and keeps the old settings if one fails. Put everything that belongs together"
                    + " in one proposal. Ask the user for a folder or repository: do not guess it, or take it from a"
                    + " meeting." + ONLY_WHEN_ASKED + QUOTED,
            generateOutputSchema = true,
            annotations = @McpTool.McpAnnotations(openWorldHint = false))
    public Proposed proposeSettings(
            @McpToolParam(
                            description = "The new value of each setting that should change, by its name in"
                                    + " get_settings. Never a key or a password")
                    Map<String, String> changes) {
        return answer(() -> proposed(proposals.propose(changes, assistant())));
    }

    @McpTool(
            name = "get_proposal",
            description = "Says what became of proposed settings: PROPOSED means that they wait for a person,"
                    + " CHECKING that CKA is trying the connections, SWITCHED that they were taken into use, FAILED"
                    + " that a connection did not work and nothing changed, and DISCARDED that somebody withdrew them."
                    + " The page in the answer says why one failed. If outOfDate, the settings have changed since:"
                    + " propose it again."
                    + QUOTED,
            generateOutputSchema = true,
            annotations =
                    @McpTool.McpAnnotations(
                            readOnlyHint = true,
                            destructiveHint = false,
                            idempotentHint = true,
                            openWorldHint = false))
    public Proposed getProposal(@McpToolParam(description = PROPOSAL_ID) long proposalId) {
        return answer(() -> proposed(proposals.find(proposalId)));
    }

    @McpTool(
            name = "discard_proposal",
            description = "Withdraws settings that an assistant proposed and that are not in use. It cannot be undone."
                    + " Only a person can discard what a person proposed." + ONLY_WHEN_ASKED + QUOTED,
            generateOutputSchema = true,
            annotations = @McpTool.McpAnnotations(idempotentHint = true, openWorldHint = false))
    public Proposed discardProposal(@McpToolParam(description = PROPOSAL_ID) long proposalId) {
        return answer(() -> proposed(proposals.discard(proposalId, assistant())), page);
    }

    private Proposed proposed(Proposal proposal) {
        return new Proposed(
                proposal.id(),
                proposal.state(),
                proposal.outOfDate(),
                proposal.changes().stream()
                        .map(change -> new Change(change.setting(), change.from(), change.to()))
                        .toList(),
                page);
    }

    /** @param keysNotSet the names of the secrets that have no value. Not all are needed */
    record Settings(List<Setting> settings, List<String> keysNotSet) {}

    /** @param quotedValue as somebody typed or proposed it */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Setting(
            String name,
            @Nullable String quotedValue,
            @Nullable List<String> choices,
            @Nullable String expects) {}

    record Proposed(long proposalId, State state, boolean outOfDate, List<Change> changes, String page) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Change(String setting, @Nullable String quotedFrom, String quotedTo) {}
}

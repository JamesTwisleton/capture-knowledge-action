package com.cka.mcp;

import com.cka.config.PipelineConfiguration;
import com.cka.pipeline.FailedSteps;
import com.cka.provider.PipelineProviders;
import com.cka.provider.ProviderSet;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.UnstoredCapture;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** What somebody's own assistant can ask CKA (T18). The descriptions are how it picks a tool. */
@Slf4j
@Component
@RequiredArgsConstructor
class AssistantTools {

    private final CapturedItems captured;
    private final FailedSteps failed;
    private final PipelineProviders providers;

    @McpTool(
            name = "list_failures",
            description = "Lists meetings CKA captured but has not seen a note for, with when each was captured, and"
                    + " which of them are known to have failed. Another recent one may still be being summarised;"
                    + " another old one probably failed, or summarising was switched off. Use it when somebody asks"
                    + " why a meeting is missing. It does not cover a meeting whose note was written, and which"
                    + " failed later or had its note deleted, so an empty list does not mean that nothing went wrong.",
            generateOutputSchema = true,
            annotations =
                    @McpTool.McpAnnotations(
                            readOnlyHint = true,
                            destructiveHint = false,
                            idempotentHint = true,
                            openWorldHint = false))
    public Failures listFailures() {
        return answer(() -> {
            var unstored = captured.unstored();
            var failing = failed.unfinishedMeetings();
            return new Failures(
                    unstored,
                    unstored.stream()
                            .map(UnstoredCapture::title)
                            .filter(failing::contains)
                            .toList());
        });
    }

    @McpTool(
            name = "search_meeting_notes",
            description =
                    "Finds notes of meetings CKA captured whose title contains some text, ignoring case. It searches titles only,"
                            + " not what was said. Use it to check whether a meeting has a note.",
            generateOutputSchema = true,
            annotations =
                    @McpTool.McpAnnotations(
                            readOnlyHint = true,
                            destructiveHint = false,
                            idempotentHint = true,
                            openWorldHint = false))
    public Notes searchMeetingNotes(
            @McpToolParam(
                            description =
                                    "Part of the title, such as \"refinement\". Google Meet writes dates as 2026/12/22")
                    String title) {
        var wanted = title.toLowerCase(Locale.ROOT);
        return answer(() -> {
            // People keep notes of their own in the same place, and those are not the assistant's to see.
            var meetings = captured.allTitles();
            if (meetings.isEmpty()) {
                // Nothing to find, and the vault may not exist yet, which reading it would report as an error.
                return new Notes(List.of(), true);
            }
            var knowledge = ProviderSet.required(
                    providers.current(PipelineConfiguration.PIPELINE_ID).knowledge(), "cka.provider.knowledge");
            var stored = knowledge.storedTitles(PipelineConfiguration.PIPELINE_ID);
            return new Notes(
                    stored.titles().stream()
                            .filter(meetings::contains)
                            .filter(candidate ->
                                    candidate.toLowerCase(Locale.ROOT).contains(wanted))
                            .sorted()
                            .toList(),
                    stored.complete());
        });
    }

    /** An error's own message can hold a path or a query, and the assistant would be sent it. */
    private static <T> T answer(Supplier<T> question) {
        try {
            return question.get();
        } catch (RuntimeException e) {
            log.warn("Could not answer an assistant", e);
            throw new IllegalStateException("CKA could not answer. Its log says why.");
        }
    }

    record Failures(List<UnstoredCapture> meetingsWithoutNotes, List<String> failedTitles) {}

    /** @param everyNoteWasRead false when a note could not be read, so a missing title proves nothing */
    record Notes(List<String> titles, boolean everyNoteWasRead) {}
}

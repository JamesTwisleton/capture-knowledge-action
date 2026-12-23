package com.cka.mcp;

import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.UnstoredCapture;
import com.cka.provider.knowledge.KnowledgeProvider;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** What somebody's own assistant can ask CKA (T18). The descriptions are how it picks a tool. */
@Component
@RequiredArgsConstructor
class AssistantTools {

    private final CapturedItems captured;
    private final ObjectProvider<KnowledgeProvider> knowledge;

    @McpTool(
            name = "list_failures",
            description = "Lists meetings CKA captured but has no note for, with when each was captured. A recent one"
                    + " may still be being summarised; an old one has failed. Use it when somebody asks what"
                    + " went wrong, or why a meeting is missing.",
            generateOutputSchema = true,
            annotations =
                    @McpTool.McpAnnotations(
                            readOnlyHint = true,
                            destructiveHint = false,
                            idempotentHint = true,
                            openWorldHint = false))
    public Failures listFailures() {
        return new Failures(captured.unstored());
    }

    @McpTool(
            name = "search_meeting_notes",
            description = "Finds meeting notes whose title contains some text, ignoring case. It searches titles only,"
                    + " not what was said. Use it to check whether a meeting has a note.",
            generateOutputSchema = true,
            annotations =
                    @McpTool.McpAnnotations(
                            readOnlyHint = true,
                            destructiveHint = false,
                            idempotentHint = true,
                            openWorldHint = false))
    public Notes searchMeetingNotes(
            @McpToolParam(description = "Part of the title, such as \"refinement\" or \"2026-12\"") String title) {
        var stored = knowledge.getObject().storedTitles();
        var wanted = title.toLowerCase(Locale.ROOT);
        return new Notes(
                stored.titles().stream()
                        .filter(candidate -> candidate.toLowerCase(Locale.ROOT).contains(wanted))
                        .sorted()
                        .toList(),
                stored.complete());
    }

    record Failures(List<UnstoredCapture> meetingsWithoutNotes) {}

    /** @param everyNoteWasRead false when a note could not be read, so a missing title proves nothing */
    record Notes(List<String> titles, boolean everyNoteWasRead) {}
}

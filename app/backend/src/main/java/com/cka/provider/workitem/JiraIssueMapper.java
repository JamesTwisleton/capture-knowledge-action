package com.cka.provider.workitem;

import com.cka.core.WorkItem;
import com.cka.core.WorkItemType;
import com.cka.provider.workitem.JiraIssue.Category;
import com.cka.provider.workitem.JiraIssue.Fields;
import com.cka.provider.workitem.JiraIssue.Named;
import com.cka.provider.workitem.JiraIssue.Parent;
import com.cka.provider.workitem.JiraIssue.Status;
import java.util.Arrays;
import java.util.List;
import lombok.RequiredArgsConstructor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Jira's issue to the core's work item and back (PRD 7.9). */
@RequiredArgsConstructor
class JiraIssueMapper implements WorkItemMapper<JiraIssue> {

    /** Jira's own key for the category of every finished status, whatever a team calls the status. */
    private static final String DONE = "done";

    private static final JsonMapper JSON = new JsonMapper();

    private final String closeStatus;

    @Override
    public WorkItem toWorkItem(JiraIssue issue) {
        var fields = issue.fields();
        var type = fields.issuetype().name();
        return WorkItem.builder()
                .id(issue.key())
                .title(fields.summary())
                .description(
                        fields.description() == null || fields.description().isNull()
                                ? null
                                : text(fields.description()).strip())
                .type(Arrays.stream(WorkItemType.values())
                        .filter(generic -> generic.name().equalsIgnoreCase(type))
                        .findFirst()
                        .orElse(WorkItemType.OTHER))
                .providerTypeName(type)
                .parentId(fields.parent() == null ? null : fields.parent().key())
                .closed(isClosed(fields.status()))
                .build();
    }

    /** Without the description's formatting, which a work item does not hold. */
    @Override
    public JiraIssue toNative(WorkItem item) {
        return new JiraIssue(
                item.id(),
                new Fields(
                        item.title(),
                        item.description() == null
                                ? null
                                : JSON.valueToTree(JiraComment.document(
                                        List.of(JiraComment.paragraph(JiraComment.text(item.description()))))),
                        new Named(item.providerTypeName()),
                        item.parentId() == null ? null : new Parent(item.parentId()),
                        item.closed()
                                ? new Status(null, closeStatus, new Category(DONE))
                                : new Status(null, "To Do", new Category("new")),
                        null));
    }

    /** "Won't do" is finished too, and so is the status CKA closes with, whichever category that is in. */
    boolean isClosed(Status status) {
        return closeStatus.equalsIgnoreCase(status.name())
                || status.statusCategory() != null
                        && DONE.equals(status.statusCategory().key());
    }

    /** The words in a document, with each paragraph, heading and list item on a line of its own. */
    private static String text(JsonNode node) {
        var words = new StringBuilder(node.path("text").asString(""));
        // A mention, an emoji and a status keep their words here.
        words.append(node.path("attrs").path("text").asString(""));
        node.path("content").forEach(child -> words.append(text(child)));
        return switch (node.path("type").asString("")) {
            case "paragraph", "heading", "codeBlock", "hardBreak" ->
                words.append("\n").toString();
            default -> words.toString();
        };
    }
}

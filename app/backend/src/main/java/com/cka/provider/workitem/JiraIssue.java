package com.cka.provider.workitem;

import static java.util.Objects.requireNonNull;

import tools.jackson.databind.JsonNode;

/**
 * The parts of Jira's issue this provider reads.
 *
 * @param key its project's key and a number, for example CKA-142. It changes if the issue is moved
 */
record JiraIssue(String key, Fields fields) {

    JiraIssue {
        requireNonNull(key);
        requireNonNull(fields);
    }

    /** What to ask for: by default a search gives nothing but numbers. */
    static final String FIELDS = "summary,description,issuetype,parent,status,project";

    /**
     * @param description in the Atlassian Document Format, or {@code null}
     * @param parent      an epic, or the issue this is a subtask of; {@code null} otherwise
     */
    record Fields(
            String summary, JsonNode description, Named issuetype, Parent parent, Status status, Project project) {

        Fields {
            requireNonNull(issuetype);
            requireNonNull(status);
        }
    }

    record Named(String name) {}

    record Parent(String key) {}

    record Status(String id, String name, Category statusCategory) {}

    record Category(String key) {}

    record Project(String key, String projectTypeKey) {

        Project {
            requireNonNull(key);
        }
    }
}

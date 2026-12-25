package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cka.core.Decider;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("What CKA holds about its meetings")
class MeetingsTest {

    @Test
    @DisplayName("With no audit log configured, an assistant may read about no meeting")
    void noAuditLog() {
        var meetings = new Meetings("default", null, null, null, null, null, null, null);

        assertThatThrownBy(() -> meetings.readByAssistant(
                        List.of(UUID.randomUUID()), "read_meeting_note", Decider.assistantFor("local")))
                .hasMessageContaining("CKA_PROVIDER_AUDIT");
        meetings.readByAssistant(List.of(), "list_failures", Decider.assistantFor("local"));
    }
}

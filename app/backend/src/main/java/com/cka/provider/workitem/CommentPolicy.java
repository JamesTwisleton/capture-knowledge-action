package com.cka.provider.workitem;

import com.cka.core.ChainId;
import com.cka.core.Knowledge;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * What a comment may contain, whichever tracker it goes to. What was said is left out unless
 * {@code CKA_COMMENT_INCLUDE_EXCERPT} is on, because a ticket is often readable by more people
 * than were in the meeting.
 */
@Component
public class CommentPolicy {

    private final boolean includeExcerpt;

    public CommentPolicy(@Value("${cka.comment.include-excerpt}") boolean includeExcerpt) {
        this.includeExcerpt = includeExcerpt;
    }

    public MeetingComment comment(UUID chainId, Knowledge knowledge, String excerpt) {
        var content = knowledge.content();
        return comment(
                chainId, content.sourceId(), content.title(), knowledge.page().location(), excerpt);
    }

    /** For a comment a person accepted later, when only this much of the meeting is still to hand. */
    public MeetingComment comment(UUID chainId, String sourceId, String meeting, String pageLocation, String excerpt) {
        return MeetingComment.builder()
                .chainId(chainId)
                .sourceId(sourceId)
                .meeting(meeting)
                .capturedAt(Instant.ofEpochMilli(ChainId.capturedAtEpochMilli(chainId)))
                .pageLocation(pageLocation)
                .excerpt(includeExcerpt ? excerpt : null)
                .build();
    }
}

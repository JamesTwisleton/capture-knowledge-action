package com.cka.provider.workitem;

import com.cka.core.ChainId;
import com.cka.core.Knowledge;
import com.cka.provider.triage.TriagedAction;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * What a comment may contain, whichever tracker it goes to. What was said is left out unless
 * {@code CKA_COMMENT_INCLUDE_EXCERPT} is on, because a ticket is often readable by more people
 * than were in the meeting. For the same reason a close is explained only if {@code CKA_COMMENT_ON_CLOSE}
 * is on, and names who approved it only if {@code CKA_COMMENT_INCLUDE_APPROVER} is on too.
 */
@Component
public class CommentPolicy {

    private final boolean includeExcerpt;
    private final boolean onClose;
    private final boolean includeApprover;

    @Autowired
    public CommentPolicy(
            @Value("${cka.comment.include-excerpt}") boolean includeExcerpt,
            @Value("${cka.comment.on-close}") boolean onClose,
            @Value("${cka.comment.include-approver}") boolean includeApprover) {
        this.includeExcerpt = includeExcerpt;
        this.onClose = onClose;
        this.includeApprover = includeApprover;
    }

    /** Closes are not explained. */
    public CommentPolicy(boolean includeExcerpt) {
        this(includeExcerpt, false, false);
    }

    public MeetingComment comment(UUID chainId, Knowledge knowledge, String excerpt) {
        return comment(chainId, knowledge.content().title(), knowledge.page().location(), excerpt);
    }

    /** For a comment a person accepted later, when only this much of the meeting is still to hand. */
    public MeetingComment comment(UUID chainId, String meeting, String pageLocation, String excerpt) {
        return MeetingComment.builder()
                .chainId(chainId)
                .meeting(meeting)
                .capturedAt(Instant.ofEpochMilli(ChainId.capturedAtEpochMilli(chainId)))
                .pageLocation(pageLocation)
                .excerpt(includeExcerpt ? excerpt : null)
                .build();
    }

    /** @param close as it stands once a person has approved it. @return empty if closes are not explained */
    public Optional<CloseReason> closeReason(TriagedAction close) {
        if (!onClose) {
            return Optional.empty();
        }
        return Optional.of(CloseReason.builder()
                .chainId(close.chainId())
                .meeting(close.meetingTitle())
                .capturedAt(Instant.ofEpochMilli(ChainId.capturedAtEpochMilli(close.chainId())))
                .confidence(close.confidence())
                .approvedBy(includeApprover ? close.decidedBy() : null)
                .excerpt(includeExcerpt ? close.excerpt() : null)
                .build());
    }
}

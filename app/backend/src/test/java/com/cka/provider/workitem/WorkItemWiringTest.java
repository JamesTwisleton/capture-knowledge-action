package com.cka.provider.workitem;

import static org.assertj.core.api.Assertions.assertThat;

import com.cka.core.ActionType;
import com.cka.core.CapturedContent;
import com.cka.core.Knowledge;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.core.WorkItem;
import com.cka.pipeline.MeetingRules;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriagedAction;
import java.io.IOException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.mock.env.MockEnvironment;

/** The real application.yaml, and only this package's beans: selection needs nothing else. */
@DisplayName("Work items as application.yaml configures them (T13)")
class WorkItemWiringTest {

    /** A UUIDv7 whose first 48 bits are 22 December 2026, 09:30 UTC. */
    private static final UUID CHAIN = new UUID((1_797_931_800_000L << 16) | 0x7000, 0x8000000000000000L);

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            // The container gets app/.env as its environment, and these tests are about the defaults.
            .withInitializer(app -> app.getEnvironment().getPropertySources().remove("systemEnvironment"))
            .withInitializer(new ConfigDataApplicationContextInitializer());

    @Test
    @DisplayName("GitHub is reached at its own address")
    void gitHubsOwnAddress() {
        // A wrong address here would send the token to somebody else.
        context.run(app -> assertThat(app.getEnvironment().getProperty("cka.workitem.github.api-url"))
                .isEqualTo("https://api.github.com"));
    }

    @Test
    @DisplayName("Two pipelines can each have their own GitHub, with its own token")
    void twoAtOnce() throws IOException {
        try (var ours = new FakeGitHub();
                var theirs = new FakeGitHub()) {
            ours.addIssue(1, "Ours");
            theirs.addIssue(1, "Theirs");
            var factory = new GitHubConfiguration().gitHub();
            var first = factory.create().apply(settings(ours, "our-token"));
            var second = factory.create().apply(settings(theirs, "their-token"));

            assertThat(first.candidatePool()).extracting(WorkItem::title).containsExactly("Ours");
            assertThat(second.candidatePool()).extracting(WorkItem::title).containsExactly("Theirs");
            assertThat(ours.authorizations).containsOnly("Bearer our-token");
            assertThat(theirs.authorizations).containsOnly("Bearer their-token");
        }
    }

    private static MockEnvironment settings(FakeGitHub github, String token) {
        return new MockEnvironment()
                .withProperty("cka.workitem.github.api-url", github.url())
                .withProperty("cka.workitem.github.repository", "acme/shop")
                .withProperty("cka.workitem.github.token", token);
    }

    @Test
    @DisplayName("A comment carries the meeting, capture time and page, and leaves out what was said")
    void theExcerptIsLeftOutByDefault() {
        context.run(app -> assertThat(commentFrom(app))
                .isEqualTo(MeetingComment.builder()
                        .chainId(CHAIN)
                        .sourceId("Sprint Refinement")
                        .meeting("Sprint Refinement")
                        .capturedAt(Instant.parse("2026-12-22T09:30:00Z"))
                        .pageLocation("file:///data/vault/note.md")
                        .build()));
    }

    @Test
    @DisplayName("CKA_COMMENT_INCLUDE_EXCERPT=true adds what was said")
    void theExcerptCanBeTurnedOn() {
        context.withPropertyValues("CKA_COMMENT_INCLUDE_EXCERPT=true")
                .run(app -> assertThat(commentFrom(app).excerpt()).isEqualTo("what was said"));
    }

    @Test
    @DisplayName(
            "A close is explained only with CKA_COMMENT_ON_CLOSE=true, and names nobody and quotes nothing unless asked")
    void aCloseIsExplainedOnlyWhenTurnedOn() {
        context.withPropertyValues("CKA_COMMENT_INCLUDE_EXCERPT=true", "CKA_COMMENT_INCLUDE_APPROVER=true")
                .run(app -> assertThat(reasonFrom(app)).isEmpty());
        context.withPropertyValues("CKA_COMMENT_ON_CLOSE=true")
                .run(app -> assertThat(reasonFrom(app)).hasValueSatisfying(why -> {
                    assertThat(why.approvedBy()).isNull();
                    assertThat(why.excerpt()).isNull();
                }));
        context.withPropertyValues("CKA_COMMENT_ON_CLOSE=true", "CKA_COMMENT_INCLUDE_APPROVER=true")
                .run(app -> assertThat(reasonFrom(app))
                        .hasValueSatisfying(why -> assertThat(why.approvedBy()).isEqualTo("Sam")));
    }

    private static Optional<CloseReason> reasonFrom(ApplicationContext app) {
        return MeetingRules.from(app.getEnvironment())
                .comments()
                .closeReason(new TriagedAction(
                        1,
                        CHAIN,
                        "Sprint Refinement",
                        ActionType.CLOSE,
                        "142",
                        "what was said",
                        0.94,
                        0.9,
                        "test",
                        "test",
                        Instant.EPOCH,
                        ActionState.ACCEPTED,
                        null,
                        "Sam",
                        Instant.EPOCH,
                        null));
    }

    private static MeetingComment commentFrom(ApplicationContext app) {
        var knowledge = Knowledge.builder()
                .page(PageReference.builder()
                        .id("note.md")
                        .location("file:///data/vault/note.md")
                        .build())
                .content(CapturedContent.builder()
                        .sourceUri("https://drive.example/recording")
                        .title("Sprint Refinement")
                        .contentType("Sprint Refinement")
                        .transcript("synthetic")
                        .build())
                .summary(Summary.builder()
                        .text("synthetic")
                        .producedBy(new Provenance("test", "test"))
                        .promptVersion(1)
                        .build())
                .build();
        return MeetingRules.from(app.getEnvironment()).comments().comment(CHAIN, knowledge, "what was said");
    }
}

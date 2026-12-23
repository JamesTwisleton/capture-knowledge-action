package com.cka.provider.workitem;

import static org.assertj.core.api.Assertions.assertThat;

import com.cka.core.CapturedContent;
import com.cka.core.Knowledge;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;

/** The real application.yaml, and only this package's beans: selection needs nothing else. */
@DisplayName("Work items as application.yaml configures them (T13)")
class WorkItemWiringTest {

    /** A UUIDv7 whose first 48 bits are 22 December 2026, 09:30 UTC. */
    private static final UUID CHAIN = new UUID((1_797_931_800_000L << 16) | 0x7000, 0x8000000000000000L);

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            // The container gets app/.env as its environment, and these tests are about the defaults.
            .withInitializer(app -> app.getEnvironment().getPropertySources().remove("systemEnvironment"))
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(GitHubWorkItemProvider.class, CommentPolicy.class);

    @Test
    @DisplayName("GitHub is off unless selected")
    void offUnlessSelected() {
        context.run(app -> assertThat(app).hasNotFailed().doesNotHaveBean(WorkItemProvider.class));
    }

    @Test
    @DisplayName("Selected with a repository and a token, GitHub is the work item provider")
    void selectedWithCredentials() {
        context.withPropertyValues(
                        "cka.provider.workitem=github",
                        "GITHUB_ISSUES_REPOSITORY=acme/shop",
                        "GITHUB_ISSUES_TOKEN=synthetic")
                .run(app -> {
                    assertThat(app).hasSingleBean(GitHubWorkItemProvider.class);
                    // A wrong address here would send the token to somebody else.
                    var settings = app.getEnvironment();
                    assertThat(settings.getProperty("cka.workitem.github.api-url"))
                            .isEqualTo("https://api.github.com");
                    assertThat(settings.getProperty("cka.workitem.github.repository"))
                            .isEqualTo("acme/shop");
                    assertThat(settings.getProperty("cka.workitem.github.token"))
                            .isEqualTo("synthetic");
                });
    }

    @Test
    @DisplayName("A comment carries the meeting, capture time and page, and leaves out what was said")
    void theExcerptIsLeftOutByDefault() {
        context.run(app -> assertThat(commentFrom(app))
                .isEqualTo(MeetingComment.builder()
                        .chainId(CHAIN)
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
        return app.getBean(CommentPolicy.class).comment(CHAIN, knowledge, "what was said");
    }
}

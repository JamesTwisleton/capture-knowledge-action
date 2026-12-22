package com.cka.provider.workitem;

import static org.assertj.core.api.Assertions.assertThat;

import com.cka.core.ChainId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;

/** The real application.yaml, and only this package's beans: selection needs nothing else. */
@DisplayName("Selecting the GitHub provider by configuration (T13)")
class WorkItemWiringTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(GitHubWorkItemProvider.class, AutomaticComment.class);

    @Test
    @DisplayName("It is off unless selected, and comments still have their text")
    void offUnlessSelected() {
        context.run(app -> assertThat(app)
                .hasNotFailed()
                .doesNotHaveBean(WorkItemProvider.class)
                .hasSingleBean(AutomaticComment.class));
    }

    @Test
    @DisplayName("Selected with a repository and a token, it is the work item provider")
    void selectedWithCredentials() {
        context.withPropertyValues(
                        "cka.provider.workitem=github",
                        "GITHUB_ISSUES_REPOSITORY=acme/shop",
                        "GITHUB_ISSUES_TOKEN=synthetic")
                .run(app -> assertThat(app).hasSingleBean(GitHubWorkItemProvider.class));
    }

    @Test
    @DisplayName("What was said is posted only when CKA_COMMENT_INCLUDE_EXCERPT is true")
    void theExcerptIsOffByDefault() {
        context.run(app -> assertThat(commentFrom(app)).doesNotContain("what was said"));
        context.withPropertyValues("CKA_COMMENT_INCLUDE_EXCERPT=true")
                .run(app -> assertThat(commentFrom(app)).contains("what was said"));
    }

    private static String commentFrom(ApplicationContext app) {
        return app.getBean(AutomaticComment.class)
                .text(ChainId.next(), AutomaticCommentTest.knowledge("Sprint Refinement"), "what was said");
    }
}

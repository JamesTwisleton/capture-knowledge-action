package com.cka.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.cka.provider.PipelineProviders;
import com.cka.provider.PipelineSettings;
import com.cka.provider.Provider;
import com.cka.provider.ProviderFactory;
import com.cka.provider.ProviderSet;
import com.cka.provider.decision.QuestionDecisionProvider;
import com.cka.provider.knowledge.ConfluenceKnowledgeProvider;
import com.cka.provider.knowledge.MarkdownVaultKnowledgeProvider;
import com.cka.provider.llm.LangChain4jLlmProvider;
import com.cka.provider.llm.LlmProvider;
import com.cka.provider.prompt.PromptStore;
import com.cka.provider.workitem.GitHubWorkItemProvider;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.assertj.core.util.Throwables;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.core.NestedExceptionUtils;

/** The real application.yaml, and every provider CKA has. */
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("The settings choose each of the pipeline's providers by name (T25)")
class ProvidersConfigurationTest {

    private static final String SECRET = "synthetic-secret";

    private static final String[] EVERYTHING = {
        "cka.provider.llm=langchain4j",
        "cka.provider.decision=langchain4j",
        "cka.provider.workitem=github",
        "cka.llm.api-key=" + SECRET,
        "TYPESAFE_API_KEY=" + SECRET,
        "GITHUB_ISSUES_REPOSITORY=acme/shop",
        "GITHUB_ISSUES_TOKEN=" + SECRET,
        "CONFLUENCE_CLOUD_ID=11111111-2222-3333-4444-555555555555",
        "CONFLUENCE_SPACE=CKA",
        "CONFLUENCE_EMAIL=cka@example.com",
        "cka.knowledge.confluence.token=" + SECRET
    };

    /** Every factory in the application, so a new provider is in these tests by existing. */
    @ComponentScan(
            basePackages = "com.cka.provider",
            useDefaultFilters = false,
            includeFilters =
                    @ComponentScan.Filter(
                            type = FilterType.REGEX,
                            pattern =
                                    "com\\.cka\\.provider\\.(llm|knowledge|decision\\.questions|workitem)\\..*Configuration"))
    static class EveryProvider {}

    private final ConfigurationVersions versions = mock(ConfigurationVersions.class);

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            // The container gets app/.env as its environment, and these tests are about the defaults.
            .withInitializer(app -> {
                app.getEnvironment().getPropertySources().remove("systemEnvironment");
                // The build switches every provider off here, which would hide what the file says.
                app.getEnvironment().getPropertySources().remove("systemProperties");
            })
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(ProvidersConfiguration.class, ClockConfiguration.class, EveryProvider.class)
            .withBean(PromptStore.class, () -> mock(PromptStore.class))
            .withBean(ConfigurationVersions.class, () -> versions);

    @Test
    @DisplayName("As shipped there is a vault, and nothing that needs a credential")
    void asShipped() {
        context.run(app -> {
            var shipped = providers(app);
            assertThat(shipped.knowledge()).isInstanceOf(MarkdownVaultKnowledgeProvider.class);
            assertThat(shipped).isEqualTo(new ProviderSet(null, shipped.knowledge(), null, null));
        });
    }

    @ParameterizedTest
    @DisplayName("Blank, and none in any case, choose nothing")
    @ValueSource(strings = {"", " ", "none", "None"})
    void nothing(String none) {
        context.withPropertyValues(
                        "cka.provider.llm=" + none,
                        "cka.provider.knowledge=" + none,
                        "cka.provider.decision=" + none,
                        "cka.provider.workitem=" + none)
                .run(app -> assertThat(providers(app)).isEqualTo(new ProviderSet(null, null, null, null)));
    }

    @Test
    @DisplayName("Each name chooses its own provider, in any case")
    void eachByName() {
        context.withPropertyValues(EVERYTHING)
                .withPropertyValues("cka.provider.workitem=GitHub", "cka.provider.capture=Google-Drive")
                .run(app -> {
                    var all = providers(app);
                    assertThat(all.llm()).isInstanceOf(LangChain4jLlmProvider.class);
                    assertThat(all.decision()).isInstanceOf(QuestionDecisionProvider.class);
                    assertThat(all.workItems()).isInstanceOf(GitHubWorkItemProvider.class);
                    assertThat(providers(app))
                            .as("built once, not for each event")
                            .isSameAs(all);
                    verify(versions)
                            .use(
                                    eq("default"),
                                    argThat(kept ->
                                            kept.get("cka.provider.capture").equals("google-drive")),
                                    eq("settings"));
                });
    }

    @Test
    @DisplayName("Confluence ships without the transcript, and with deleting a page asking for nothing")
    void confluence() {
        context.withPropertyValues(EVERYTHING)
                .withPropertyValues("cka.provider.knowledge=confluence")
                .run(app -> {
                    assertThat(providers(app).knowledge())
                            .isInstanceOfSatisfying(
                                    ConfluenceKnowledgeProvider.class,
                                    confluence -> assertThat(confluence.deletingAsksAgain())
                                            .isFalse());
                    assertThat(app.getBean(PipelineSettings.class).values())
                            .containsEntry("cka.knowledge.confluence.include-transcript", "false")
                            .containsEntry("cka.knowledge.confluence.token", "cka.knowledge.confluence.token");
                });
        // One switch may never do what the other is for: this one publishes nothing.
        context.withPropertyValues(EVERYTHING)
                .withPropertyValues("cka.provider.knowledge=confluence", "CONFLUENCE_RECAPTURE_DELETED_PAGES=true")
                .run(app -> assertThat(providers(app).knowledge().deletingAsksAgain())
                        .isTrue());
    }

    @ParameterizedTest
    @DisplayName("The settings kept for a meeting name the place it was captured from")
    @ValueSource(strings = {"google-drive", "local-folder"})
    void eachSource(String source) {
        context.withPropertyValues("cka.provider.capture=" + source, "TRANSCRIPTS_PATH=/somewhere")
                .run(app -> {
                    providers(app);
                    verify(versions)
                            .use(
                                    any(),
                                    argThat(kept -> source.equals(kept.get("cka.provider.capture"))
                                            && "/somewhere".equals(kept.get("cka.capture.local-folder.path"))),
                                    any());
                });
    }

    @ParameterizedTest
    @DisplayName("A name CKA does not have stops nothing, and using it says what can be chosen")
    @CsvSource({
        "llm,       'none, or one of: langchain4j'",
        "knowledge, 'none, or one of: confluence, markdown-vault'",
        "decision,  'none, or one of: jev, langchain4j'",
        "workitem,  'none, or one of: github'"
    })
    void anUnknownName(String capability, String choices, CapturedOutput output) {
        // Somebody pasted the key one line too high.
        context.withPropertyValues("cka.provider." + capability + "=" + SECRET).run(app -> {
            assertThat(app).hasNotFailed();
            var unknown = unknown(providers(app), capability);
            var reason = "CKA_PROVIDER_" + capability.toUpperCase(Locale.ROOT)
                    + " names a provider that CKA does not have. It can be " + choices;
            assertThat(unknown.checkHealth().up()).isFalse();
            assertThat(unknown.checkHealth().detail()).isEqualTo(reason);
            assertThat(unknown.checkIsPaid()).isFalse();
            assertThat(unknown).hasToString(reason);
            for (var use : uses(providers(app), capability)) {
                assertThatThrownBy(use::run).hasMessage(reason);
            }
            assertThat(output).contains(reason).doesNotContain(SECRET);
        });
    }

    @ParameterizedTest
    @DisplayName("A credential that is missing stops the start and says what to set")
    @CsvSource({
        "cka.llm.api-key=,                  No LLM API key",
        "cka.workitem.github.token=,        GITHUB_ISSUES_TOKEN",
        "cka.knowledge.confluence.token=,   cka.knowledge.confluence.token",
        "cka.provider.llm=none,             set CKA_PROVIDER_LLM=langchain4j too",
        "cka.llm.api-key=a key,             has a character in it that no key has",
        "cka.llm.vendor=nobody,             LLM_VENDOR names a vendor CKA cannot reach"
    })
    void aMissingCredential(String setting, String says) {
        context.withPropertyValues(EVERYTHING)
                .withPropertyValues("cka.provider.knowledge=confluence", setting)
                .run(app -> assertThat(app).getFailure().hasStackTraceContaining(says));
        verifyNoInteractions(versions); // Nothing ever ran with these settings.
    }

    @ParameterizedTest
    @DisplayName("A credential that cannot be used is not repeated in the error")
    @ValueSource(
            strings = {
                "cka.workitem.github.token",
                "cka.jev.api-key",
                "cka.llm.api-key",
                "cka.knowledge.confluence.token"
            })
    void aBadCredential(String property, CapturedOutput output) {
        context.withPropertyValues(EVERYTHING)
                .withPropertyValues(
                        "cka.provider.decision=jev",
                        "cka.provider.knowledge=confluence",
                        property + "=" + SECRET + " and more")
                .run(app -> {
                    assertThat(app).hasFailed();
                    assertThat(NestedExceptionUtils.getMostSpecificCause(app.getStartupFailure()))
                            .hasMessageContaining("app/");
                    assertThat(Throwables.getStackTrace(app.getStartupFailure()))
                            .doesNotContain(SECRET);
                    assertThat(output).doesNotContain(SECRET);
                });
    }

    @Test
    @DisplayName("Another capability's provider is an unknown name here, and a factory is given only recorded settings")
    void fromTheVersion() {
        context.withPropertyValues("cka.provider.workitem=jev")
                .run(app -> assertThat(app.getBean(PipelineSettings.class).values())
                        .containsEntry("cka.provider.workitem", "unknown"));
        context.withUserConfiguration(Nosy.class)
                .withPropertyValues("cka.provider.llm=nosy")
                .run(app -> assertThat(app).getFailure().hasStackTraceContaining("no version would record it"));
    }

    /** Reads a setting that Spring knows and no version records. */
    @TestConfiguration
    static class Nosy {

        @Bean
        ProviderFactory<LlmProvider> nosy() {
            return new ProviderFactory<>("nosy", settings -> {
                settings.getProperty("cka.api.allowed-origin");
                return null;
            });
        }
    }

    @Test
    @DisplayName("Decisions made by the LLM do not stop CKA when the summariser's name is misspelt")
    void aMisspeltLlmLeavesDecisionsAlone() {
        context.withPropertyValues(EVERYTHING)
                .withPropertyValues("cka.provider.llm=langchain")
                .run(app -> {
                    assertThat(providers(app).llm().checkHealth().up()).isFalse();
                    assertThat(providers(app).decision()).isInstanceOf(QuestionDecisionProvider.class);
                });
    }

    @Test
    @DisplayName("Printing what a pipeline uses prints no credential")
    void printing() {
        context.withPropertyValues(EVERYTHING)
                .run(app -> assertThat(providers(app).toString()).doesNotContain(SECRET));
    }

    @Test
    @DisplayName("A pipeline that does not exist has no providers, and is not given this one's")
    void anotherPipeline() {
        context.run(app -> assertThatThrownBy(
                        () -> app.getBean(PipelineProviders.class).current("team-b"))
                .hasMessage("There is no pipeline called team-b"));
    }

    private static ProviderSet providers(ApplicationContext app) {
        return app.getBean(PipelineProviders.class).current("default");
    }

    private static Provider unknown(ProviderSet set, String capability) {
        return switch (capability) {
            case "llm" -> set.llm();
            case "knowledge" -> set.knowledge();
            case "decision" -> set.decision();
            default -> set.workItems();
        };
    }

    /** Everything a stage or a page asks of one. */
    private static List<Runnable> uses(ProviderSet set, String capability) {
        return switch (capability) {
            case "llm" -> List.of(() -> set.llm().summarise(null));
            case "knowledge" ->
                List.of(
                        () -> set.knowledge().store("default", null, null),
                        () -> set.knowledge().read("default", null, null),
                        () -> set.knowledge().deleted("default", Set.of()));
            case "decision" ->
                List.of(
                        () -> set.decision().scoreMentions("", List.of()),
                        () -> set.decision().requestedChange("", null));
            default ->
                List.of(
                        () -> set.workItems().candidatePool(),
                        () -> set.workItems().comment("1", null),
                        () -> set.workItems().close("1", false));
        };
    }
}

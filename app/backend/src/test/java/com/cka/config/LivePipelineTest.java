package com.cka.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.returnsSecondArg;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cka.provider.PipelineProviders;
import com.cka.provider.Provider;
import com.cka.provider.ProviderFactory;
import com.cka.provider.ProviderSet;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.FolderWatcher;
import com.cka.provider.decision.QuestionDecisionProvider;
import com.cka.provider.knowledge.MarkdownVaultKnowledgeProvider;
import com.cka.provider.llm.LangChain4jLlmProvider;
import com.cka.provider.llm.LlmProvider;
import com.cka.provider.prompt.PromptStore;
import com.cka.provider.workitem.GitHubWorkItemProvider;
import com.cka.provider.workitem.JiraWorkItemProvider;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.assertj.core.util.Throwables;
import org.junit.jupiter.api.BeforeEach;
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
class LivePipelineTest {

    private static final String SECRET = "synthetic-secret";

    private static final String[] EVERYTHING = {
        "cka.provider.llm=langchain4j",
        "cka.provider.decision=langchain4j",
        "cka.provider.workitem=github",
        "cka.llm.api-key=" + SECRET,
        "TYPESAFE_API_KEY=" + SECRET,
        "GITHUB_ISSUES_REPOSITORY=acme/shop",
        "GITHUB_ISSUES_TOKEN=" + SECRET,
        "GOOGLE_DRIVE_FOLDER_ID=a-folder",
        "GOOGLE_CLIENT_ID=a-client",
        "GOOGLE_CLIENT_SECRET=" + SECRET,
        "GOOGLE_REFRESH_TOKEN=" + SECRET,
        "JIRA_CLOUD_ID=11111111-2222-3333-4444-555555555555",
        "JIRA_PROJECT=CKA",
        "JIRA_EMAIL=cka@example.com",
        "JIRA_TOKEN=" + SECRET
    };

    /** Every factory in the application, so a new provider is in these tests by existing. */
    @ComponentScan(
            basePackages = "com.cka.provider",
            useDefaultFilters = false,
            includeFilters =
                    @ComponentScan.Filter(
                            type = FilterType.REGEX,
                            pattern =
                                    "com\\.cka\\.provider\\.(capture|llm|knowledge|decision\\.questions|workitem)\\..*Configuration"))
    static class EveryProvider {}

    private final ConfigurationVersions versions = mock(ConfigurationVersions.class);

    @BeforeEach
    void nothingApprovedYet() {
        when(versions.toStartWith(any(), any())).then(returnsSecondArg());
    }

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            // The container gets app/.env as its environment, and these tests are about the defaults.
            .withInitializer(app -> {
                app.getEnvironment().getPropertySources().remove("systemEnvironment");
                // The build switches every provider off here, which would hide what the file says.
                app.getEnvironment().getPropertySources().remove("systemProperties");
            })
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(LivePipeline.class, ClockConfiguration.class, EveryProvider.class)
            .withBean(PromptStore.class, () -> mock(PromptStore.class))
            .withBean(CapturedItems.class, () -> mock(CapturedItems.class))
            .withBean(ConfigurationVersions.class, () -> versions);

    @Test
    @DisplayName("As shipped there is a vault, and nothing that needs a credential")
    void asShipped() {
        context.run(app -> {
            var shipped = providers(app);
            assertThat(shipped.knowledge()).isInstanceOf(MarkdownVaultKnowledgeProvider.class);
            assertThat(shipped)
                    .isEqualTo(new ProviderSet(null, null, shipped.knowledge(), null, null, shipped.settings()));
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
                .run(app -> assertThat(providers(app))
                        .isEqualTo(new ProviderSet(
                                null, null, null, null, null, providers(app).settings())));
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
                            .add(
                                    eq("default"),
                                    argThat(kept ->
                                            kept.get("cka.provider.capture").equals("google-drive")),
                                    any(),
                                    eq("settings"));
                });
    }

    @Test
    @DisplayName(
            "Jira is chosen by its own settings, reached at Atlassian's address, and closes to Done unless told otherwise")
    void jira() {
        context.withPropertyValues(EVERYTHING)
                .withPropertyValues("cka.provider.workitem=jira")
                .run(app -> {
                    assertThat(providers(app).workItems()).isInstanceOf(JiraWorkItemProvider.class);
                    // A wrong address here would send the token to somebody else.
                    assertThat(providers(app).settings().values())
                            .containsEntry("cka.workitem.jira.api-url", "https://api.atlassian.com")
                            .containsEntry("cka.workitem.jira.close-status", "Done")
                            .containsEntry("cka.workitem.jira.email", "cka.workitem.jira.email");
                });
    }

    @ParameterizedTest
    @DisplayName("A name CKA does not have stops nothing, and using it says what can be chosen")
    @CsvSource({
        "capture,   'none, or one of: google-drive'",
        "llm,       'none, or one of: langchain4j'",
        "knowledge, 'none, or one of: markdown-vault'",
        "decision,  'none, or one of: jev, langchain4j'",
        "workitem,  'none, or one of: github, jira'"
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
        "cka.provider.workitem=jira;cka.workitem.jira.token=, JIRA_TOKEN",
        "cka.provider.llm=none,             set CKA_PROVIDER_LLM=langchain4j too",
        "cka.llm.api-key=a key,             has a character in it that no key has",
        "cka.llm.vendor=nobody,             LLM_VENDOR names a vendor CKA cannot reach"
    })
    void aMissingCredential(String setting, String says) {
        context.withPropertyValues(EVERYTHING)
                .withPropertyValues(setting.split(";"))
                .run(app -> assertThat(app).getFailure().hasStackTraceContaining(says));
        verify(versions, never()).add(any(), any(), any(), any()); // Nothing ever ran with these settings.
    }

    @ParameterizedTest
    @DisplayName("A credential that cannot be used is not repeated in the error")
    @ValueSource(strings = {"cka.workitem.github.token", "cka.jev.api-key", "cka.llm.api-key"})
    void aBadCredential(String property, CapturedOutput output) {
        context.withPropertyValues(EVERYTHING)
                .withPropertyValues("cka.provider.decision=jev", property + "=" + SECRET + " and more")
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
                .run(app -> assertThat(providers(app).settings().values())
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

    @Test
    @DisplayName("A start uses what the versions say, and not simply the settings file")
    void whatWasApproved() {
        when(versions.toStartWith(any(), any())).thenAnswer(call -> {
            var approved = new HashMap<String, String>(call.getArgument(1));
            approved.put("cka.workitem.github.repository", "acme/approved");
            return approved;
        });
        context.withPropertyValues(EVERYTHING)
                .run(app -> assertThat(providers(app).workItems().tracker()).isEqualTo("github acme/approved"));
    }

    /** The settings in use, with these changed. */
    private static Map<String, String> with(LivePipeline pipeline, Map<String, String> changes) {
        var values = new HashMap<>(pipeline.current("default").settings().values());
        values.putAll(changes);
        return values;
    }

    @Test
    @DisplayName("Other settings can be built without being used, and are used and recorded once all has gone well")
    void aChange() {
        context.withPropertyValues(EVERYTHING).run(app -> {
            var pipeline = app.getBean(LivePipeline.class);
            var before = pipeline.current("default");
            var seen = new ArrayList<ProviderSet>();
            var saved = new ArrayList<ProviderSet>();
            pipeline.onEachChange(
                    () -> seen.add(pipeline.current("default")), () -> saved.add(pipeline.current("default")));

            var next = pipeline.build(with(pipeline, Map.of("cka.workitem.github.repository", "acme/other")));
            assertThat(pipeline.current("default")).isSameAs(before);
            assertThat(before.workItems().tracker()).isEqualTo("github acme/shop");

            pipeline.use(next, "sam@example.com", saving -> {
                assertThat(saved)
                        .as("capture goes on as before until the version is saved")
                        .containsExactly(before);
                saving.run();
            });
            assertThat(saved).containsExactly(before, next);
            assertThat(pipeline.current("default")).isSameAs(next);
            assertThat(next.workItems().tracker()).isEqualTo("github acme/other");
            assertThat(seen).containsExactly(before, next);
            // The second is what the file still says.
            verify(versions)
                    .add("default", next.settings().values(), before.settings().values(), "sam@example.com");
        });
    }

    @Test
    @DisplayName("If a step cannot start listening, or the version cannot be saved, the old settings stay in use")
    void aChangeThatFails() {
        context.withPropertyValues(EVERYTHING).run(app -> {
            var pipeline = app.getBean(LivePipeline.class);
            var before = pipeline.current("default");
            var next =
                    pipeline.build(with(pipeline, Map.of("cka.provider.llm", "none", "cka.provider.decision", "none")));
            var seen = new ArrayList<ProviderSet>();
            var saved = new ArrayList<ProviderSet>();
            var broken = new AtomicBoolean();
            pipeline.onEachChange(
                    () -> {
                        seen.add(pipeline.current("default"));
                        if (broken.get()) {
                            throw new IllegalStateException("No broker");
                        }
                    },
                    () -> saved.add(pipeline.current("default")));
            broken.set(true);
            assertThatThrownBy(() -> pipeline.use(next, "sam@example.com", Runnable::run))
                    .hasMessage("No broker");
            assertThat(pipeline.current("default")).isSameAs(before);
            verify(versions, never()).add(any(), any(), any(), eq("sam@example.com"));

            broken.set(false);
            seen.clear();
            // An Error too: it must not leave settings in use that nothing records.
            doThrow(new NoClassDefFoundError("Disk full")).when(versions).add(any(), any(), any(), any());
            assertThatThrownBy(() -> pipeline.use(next, "sam@example.com", Runnable::run))
                    .hasMessage("Disk full");
            assertThat(pipeline.current("default")).isSameAs(before);
            assertThat(seen).as("and what follows a change is told").containsExactly(next, before);
            assertThat(saved).as("capture never went over").containsExactly(before);
        });
    }

    @Test
    @DisplayName("Capture goes on undisturbed unless its own settings change")
    void captureIsKept() {
        context.withPropertyValues(EVERYTHING)
                .withPropertyValues("cka.provider.capture=google-drive")
                .run(app -> {
                    var pipeline = app.getBean(LivePipeline.class);
                    var watcher = pipeline.current("default").capture();
                    assertThat(watcher).isInstanceOf(FolderWatcher.class);

                    assertThat(pipeline.build(with(pipeline, Map.of("cka.llm.model", "another")))
                                    .capture())
                            .isSameAs(watcher);
                    assertThat(pipeline.build(with(pipeline, Map.of("cka.capture.google-drive.folder-id", "other")))
                                    .capture())
                            .isInstanceOf(FolderWatcher.class)
                            .isNotSameAs(watcher);
                    assertThat(pipeline.build(with(pipeline, Map.of("cka.provider.capture", "none")))
                                    .capture())
                            .isNull();
                });
    }

    @ParameterizedTest
    @DisplayName("Settings that nothing can be built from are refused before anything changes")
    @CsvSource({
        "cka.decision.max-automatic-comments, several, a number is expected",
        "cka.workitem.github.repository,      shop,    owner/name"
    })
    void settingsThatCannotWork(String setting, String value, String says) {
        context.withPropertyValues(EVERYTHING).run(app -> {
            var pipeline = app.getBean(LivePipeline.class);
            assertThatThrownBy(() -> pipeline.build(with(pipeline, Map.of(setting, value))))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(says);
        });
    }

    private static ProviderSet providers(ApplicationContext app) {
        return app.getBean(PipelineProviders.class).current("default");
    }

    private static Provider unknown(ProviderSet set, String capability) {
        return switch (capability) {
            case "capture" -> set.capture();
            case "llm" -> set.llm();
            case "knowledge" -> set.knowledge();
            case "decision" -> set.decision();
            default -> set.workItems();
        };
    }

    /** Everything a stage or a page asks of one. */
    private static List<Runnable> uses(ProviderSet set, String capability) {
        return switch (capability) {
            case "capture" -> {
                // Both are called when CKA starts, which a wrong name must not prevent.
                set.capture().listen(_ -> {});
                set.capture().stop();
                yield List.of(() -> set.capture().notCaptured());
            }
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
                        () -> set.workItems().tracker(),
                        () -> set.workItems().candidatePool(),
                        () -> set.workItems().comment("1", null),
                        () -> set.workItems().close("1", false));
        };
    }
}

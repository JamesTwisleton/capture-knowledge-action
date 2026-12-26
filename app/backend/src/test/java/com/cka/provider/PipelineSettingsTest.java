package com.cka.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.assertj.core.util.Throwables;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

@DisplayName("A version of a pipeline's settings holds the name of a secret, and never the secret (T25)")
class PipelineSettingsTest {

    private static final String KEY = "synthetic-secret";

    private final MockEnvironment installation = new MockEnvironment()
            .withProperty("cka.llm.api-key", KEY)
            .withProperty("cka.llm.model", "claude-sonnet-5")
            .withProperty("cka.llm.max-tokens", "123");

    private PipelineSettings settings() {
        return PipelineSettings.from(installation, Map.of("llm", List.of("langchain4j")));
    }

    @Test
    @DisplayName("A provider is given the secret, as it is now, and what is stored has its name")
    void aSecretIsLookedUp() {
        var settings = settings();

        assertThat(settings.getProperty("cka.llm.api-key")).isEqualTo(KEY);
        assertThat(settings.getProperty("cka.llm.max-tokens", Integer.class)).isEqualTo(123);
        assertThat(settings.getProperty("cka.jev.model")).isNull();
        assertThat(settings.values())
                .containsEntry("cka.llm.api-key", "cka.llm.api-key")
                .containsEntry("cka.llm.model", "claude-sonnet-5");
        assertThat(settings.values().toString()).doesNotContain(KEY);

        installation.setProperty("cka.llm.api-key", "rotated");
        assertThat(settings.getProperty("cka.llm.api-key")).isEqualTo("rotated");
        assertThat(settings().values()).isEqualTo(settings.values());
    }

    @Test
    @DisplayName("Another version cannot hold a key, name another secret for one, or add a setting CKA does not have")
    void anotherVersion() {
        installation.setProperty("spring.rabbitmq.password", "the broker's");
        var other = settings()
                .with(Map.of(
                        "cka.llm.model", "claude-opus-5",
                        "cka.llm.api-key", "spring.rabbitmq.password",
                        "cka.provider.llm", "LangChain4j",
                        "cka.provider.decision", "tsk_a_key_on_the_wrong_line",
                        "cka.workitem.github.token", "ghp_pasted",
                        "spring.rabbitmq.password", "x"));

        assertThat(other.getProperty("cka.llm.model")).isEqualTo("claude-opus-5");
        assertThat(other.getProperty("cka.llm.api-key")).isEqualTo(KEY);
        assertThat(other.values().toString()).doesNotContain("rabbitmq", "ghp_");
        assertThat(other.values())
                .containsEntry("cka.provider.llm", "langchain4j")
                .containsEntry("cka.provider.decision", "unknown")
                .containsEntry("cka.provider.workitem", "none");
        for (var key : List.of("acme/ghp_0123456789abcdefghij", "hey sk-ant-api03-0123456789abcdef")) {
            assertThatThrownBy(() -> settings().with(Map.of("cka.decision.trigger-phrase", key)))
                    .hasMessageContaining("looks like a key");
        }
        for (var repository : List.of("acme/gha_shared_workflow_library", "acme/gho_st")) {
            assertThat(settings()
                            .with(Map.of("cka.workitem.github.repository", repository))
                            .values())
                    .containsEntry("cka.workitem.github.repository", repository);
        }
        assertThatThrownBy(() -> settings().with(Map.of("cka.llm.model", "sk-ant-pasted")))
                .hasMessageContaining("looks like a key")
                .hasMessageNotContaining("pasted");
    }

    @ParameterizedTest
    @DisplayName("A provider's name is kept as CKA writes it, and one it does not have is not repeated")
    @CsvSource({"LangChain4j, langchain4j", "None, none", "'', none", KEY + ", unknown"})
    void providerNames(String said, String kept) {
        installation.setProperty("cka.provider.llm", said);

        assertThat(settings().values()).containsEntry("cka.provider.llm", kept);
    }

    @ParameterizedTest
    @DisplayName("A key pasted into another setting stops the start, and the error names the setting only")
    @CsvSource({
        "cka.llm.model,                       " + KEY,
        "cka.jev.url,                         https://jev.example/?key=" + KEY,
        "cka.vault.path,                      sk-ant-made-up",
        "cka.workitem.github.repository,      github_pat_madeup",
        "cka.workitem.github.repository,      ghp_madeup",
        "cka.workitem.jira.project,           ATATT-made-up",
        "cka.capture.google-drive.client-id,  GOCSPX-made-up",
        "cka.capture.google-drive.folder-id,  1//made-up"
    })
    void aMisplacedKey(String setting, String key) {
        installation.setProperty("cka.llm.api-key", KEY + "\n"); // As a file often has it.
        installation.setProperty(setting, key);

        assertThatThrownBy(this::settings)
                .hasMessageStartingWith(setting + " holds what looks like a key")
                .satisfies(error -> assertThat(Throwables.getStackTrace(error)).doesNotContain(key));
    }

    @Test
    @DisplayName("A dummy value used twice, and a folder whose name only looks like a key, stop nothing")
    void noFalseAlarm() {
        installation.setProperty("cka.capture.google-drive.client-id", "changeme");
        installation.setProperty("cka.capture.google-drive.client-secret", "changeme");
        installation.setProperty("cka.vault.path", "sk-notes");

        assertThat(settings().values()).containsEntry("cka.vault.path", "sk-notes");

        installation.setProperty("cka.workitem.jira.email", "someone@example.com");
        installation.setProperty("cka.vault.path", "/CloudStorage/GoogleDrive-someone@example.com/v");

        assertThat(settings().values()).containsKey("cka.vault.path");
    }

    @Test
    @DisplayName("A key Spring cannot read is not repeated in the error")
    void anUnreadableKey() {
        installation.setProperty("cka.jev.api-key", KEY + "${more}");

        assertThatThrownBy(this::settings)
                .hasMessageStartingWith("cka.jev.api-key cannot be read")
                .satisfies(error -> assertThat(Throwables.getStackTrace(error)).doesNotContain(KEY));
    }

    @Test
    @DisplayName("A key pasted where a number belongs is not repeated in the error")
    void aKeyForANumber() {
        installation.setProperty("cka.llm.max-tokens", "unrecognised-key");

        assertThatThrownBy(() -> settings().getProperty("cka.llm.max-tokens", Integer.class))
                .hasMessage("cka.llm.max-tokens is not a value CKA can use: a number is expected")
                .satisfies(error -> assertThat(Throwables.getStackTrace(error)).doesNotContain("unrecognised-key"));
    }

    @Test
    @DisplayName("Every setting in application.yaml is in a version, or is the whole installation's")
    void everySetting() throws Exception {
        var shipped = new YamlPropertySourceLoader()
                .load("shipped", new ClassPathResource("application.yaml")).stream()
                        .flatMap(source -> Stream.of(((EnumerablePropertySource<?>) source).getPropertyNames()))
                        .filter(name -> name.startsWith("cka."))
                        .filter(name -> !name.matches(
                                "cka\\.(allowed-hosts|metrics\\..*|backup\\..*|demo\\..*|access\\..*|api\\..*|mcp\\..*"
                                        + "|calibration\\..*|provider\\.(eventbus|audit|prompt))"))
                        .toList();
        shipped.forEach(name -> installation.setProperty(name, "x"));

        assertThat(settings().values()).containsOnlyKeys(shipped);
        assertThat(settings().values())
                .allSatisfy((name, kept) -> assertThat(kept.equals(name))
                        .as(name + " is kept by name")
                        .isEqualTo(name.matches(".*(key|secret|token|password|credential|email)")));
    }

    @Test
    @DisplayName("A setting cannot ask for a secret by writing a placeholder")
    void placeholdersAreNotFilledIn() {
        // Escaped, so that what arrives in the version is the placeholder itself.
        installation.setProperty("cka.workitem.github.repository", "\\${cka.llm.api-key}");

        assertThat(settings().getRequiredProperty("cka.workitem.github.repository"))
                .isEqualTo("${cka.llm.api-key}");
    }

    @Test
    @DisplayName("A provider that reads a setting no version records fails, so that it cannot be forgotten")
    void aSettingNobodyRecords() {
        assertThatThrownBy(() -> settings().getProperty("cka.llm.temperature"))
                .hasMessageContaining("cka.llm.temperature is not in PipelineSettings");
    }
}

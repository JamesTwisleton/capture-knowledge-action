package com.cka.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.SystemEnvironmentPropertySource;

@DisplayName("A secret is a file named after the setting it holds")
class SecretFilesTest {

    @TempDir
    private Path folder;

    private Path secrets;

    @BeforeEach
    void folderAsComposeMountsIt() throws IOException {
        secrets = Files.createDirectory(folder.resolve("cka"));
        Files.writeString(secrets.resolve(".gitkeep"), "");
    }

    @Test
    @DisplayName("a file is read, without the line ending an editor adds")
    void read() throws IOException {
        Files.writeString(secrets.resolve("cka.llm.api-key"), "from-file\n");

        assertThat(setting("cka.llm.api-key")).isEqualTo("from-file");
    }

    @Test
    @DisplayName("a file wins over what an older .env holds, blank or not")
    void winsOverDotEnv() throws IOException {
        Files.writeString(secrets.resolve("cka.llm.api-key"), "from-file");
        Files.writeString(secrets.resolve("spring.rabbitmq.username"), "cka");
        Files.writeString(secrets.resolve("cka.access.local-password"), "from-file");
        Files.writeString(secrets.resolve("cka.mcp.assistant-key"), "from-file");

        assertThat(setting("cka.llm.api-key", "LLM_API_KEY=")).isEqualTo("from-file");
        assertThat(setting("cka.llm.api-key", "LLM_API_KEY=old")).isEqualTo("from-file");
        assertThat(setting("spring.rabbitmq.username", "RABBITMQ_USER=guest")).isEqualTo("cka");
        assertThat(setting("cka.access.local-password", "CKA_LOCAL_PASSWORD=old"))
                .isEqualTo("from-file");
        assertThat(setting("cka.mcp.assistant-key", "CKA_MCP_KEY=old")).isEqualTo("from-file");
    }

    @Test
    @DisplayName("an older .env that holds a key still works")
    void olderDotEnv() {
        assertThat(setting("cka.llm.api-key", "LLM_API_KEY=old")).isEqualTo("old");
    }

    @Test
    @DisplayName("RabbitMQ's default account is never tried")
    void noGuest() {
        assertThat(setting("spring.rabbitmq.username")).isNotEqualTo("guest");
        assertThat(setting("spring.rabbitmq.password")).isEmpty();
    }

    @Test
    @DisplayName("a file the backend may not read is an error that names it")
    void unreadable() throws IOException {
        var file = Files.writeString(secrets.resolve("cka.llm.api-key"), "from-file");
        Files.setPosixFilePermissions(file, Set.of());

        assertThatThrownBy(() -> setting("cka.llm.api-key")).hasStackTraceContaining(file.toString());
    }

    /** The variables are given as Compose gives them: Spring reads CKA_MCP_KEY as cka.mcp.key, by itself. */
    private String setting(String name, String... dotEnv) {
        var value = new String[1];
        var variables = Arrays.stream(dotEnv)
                .map(line -> line.split("=", 2))
                .collect(Collectors.<String[], String, Object>toMap(pair -> pair[0], pair -> pair[1]));
        new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment()
                        .getPropertySources()
                        .replace(
                                "systemEnvironment",
                                new SystemEnvironmentPropertySource("systemEnvironment", variables)))
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withSystemProperties("CKA_SECRETS_FOLDER=" + folder)
                .run(context -> value[0] = context.getEnvironment().getProperty(name));
        return value[0];
    }
}

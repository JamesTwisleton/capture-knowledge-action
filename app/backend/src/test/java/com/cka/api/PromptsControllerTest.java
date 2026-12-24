package com.cka.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.cka.core.Prompt;
import com.cka.provider.prompt.PromptStore;
import com.cka.testsupport.Browser;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Each test uses its own content type, because the class shares one database file. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.access.local-password=made-up-for-this-test",
            "cka.api.allowed-origin=" + Browser.FRONT_END
        })
@DisplayName("Summary prompts can be listed and edited over HTTP")
class PromptsControllerTest {

    private static final Path DATABASE = temporaryDatabasePath();
    private static final JsonMapper JSON = JsonMapper.shared();

    @LocalServerPort
    private int port;

    private Browser browser;

    @BeforeEach
    void signIn() {
        browser = new Browser(port).signInAsLocal("made-up-for-this-test");
    }

    @Autowired
    private PromptStore prompts;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    private static Path temporaryDatabasePath() {
        try {
            return Files.createTempDirectory("cka-prompts-api-test").resolve("cka.db");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private HttpResponse<String> post(String contentType, String body) throws Exception {
        return browser.postForm("/api/prompts", contentType, body);
    }

    private HttpResponse<String> save(String contentType, String instructions) throws Exception {
        return post(
                "application/json",
                JSON.writeValueAsString(Map.of("contentType", contentType, "instructions", instructions)));
    }

    private void assertIsProblem(HttpResponse<String> response, int status, String detail) {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/problem+json");
        var problem = JSON.readTree(response.body());
        assertThat(problem.path("status").asInt()).isEqualTo(status);
        assertThat(problem.path("detail").asString()).isEqualTo(detail);
    }

    @Test
    @DisplayName("Every version of every prompt is listed, as the committed example shows")
    void everyVersionIsListed() throws Exception {
        var example = JSON.readTree(example("prompts.json"));
        save("Stand-up", "Who is blocked?");
        save("Design review", "Summarise the decision and who made it.");
        var newest = post("application/json", example("prompt-request.json"));

        var listed = JSON.readTree(browser.get("/api/prompts").body());

        assertThat(newest.statusCode()).isEqualTo(201);
        assertThat(JSON.readTree(newest.body())).isEqualTo(example.get(1));
        assertThat(listed.valueStream()
                        .filter(prompt -> List.of("Stand-up", "Design review").contains(typeOf(prompt))))
                .containsExactlyElementsOf(example);
        // The two that ship with CKA are there to be edited too.
        assertThat(listed.valueStream().map(PromptsControllerTest::typeOf)).contains("General", "Sprint Refinement");
    }

    private static String example(String file) throws IOException {
        return new ClassPathResource("api/" + file).getContentAsString(StandardCharsets.UTF_8);
    }

    private static String typeOf(JsonNode prompt) {
        return prompt.path("contentType").asString();
    }

    @Test
    @DisplayName("A request naming an existing version adds a new one, and leaves the old text as it was")
    void anOldVersionIsNeverRewritten() throws Exception {
        save("Planning", "List the committed items.");

        var response = post("application/json", """
                {"contentType": "Planning", "version": 1, "instructions": "Replaced."}""");

        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(prompts.versions("Planning"))
                .containsExactly(
                        new Prompt("Planning", 2, "Replaced."), new Prompt("Planning", 1, "List the committed items."));
    }

    @Test
    @DisplayName("Spaces around a content type are dropped, because a meeting's type never has them")
    void aContentTypeIsTrimmed() throws Exception {
        save("  Retro  ", "  What will change?\n");

        assertThat(prompts.current("Retro")).isEqualTo(new Prompt("Retro", 1, "  What will change?\n"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            {"contentType": "Incomplete"}                          | instructions must not be empty
            {"contentType": "Incomplete", "instructions": " \\n"}  | instructions must not be empty
            {"instructions": "Incomplete"}                         | contentType must not be empty
            {"contentType": " ", "instructions": "Incomplete"}     | contentType must not be empty
            {"contentType": "Incomplete",                          | Failed to read request
            null                                                   | Failed to read request
            """)
    @DisplayName("A request with no content type or no instructions is refused, naming the field, and saves nothing")
    void anIncompletePromptIsRefused(String body, String detail) throws Exception {
        var before = browser.get("/api/prompts").body();

        assertIsProblem(post("application/json", body), 400, detail);

        assertThat(browser.get("/api/prompts").body()).isEqualTo(before);
    }

    @ParameterizedTest
    @CsvSource({
        "application/x-www-form-urlencoded, contentType=Forged&instructions=Forged",
        "text/plain, '{\"contentType\": \"Forged\", \"instructions\": \"Forged\"}'"
    })
    @DisplayName("What a plain form on another website can send is refused, and saves nothing")
    void aFormIsRefused(String contentType, String body) throws Exception {
        assertIsProblem(
                post(contentType, body), 415, "Content-Type '" + contentType + ";charset=UTF-8' is not supported.");

        assertThat(prompts.versions("Forged")).isEmpty();
    }
}

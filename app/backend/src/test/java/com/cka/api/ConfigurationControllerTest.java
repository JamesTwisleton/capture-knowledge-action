package com.cka.api;

import static com.cka.testsupport.SignedInAsPat.PAT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;

import com.cka.config.ConfigurationProposals;
import com.cka.core.Decider;
import com.cka.provider.PipelineProviders;
import com.cka.provider.workitem.FakeGitHub;
import com.cka.testsupport.Browser;
import com.cka.testsupport.SignedInAsPat;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.provider.capture=none",
            "cka.provider.knowledge=markdown-vault",
            "cka.provider.llm=none",
            "cka.provider.decision=none",
            "cka.provider.workitem=github",
            "cka.workitem.github.repository=acme/shop",
            "cka.workitem.github.token=" + ConfigurationControllerTest.TOKEN,
            "cka.llm.api-key=",
            "cka.decision.trigger-phrase=",
            "cka.decision.max-automatic-comments=10",
            "cka.access.local-password=made-up-for-this-test",
            "cka.api.allowed-origin=" + Browser.FRONT_END
        })
@Import(SignedInAsPat.class)
// Each test starts from the settings above, and a version is never deleted.
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
@DisplayName("Settings are proposed, approved by a person, checked and then used (T25)")
class ConfigurationControllerTest {

    static final String TOKEN = "a-synthetic-github-token";
    private static final String PROPOSALS = "/api/configuration/proposals";
    private static final JsonMapper JSON = new JsonMapper();
    private static final FakeGitHub GITHUB = gitHub();

    @LocalServerPort
    private int port;

    @Autowired
    private PipelineProviders pipeline;

    @Autowired
    private ConfigurationProposals proposals;

    @Autowired
    private JdbcOperations jdbc;

    private Browser browser;

    @DynamicPropertySource
    static void places(DynamicPropertyRegistry registry) {
        // Asked for once for each test, because each has an application of its own.
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + folder().resolve("cka.db"));
        registry.add("cka.vault.path", () -> folder().resolve("vault").toString());
        registry.add("cka.workitem.github.api-url", GITHUB::url);
    }

    private static java.nio.file.Path folder() {
        try {
            return Files.createTempDirectory("cka-configuration-test");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static FakeGitHub gitHub() {
        try {
            return new FakeGitHub();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stop() {
        GITHUB.close();
    }

    @BeforeEach
    void signIn() {
        browser = new Browser(port).signInAsLocal("made-up-for-this-test");
    }

    @Test
    @DisplayName("A proposal changes nothing; approved, it is checked, used, saved as a version and audited")
    void fromProposalToUse() throws Exception {
        var before = pipeline.current("default");

        var proposed = browser.post(
                PROPOSALS, example("configuration-proposal-request.json").toString());
        assertThat(proposed.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(proposed.body()).get("state").asString()).isEqualTo("PROPOSED");
        assertThat(pipeline.current("default")).isSameAs(before);
        assertThat(versions()).hasSize(1);

        assertThat(browser.post(PROPOSALS + "/1/approve", "{}").statusCode()).isEqualTo(200);
        assertThat(finished(1).get("state").asString()).isEqualTo("SWITCHED");
        assertThat(pipeline.current("default").settings().getProperty("cka.decision.max-automatic-comments"))
                .isEqualTo("5");
        assertThat(versions()).containsExactly("settings", PAT);
        assertThat(jdbc.queryForMap("SELECT detail, decider_name FROM audit_entry WHERE step = 'SETTINGS_CHANGED'"))
                .containsEntry("decider_name", PAT)
                .containsEntry("detail", "Changed cka.decision.max-automatic-comments. Proposed by " + PAT);

        var again = browser.post(PROPOSALS + "/1/approve", "{}");
        assertThat(again.statusCode()).isEqualTo(409);
        assertThat(again.body()).contains("This was approved already");
        assertThat(browser.post(PROPOSALS + "/1/discard", "{}").statusCode()).isEqualTo(409);
    }

    @Test
    @DisplayName("If a connection does not answer, the old settings stay in use, and it can be approved again")
    void aFailedCheck() throws Exception {
        var before = pipeline.current("default");
        propose("cka.workitem.github.repository", "acme/missing");

        browser.post(PROPOSALS + "/1/approve", "{}");
        var failed = finished(1);
        assertThat(failed.get("state").asString()).isEqualTo("FAILED");
        assertThat(failed.get("reason").asString()).startsWith("workitem: ").doesNotContain(TOKEN);
        assertThat(pipeline.current("default")).isSameAs(before);
        assertThat(versions()).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_entry", Integer.class))
                .isZero();

        assertThat(browser.post(PROPOSALS + "/1/approve", "{}").statusCode()).isEqualTo(200);
        assertThat(finished(1).get("state").asString()).isEqualTo("FAILED");
    }

    @Test
    @DisplayName("One proposed before other settings came into use cannot be approved, and says so")
    void outOfDate() throws Exception {
        propose("cka.decision.trigger-phrase", "hey CKA");
        propose("cka.decision.max-automatic-comments", "5");
        browser.post(PROPOSALS + "/2/approve", "{}");
        finished(2);

        assertThat(find(1).get("outOfDate").asBoolean()).isTrue();
        var refused = browser.post(PROPOSALS + "/1/approve", "{}");
        assertThat(refused.statusCode()).isEqualTo(409);
        assertThat(refused.body()).contains("The settings have changed since this was proposed");
        assertThat(versions()).hasSize(2);
    }

    @Test
    @DisplayName("One that was discarded cannot be approved, and there is no proposal 7")
    void discarded() throws Exception {
        propose("cka.decision.trigger-phrase", "hey CKA");

        for (var attempt = 0; attempt < 2; attempt++) { // Twice is no mistake.
            var discarded = browser.post(PROPOSALS + "/1/discard", "{}");
            assertThat(discarded.statusCode()).isEqualTo(200);
            assertThat(JSON.readTree(discarded.body()).get("state").asString()).isEqualTo("DISCARDED");
        }
        assertThat(browser.post(PROPOSALS + "/1/approve", "{}").statusCode()).isEqualTo(409);
        assertThat(browser.post(PROPOSALS + "/7/approve", "{}").statusCode()).isEqualTo(404);
        assertThat(browser.get(PROPOSALS + "/7").statusCode()).isEqualTo(404);
    }

    @ParameterizedTest
    @DisplayName("What must not or cannot be used is refused before it is stored, without repeating it")
    @CsvSource(delimiter = '|', textBlock = """
            cka.workitem.github.token           | another-token        | a setting that cannot be proposed
            cka.workitem.github.api-url         | https://evil.example | a setting that cannot be proposed
            cka.jev.url                         | https://evil.example | a setting that cannot be proposed
            cka.workitem.jira.api-url           | https://evil.example | a setting that cannot be proposed
            cka.workitem.jira.cloud-id          | another-site         | a setting that cannot be proposed
            cka.vault.path                      | /tmp/elsewhere       | a setting that cannot be proposed
            cka.provider.knowledge              | none                 | a setting that cannot be proposed
            cka.provider.capture                | google-drive         | cka.capture.google-drive.client-id
            cka.capture.google-drive.client-id  | another              | a setting that cannot be proposed
            cka.capture.google-drive.folder-id  | https://evil.example | the last part of the folder's address
            spring.datasource.password          | rabbit               | a setting that cannot be proposed
            cka.provider.workitem               | sk-ant-pasted-here   | one of: none, github
            cka.workitem.github.repository      | https://evil.example | owner/name
            cka.llm.model                       | a-synthetic-github-token | may not be proposed
            cka.decision.trigger-phrase         | sk-ant-pasted-here   | may not be proposed
            cka.decision.trigger-phrase         | 'hey\u202EAKC'       | letters, digits and punctuation
            cka.decision.max-automatic-comments | -1                   | a number from 0
            cka.decision.trigger-phrase         | 'hey CKA\u3164'     | letters, digits and punctuation
            cka.decision.trigger-phrase         | 'he\u034Fy CKA'     | letters, digits and punctuation
            cka.decision.trigger-phrase         | hey sk-ant-api03-0123456789abcdef | may not be proposed
            cka.workitem.github.repository      | acme/ghp_0123456789abcdefghij     | may not be proposed
            cka.workitem.github.repository      | ../..                | owner/name
            cka.workitem.github.repository      | acme/..              | owner/name
            cka.llm.max-tokens                  | 999                  | a number from 1000
            cka.llm.timeout-seconds             | 9                    | a number of seconds from 10
            cka.comment.include-excerpt         | perhaps              | true or false
            cka.provider.llm                    | langchain4j          | cka.llm.api-key
            cka.decision.max-automatic-comments | 10                   | changes nothing
            cka.llm.model                       |                      | a model's name
            """)
    void refused(String setting, String value, String says) throws Exception {
        var refused = propose(setting, value);

        assertThat(refused.statusCode()).isEqualTo(400);
        var detail = JSON.readTree(refused.body()).get("detail").asString();
        assertThat(detail).contains(says);
        if (value != null && value.length() > 5 && !says.contains(value)) {
            assertThat(detail).doesNotContain(value);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM configuration_proposal", Integer.class))
                .isZero();
    }

    @Test
    @DisplayName("A proposal that leaves capture alone has no older recordings to offer (T25)")
    void olderRecordings() {
        propose("cka.decision.max-automatic-comments", "5");
        assertThat(browser.get(PROPOSALS + "/1/older-recordings").body()).isEqualTo("{\"count\":0}");
    }

    @Test
    @DisplayName("An approval that does not mention older recordings leaves them out (T25)")
    void olderIsAskedFor() {
        var asked = mock(ConfigurationProposals.class);
        for (var body : List.of("{}", "{\"includeOlder\":true}")) {
            new ConfigurationController(asked)
                    .approve(1, JSON.readValue(body, ConfigurationController.Approval.class), () -> PAT);
        }
        var order = inOrder(asked);
        order.verify(asked).approve(1, PAT, false);
        order.verify(asked).approve(1, PAT, true);
    }

    @Test
    @DisplayName("Without any changes a request is refused, and a form cannot approve")
    void malformed() {
        assertThat(browser.post(PROPOSALS, "{}").statusCode()).isEqualTo(400);
        assertThat(browser.post(PROPOSALS, "{\"changes\":{}}").statusCode()).isEqualTo(400);
        assertThat(browser.postForm(PROPOSALS + "/1/approve", "text/plain", "").statusCode())
                .isIn(403, 415);
    }

    @Test
    @DisplayName("Both lists are the agreed JSON, and no reply holds a secret")
    void theExamples() throws Exception {
        propose("cka.workitem.github.repository", "acme/missing");
        browser.post(PROPOSALS + "/1/approve", "{}");
        finished(1);
        propose("cka.decision.max-automatic-comments", "5");
        browser.post(PROPOSALS + "/2/approve", "{}");
        finished(2);
        proposals.propose(Map.of("cka.decision.trigger-phrase", "hey CKA"), Decider.assistantFor(PAT));

        var inUse = browser.get("/api/configuration").body();
        var list = browser.get(PROPOSALS).body();

        assertThat(inUse + list).doesNotContain(TOKEN);
        // The example is shortened to some of the settings.
        var example = example("configuration.json");
        var named = example.get("settings").findValuesAsString("name");
        var real = JSON.readTree(inUse);
        assertThat(real.propertyNames()).containsExactlyElementsOf(example.propertyNames());
        assertThat(real.get("version")).isEqualTo(example.get("version"));
        assertThat(real.get("approvedBy")).isEqualTo(example.get("approvedBy"));
        assertThat(real.get("settings")
                        .valueStream()
                        .filter(setting -> named.contains(setting.get("name").asString()))
                        .toList())
                .isEqualTo(example.get("settings").valueStream().toList());
        assertThat(timeless(list))
                .isEqualTo(timeless(example("configuration-proposals.json").toString()));
    }

    private static JsonNode timeless(String json) {
        return JSON.readTree(json.replaceAll("\"\\d{4}-\\d\\d-\\d\\dT[^\"]+\"", "\"a time\""));
    }

    private HttpResponse<String> propose(String setting, String value) {
        var changes = Collections.singletonMap(setting, value); // Which takes null.
        return browser.post(PROPOSALS, JSON.writeValueAsString(Map.of("changes", changes)));
    }

    private JsonNode find(long id) {
        return JSON.readTree(browser.get(PROPOSALS + "/" + id).body());
    }

    private JsonNode finished(long id) {
        return await().until(
                        () -> find(id),
                        proposal -> !proposal.get("state").asString().equals("CHECKING"));
    }

    private List<String> versions() {
        return jdbc.queryForList("SELECT made_by FROM pipeline_configuration ORDER BY version", String.class);
    }

    private static JsonNode example(String name) throws IOException {
        return JSON.readTree(new ClassPathResource("api/" + name).getContentAsByteArray());
    }
}

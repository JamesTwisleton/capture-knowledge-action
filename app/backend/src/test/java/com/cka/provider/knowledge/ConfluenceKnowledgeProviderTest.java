package com.cka.provider.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cka.core.CapturedContent;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayName("One page in a Confluence space for each meeting (T24)")
class ConfluenceKnowledgeProviderTest {

    private static final String TOKEN = "made-up-token";

    private FakeConfluence confluence;

    @BeforeEach
    void start() throws Exception {
        confluence = new FakeConfluence();
    }

    @AfterEach
    void stop() {
        confluence.close();
    }

    private ConfluenceKnowledgeProvider provider(boolean includeTranscript) {
        return provider(FakeConfluence.CLOUD_ID, "CKA", "cka@example.com", TOKEN, includeTranscript);
    }

    private ConfluenceKnowledgeProvider provider(
            String cloudId, String space, String email, String token, boolean includeTranscript) {
        return new ConfluenceKnowledgeProvider(
                confluence.url(),
                cloudId,
                space,
                email,
                token,
                new ConfluencePage(includeTranscript),
                false,
                Clock.fixed(Instant.parse("2026-12-25T14:30:05Z"), ZoneOffset.UTC));
    }

    private static CapturedContent.CapturedContentBuilder meeting() {
        return CapturedContent.builder()
                .sourceId("test:1")
                .sourceUri("https://drive.google.com/file/d/1/view?a=1&b=2")
                .title("Retro")
                .contentType("Retro")
                .platformSummary("Gemini heard that Sam was late.")
                .transcript("Priya: 142 is <merged>.\n\nSam: Close it.");
    }

    private static Summary summary(String text) {
        return Summary.builder()
                .text(text)
                .producedBy(Provenance.builder()
                        .provider("langchain4j")
                        .model("made-up")
                        .build())
                .promptVersion(3)
                .build();
    }

    private PageReference store(String summary) {
        return provider(false).store("default", meeting().build(), summary(summary));
    }

    private String readBack(String summary) {
        return provider(false).read("default", store(summary).id(), "Retro").orElseThrow();
    }

    @Test
    @DisplayName("The page links to the recording and says who summarised it, and leaves the transcript out")
    void withoutTheTranscript() {
        var page = store("Agreed.");

        assertThat(page.location()).startsWith("https://acme.atlassian.net/wiki/spaces/CKA/pages/" + page.id());
        assertThat(confluence.bodyOf(page.id())).doesNotContain("Sam", "Gemini", "Transcript");
        assertThat(provider(false).read("default", page.id(), "Retro").orElseThrow())
                .isEqualTo("""
                Capture type: Retro · [Recording](https://drive.google.com/file/d/1/view?a=1&b=2)

                Summarised by langchain4j/made-up, prompt v3

                # Summary

                Agreed.
                """);
    }

    @Test
    @DisplayName("Switched on, the page holds every line that was said, and the platform's summary")
    void withTheTranscript() {
        var provider = provider(true);
        var page = provider.store("default", meeting().build(), summary("Agreed."));

        assertThat(provider.read("default", page.id(), "Retro").orElseThrow()).endsWith("""
                # Summary

                Agreed.

                # The platform's own summary

                Gemini heard that Sam was late.

                # Transcript

                Priya: 142 is <merged>.

                Sam: Close it.
                """);
    }

    @Test
    @DisplayName("Of a dropped file only its name is on the page")
    void aDroppedFile() {
        var page = provider(false)
                .store(
                        "default",
                        meeting()
                                .sourceUri("file:///data/transcripts/Q%26A.vtt")
                                .contentType(CapturedContent.UNKNOWN_CONTENT_TYPE)
                                .build(),
                        summary("Agreed."));

        assertThat(confluence.bodyOf(page.id()))
                .contains("Capture type: unknown, used default summary prompt · From Q&amp;A.vtt</p>")
                .doesNotContain("/data/");
    }

    @Test
    @DisplayName("A summary's headings, lists, emphasis, code and links read back as they were written")
    void markdownSurvives() {
        var markdown = """
                ## Decisions

                1. Close **142**, *today*
                2. Keep `main` green:
                   - run the tests
                   - read the [log](https://ci.example/1)

                > We agreed.

                ```
                  a  <b>


                c
                ```

                ````
                ```
                ````

                ---

                Done.
                """;

        assertThat(readBack(markdown)).endsWith("# Summary\n\n" + markdown);
    }

    @Test
    @DisplayName("Tickets' numbers stay theirs, on the page and read back, where Markdown would count on or hide them")
    void ticketNumbers() {
        var page = store("142. Login\n149. Search\n\n[150]: closed\n\n2. Two");

        assertThat(confluence.bodyOf(page.id()))
                .contains("<li>142. Login</li>", "<li>149. Search</li>", "<p>[150]: closed\n</p>", "<li>2. Two</li>")
                .doesNotContain("<ol");
        assertThat(provider(false).read("default", page.id(), "Retro").orElseThrow())
                .contains("- 142. Login\n- 149. Search\n", "[150]: closed", "- 2. Two\n");
    }

    @Test
    @DisplayName("An indented list, and where a link leads over two lines, keep each word once")
    void indented() {
        assertThat(readBack("Agreed:\n\n 1. Close 142\n 2. Keep 149")).endsWith("\n1. Close 142\n2. Keep 149\n");
        assertThat(readBack(
                        "[150] is open. See [it][150], ![150] and [this](https://x.example/a_(b)).\n\n[150]: closed"))
                .endsWith(
                        "\n[150] is open. See [it][150], ![150] and [this](<https://x.example/a_(b)>).\n\n[150]: closed\n");
        assertThat(readBack("A `` ` `` and `b`")).endsWith("\nA `` ` `` and `b`\n");
        assertThat(readBack("  142. a\n  149. b\n\n[150]:\nclosed"))
                .endsWith("\n- 142. a\n- 149. b\n\n[150]: closed\n");
    }

    @Test
    @DisplayName("An answer without what CKA needs is a failure that says so, and a page that exists is not one")
    void incompleteAnswers() {
        confluence.leavesOut("_links");
        var page = store("Agreed.");
        assertThat(page.location()).isEqualTo("page " + page.id());

        confluence.leavesOut("body");
        assertThatThrownBy(() -> provider(false).read("default", page.id(), "Retro"))
                .isInstanceOf(ConfluenceException.class)
                .hasMessageEndingWith("without its text");
    }

    @Test
    @DisplayName("A character that XML cannot hold does not stop a page, even spelled out")
    void unprintable() {
        assertThat(readBack("One &#1; two \u0001 three")).contains("One", "two", "three");
    }

    @Test
    @DisplayName("Opening the page loads no picture, and a link runs nothing")
    void nothingIsLoadedOrRun() {
        var body = confluence.bodyOf(store("![chart](https://evil.example/?q=142) [x](javascript:alert(1))")
                .id());

        assertThat(confluence.bodyOf(store("[![logo](https://a.example)](https://b.example) ![](https://c.example)")
                        .id()))
                .contains("href=\"https://b.example\">logo</a> ", "href=\"https://c.example\">https://c.example</a>")
                .doesNotContain("<img", "a.example");
        assertThat(body)
                .contains("href=\"https://evil.example/?q=142\">chart</a>")
                .doesNotContain("<img", "href=\"javascript");
        assertThat(confluence.bodyOf(store("![a ![b](https://evil.example/t.png) c](https://v.example)")
                        .id()))
                .contains("href=\"https://v.example\">a b c</a>")
                .doesNotContain("<img", "t.png");
        assertThat(confluence.bodyOf(store("[142](merged) [d](data:text/html,x) <ac:x> [m](mailto:sam@example.com)")
                        .id()))
                .contains("142 (merged) d (data:text/html,x) ac:x <a href=\"mailto:sam@example.com\">m</a>");
    }

    @Test
    @DisplayName("What a person has changed on the page is what is read, a code macro included")
    void editedByAPerson() {
        var page = store("Agreed.");
        var edited = confluence
                .bodyOf(page.id())
                .replace("Agreed.", "Agreed&nbsp;by all.")
                .replace("<h1>Summary", """
                        <ac:structured-macro ac:name="code"><ac:parameter ac:name="language">sql</ac:parameter>
                        <ac:plain-text-body><![CDATA[select <1>]]></ac:plain-text-body></ac:structured-macro>
                        <table><tbody><tr><th>Who</th><th>What</th></tr><tr><td>Sam</td><td>142</td></tr></tbody></table>
                        <p>Ask <ac:link><ri:user ri:account-id="1"/></ac:link> by <time datetime="2027-01-05"/></p>
                        <ac:task-list><ac:task><ac:task-id>7</ac:task-id><ac:task-status>incomplete</ac:task-status>
                        <ac:task-body>Fix it</ac:task-body></ac:task></ac:task-list>
                        <ac:task-list><ac:task><ac:task-status>complete</ac:task-status>
                        <ac:task-body>Test it</ac:task-body></ac:task></ac:task-list>
                        <p><br/></p><p>Is <ac:structured-macro ac:name="jira"><ac:parameter ac:name="key">CKA-9</ac:parameter>
                        <ac:parameter ac:name="serverId">s-1</ac:parameter></ac:structured-macro> done?</p>
                        <p><del>Close 7</del> <s>8</s> see <ac:link><ri:page ri:content-title="Plan"/></ac:link> and
                        <ac:link><ri:page ri:content-title="Plan"/><ac:link-body>that</ac:link-body></ac:link></p>
                        <h1>Summary""");
        confluence.pages.get(page.id()).put("storage", edited);

        assertThat(provider(false).read("default", page.id(), "Retro").orElseThrow())
                .contains(
                        "Agreed by all.",
                        "```\nselect <1>\n```",
                        "Who What\nSam 142",
                        "Ask @somebody by 2027-01-05",
                        "\n- [ ] Fix it\n",
                        "\n- [x] Test it\n",
                        "~~Close 7~~ ~~8~~ see Plan and that")
                .containsPattern("\n\nIs CKA-9 +done\\?\n")
                .doesNotContain("\\", "s-1", "incomplete", "sql", "cka-pipeline");
    }

    @Test
    @DisplayName("A second page with a title is dated, and a third in the same second is apart too")
    void titles() {
        for (var i = 0; i < 3; i++) {
            store("Agreed.");
        }

        assertThat(confluence.pages.values())
                .extracting(page -> (String) page.get("title"))
                .satisfiesExactly(
                        first -> assertThat(first).isEqualTo("Retro"),
                        second -> assertThat(second).isEqualTo("Retro_2026-12-25_143005"),
                        third -> assertThat(third).matches("Retro_2026-12-25_143005_[0-9a-f]{8}"));
    }

    @Test
    @DisplayName("Any refusal but that of a title is not tried again, and says what was refused")
    void refused() {
        var provider = provider(false);
        provider.storeId();
        confluence.failWith(403, "{\"message\":\"no scope\"}");

        assertThatThrownBy(() -> provider.store("default", meeting().build(), summary("Agreed.")))
                .hasMessage(
                        "Could not create a page in the space CKA. Confluence answered 403: {\"message\":\"no scope\"}");
        assertThat(confluence.requests)
                .filteredOn(request -> request.startsWith("POST"))
                .hasSize(1);
    }

    @Test
    @DisplayName("Refused however it is called, a page is not taken for stored")
    void refusedEveryTime() {
        var provider = provider(false);
        provider.storeId();
        confluence.failWith(400, "bad");

        assertThatThrownBy(() -> provider.store("default", meeting().build(), summary("Agreed.")))
                .hasMessageContaining("Confluence answered 400: bad");
    }

    @Test
    @DisplayName("Only a page in the trash is deleted: one that cannot be found may be hidden from CKA")
    void hiddenIsNotDeleted() {
        var hidden = store("Agreed.");
        confluence.pages.remove(hidden.id());

        assertThat(provider(false).deleted("default", Set.of(hidden.id()))).isEmpty();
        assertThat(provider(false).read("default", hidden.id(), "Retro")).isEmpty();
    }

    @Test
    @DisplayName("Every page is asked about, however many there are")
    void manyPages() {
        for (var i = 0; i < 260; i++) {
            confluence.pages.put(
                    String.valueOf(8000 + i),
                    new HashMap<>(Map.of("id", String.valueOf(8000 + i), "status", "trashed")));
        }
        var ids = IntStream.range(8000, 8260).mapToObj(String::valueOf).collect(Collectors.toSet());

        assertThat(provider(false).deleted("default", ids)).isEqualTo(ids);
    }

    @Test
    @DisplayName("An ID that is no number is not put into an address")
    void anIdIsANumber() {
        assertThat(provider(false).read("default", "1/../../spaces", "Retro")).isEmpty();
        assertThat(confluence.requests).isEmpty();
    }

    @Test
    @DisplayName("It signs in with the account's address and the token")
    void signsIn() {
        provider(false).storeId();

        assertThat(confluence.authorizations)
                .containsExactly("Basic "
                        + Base64.getEncoder()
                                .encodeToString(("cka@example.com:" + TOKEN).getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    @DisplayName("The status page says that a token has expired, that a space is not there, or that all is well")
    void health() {
        assertThat(provider(false).checkHealth().up()).isTrue();
        assertThat(provider(FakeConfluence.CLOUD_ID, "NOPE", "cka@example.com", TOKEN, false)
                        .checkHealth())
                .satisfies(health -> assertThat(health.up()).isFalse())
                .satisfies(health -> assertThat(health.detail()).contains("no space NOPE"));

        var used = provider(false);
        used.storeId();
        confluence.failWith(401, "");
        assertThat(used.checkHealth())
                .satisfies(health -> assertThat(health.up()).isFalse())
                .satisfies(
                        health -> assertThat(health.detail()).contains("refused the API token", "expired", "scopes"));
    }

    @Test
    @DisplayName(
            "The status page does not quote Confluence, and an answer with half a token in it is not quoted at all")
    void quotesNothing() {
        var provider = provider(FakeConfluence.CLOUD_ID, "CKA", "cka@example.com", "made-up-token-0123=456", false);
        confluence.failWith(500, "{\"key\":\"made-up-token-0123\\u003d456\"}");

        assertThat(provider.checkHealth().detail()).isEqualTo("cannot look for the space CKA: Confluence answered 500");
        assertThatThrownBy(provider::storeId)
                .hasMessageEndingWith("Confluence answered 500: (its answer repeated the token or the account)");
        confluence.failWith(403, "cka@example.com may not");
        assertThatThrownBy(provider::storeId).hasMessageNotContaining("cka@example.com");
    }

    @ParameterizedTest
    @DisplayName("A setting CKA cannot use stops it from starting, and a token is not repeated")
    @CsvSource({
        "acme.atlassian.net, CKA, cka@example.com, made-up-token, CONFLUENCE_CLOUD_ID",
        "11111111-2222-3333-4444-555555555555, CKA&limit=1, cka@example.com, made-up-token, CONFLUENCE_SPACE",
        "11111111-2222-3333-4444-555555555555, CKA, cka, made-up-token, CONFLUENCE_EMAIL",
        "11111111-2222-3333-4444-555555555555, CKA, cka@example.com, made-up-token and more, cka.knowledge.confluence.token"
    })
    void badSettings(String cloudId, String space, String email, String token, String says) {
        assertThatThrownBy(() -> provider(cloudId, space, email, token, false))
                .hasMessageContaining(says)
                .message()
                .doesNotContain("made-up-token");
    }
}

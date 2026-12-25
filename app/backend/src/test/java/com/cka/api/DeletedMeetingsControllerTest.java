package com.cka.api;

import static com.cka.testsupport.SignedInAsPat.PAT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cka.pipeline.MeetingDeletion;
import com.cka.pipeline.MeetingDeletion.Deleted;
import com.cka.provider.triage.DeletedMeeting;
import com.cka.testsupport.Browser;
import com.cka.testsupport.SignedInAsPat;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.json.JsonMapper;

/** What deleting does is {@code MeetingDeletionTest}'s. This is the JSON, and under whose name it is done. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.access.local-password=made-up-for-this-test",
            "cka.api.allowed-origin=" + Browser.FRONT_END
        })
@Import(SignedInAsPat.class)
@DisplayName("A meeting is deleted, and deletions are listed, over HTTP")
class DeletedMeetingsControllerTest {

    private static final JsonMapper JSON = new JsonMapper();
    private static final UUID CHAIN = UUID.fromString("019b4c11-7a00-7c3e-9d52-2f1b6a4c8e10");

    @LocalServerPort
    private int port;

    private Browser browser;

    @MockitoBean
    private MeetingDeletion deletion;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) throws IOException {
        var database = Files.createTempDirectory("cka-deleted-api-test").resolve("cka.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
    }

    @BeforeEach
    void signIn() {
        browser = new Browser(port).signInAsLocal("made-up-for-this-test");
    }

    @Test
    @DisplayName("The person signed in deletes it, whatever the request says, and is told what is left")
    void delete() throws Exception {
        when(deletion.delete(any(), anyBoolean(), any()))
                .thenReturn(new Deleted(
                        List.of(CHAIN),
                        List.of("142"),
                        List.of("CKA did not delete Archive/broken.md, which may be its note"),
                        List.of("Comments already on tickets")));

        var reply = browser.post(
                "/api/deleted-meetings",
                example("delete-meeting-request.json").replace("{", "{\"person\":\"Mallory\","));

        assertThat(JSON.readTree(reply.body())).isEqualTo(JSON.readTree(example("delete-meeting-reply.json")));
        verify(deletion).delete("Sprint Refinement started 2026/12/21 10:00 GMT", true, PAT);
    }

    @Test
    @DisplayName("A request that leaves the confirmation out does not count as one")
    void noConfirmation() {
        browser.post("/api/deleted-meetings", "{\"cannotBeUndone\":false}");

        verify(deletion).delete(isNull(), eq(false), any());
        assertThat(browser.post("/api/deleted-meetings", "{\"title\":\"Retro\"}")
                        .statusCode())
                .isNotEqualTo(500);
        verify(deletion, never()).delete(any(), eq(true), any());
    }

    @Test
    @DisplayName("The list is the contract")
    void list() throws Exception {
        when(deletion.all())
                .thenReturn(List.of(
                        new DeletedMeeting(CHAIN, "ada@example.com", Instant.parse("2026-12-22T11:30:00Z"), null)));

        assertThat(JSON.readTree(browser.get("/api/deleted-meetings").body()))
                .isEqualTo(JSON.readTree(example("deleted-meetings.json")));
    }

    private static String example(String file) throws IOException {
        return new ClassPathResource("api/" + file).getContentAsString(StandardCharsets.UTF_8);
    }
}

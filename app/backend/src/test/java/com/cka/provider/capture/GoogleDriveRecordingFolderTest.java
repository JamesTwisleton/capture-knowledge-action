package com.cka.provider.capture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.cka.provider.ProviderHealth;
import com.google.api.client.http.LowLevelHttpRequest;
import com.google.api.client.http.LowLevelHttpResponse;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpRequest;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import com.google.api.services.drive.Drive;
import com.google.auth.http.HttpCredentialsAdapter;
import com.google.auth.oauth2.UserCredentials;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * What CKA asks Drive for and what it makes of the answers, with Google's real client over a
 * canned transport. It cannot show that Drive answers this way; only a real folder does.
 */
@DisplayName("A Drive folder is read whole, wherever Meet put the files")
class GoogleDriveRecordingFolderTest {

    private static final String MEET_DOC = "application/vnd.google-apps.document";

    /** Answers by the first key the request's URL contains, and keeps every URL asked for. */
    private final Map<String, MockLowLevelHttpResponse> answers = new LinkedHashMap<>();

    private final List<String> asked = new ArrayList<>();

    private final MockHttpTransport transport = new MockHttpTransport() {
        @Override
        public LowLevelHttpRequest buildRequest(String method, String url) {
            var readable = URLDecoder.decode(url, StandardCharsets.UTF_8);
            asked.add(readable);
            if (readable.contains("in parents")) {
                // Drive returns only the fields asked for; the answers below would hide a missing one.
                assertThat(readable)
                        .contains(
                                "nextPageToken",
                                "name, parents,",
                                "shortcutDetails(targetId, targetMimeType)",
                                "mimeType");
            }
            return new MockLowLevelHttpRequest(url) {
                @Override
                public LowLevelHttpResponse execute() {
                    return answers.entrySet().stream()
                            .filter(answer -> readable.contains(answer.getKey()))
                            .findFirst()
                            .orElseThrow(() -> new AssertionError("nothing answers " + readable))
                            .getValue();
                }
            };
        }
    };

    private final GoogleDriveRecordingFolder folder = new GoogleDriveRecordingFolder(
            new Drive.Builder(transport, GsonFactory.getDefaultInstance(), null)
                    .setApplicationName("test")
                    .build(),
            "google-meet");

    /** Single quotes stand for double ones, so the answers below can be read. */
    private void answer(String whenAskedFor, String json) {
        answers.put(
                whenAskedFor,
                new MockLowLevelHttpResponse()
                        .setContentType("application/json")
                        .setContent(json.replace('\'', '"')));
    }

    @Test
    @DisplayName("A refusal is reported by its status, and Google's own words are not passed on")
    void aRefusalIsNotQuoted() {
        answers.put(
                "/files/google-meet",
                new MockLowLevelHttpResponse().setStatusCode(401).setContent("invalid token ya29.secret"));

        assertThat(folder.checkHealth())
                .isEqualTo(ProviderHealth.down("cannot reach the Drive folder google-meet: Google answered 401"));
    }

    @Test
    @DisplayName("So is a refused sign-in, which Google's library wraps in an exception of its own")
    void aRefusedSignInIsNotQuoted() throws Exception {
        answers.put(
                "/token", new MockLowLevelHttpResponse().setStatusCode(400).setContent("{\"error\": \"1//made-up\"}"));
        var credentials = UserCredentials.newBuilder()
                .setClientId("client")
                .setClientSecret("secret")
                .setRefreshToken("1//made-up")
                .setHttpTransportFactory(() -> transport)
                .build();
        var signedOut = new GoogleDriveRecordingFolder(
                new Drive.Builder(transport, GsonFactory.getDefaultInstance(), new HttpCredentialsAdapter(credentials))
                        .setApplicationName("test")
                        .build(),
                "google-meet");

        assertThat(signedOut.checkHealth())
                .isEqualTo(ProviderHealth.down(
                        "cannot reach the Drive folder google-meet: Google answered 400 to CKA's sign-in"));
        assertThatThrownBy(signedOut::list)
                .hasNoCause()
                .hasMessage("Could not list the Drive folder google-meet: Google answered 400 to CKA's sign-in");
    }

    @Test
    @DisplayName("Every page is read, and nothing in the bin is asked for")
    void everyPageIsReadAndNothingInTheBin() {
        answer("pageToken=second", "{'files': [{'id': '2', 'name': 'Retro - Transcript'}]}");
        answer("'google-meet' in parents", """
                {'nextPageToken': 'second', 'files': [{'id': '1', 'name': 'Stand-up - Transcript', 'parents': ['f'],
                 'createdTime': '2026-11-08T14:32:00.000Z'}]}""");

        assertThat(folder.list())
                .extracting(FolderFile::id, FolderFile::folderId, FolderFile::createdAt)
                .containsExactly(tuple("1", "f", Instant.parse("2026-11-08T14:32:00Z")), tuple("2", "", null));
        assertThat(asked).first().asString().contains("createdTime");
        assertThat(asked).hasSize(2).allMatch(url -> url.contains("trashed = false"));
    }

    @Test
    @DisplayName("Files in each meeting's own folder are found beside those in the folder itself")
    void filesInEachMeetingsOwnFolderAreFound() {
        // How Meet has filed recordings since July 2026: a folder per meeting in "Google Meet".
        answer("pageToken=second", "{'files': [{'id': '3', 'name': 'Old - Transcript'}]}");
        answer("'retro' in parents or 'legacy' in parents", """
                {'nextPageToken': 'second', 'files': [{'id': '2', 'name': 'Retro - Transcript'}]}""");
        answer("'google-meet' in parents", """
                {'files': [{'id': 'retro', 'name': 'Retro', 'mimeType': 'application/vnd.google-apps.folder'},
                           {'id': '1', 'name': 'Loose - Transcript'},
                           {'id': 'legacy', 'name': 'Legacy Meet Recordings',
                            'mimeType': 'application/vnd.google-apps.folder'}]}""");

        assertThat(folder.list()).extracting(FolderFile::id).containsExactly("1", "2", "3");
    }

    @Test
    @DisplayName("More folders than one query can ask about are all still read")
    void moreFoldersThanOneQueryAreAllRead() {
        var folders = IntStream.range(0, 51)
                .mapToObj("{'id': 'meeting-%d', 'mimeType': 'application/vnd.google-apps.folder'}"::formatted)
                .collect(Collectors.joining(","));
        answer("'meeting-0' in parents", "{'files': [{'id': 'first', 'name': 'a'}]}");
        answer("'meeting-50' in parents", "{'files': [{'id': 'last', 'name': 'b'}]}");
        answer("'google-meet' in parents", "{'files': [" + folders + "]}");

        assertThat(folder.list()).extracting(FolderFile::id).containsExactly("first", "last");
    }

    @Test
    @DisplayName("A shortcut, which is what an attendee gets, is read as the document it points at")
    void aShortcutIsReadAsTheDocumentItPointsAt() {
        answer("'google-meet' in parents", """
                {'files': [{'id': 'shortcut', 'name': 'Retro - Transcript',
                            'mimeType': 'application/vnd.google-apps.shortcut',
                            'shortcutDetails': {'targetId': 'doc', 'targetMimeType': '%s'}}]}""".formatted(MEET_DOC, null));
        answers.put("/files/doc/export", new MockLowLevelHttpResponse().setContent("Priya: done."));

        assertThat(folder.read(folder.list().getFirst())).isEqualTo("Priya: done.");
    }

    @Test
    @DisplayName("Shortcuts are listed after real files, so a dead one does not hide the file")
    void shortcutsAreListedLast() {
        answer("'google-meet' in parents", """
                {'files': [{'id': 'retro', 'mimeType': 'application/vnd.google-apps.folder'}]}""");
        answer("'retro' in parents", """
                {'files': [{'id': 's', 'name': 'Retro - Transcript',
                            'shortcutDetails': {'targetId': 'dead', 'targetMimeType': '%s'}},
                           {'id': 'real', 'name': 'Retro - Transcript'}]}""".formatted(MEET_DOC, null));

        assertThat(folder.list()).extracting(FolderFile::id).containsExactly("real", "dead");
    }

    @Test
    @DisplayName("A Google Doc is exported as text, and any other file downloaded")
    void aDocIsExportedAndAnyOtherFileDownloaded() {
        answers.put("/files/doc/export", new MockLowLevelHttpResponse().setContent("exported"));
        answers.put("/files/text", new MockLowLevelHttpResponse().setContent("downloaded"));

        assertThat(folder.read(new FolderFile("doc", "", "a", "", MEET_DOC, null)))
                .isEqualTo("exported");
        assertThat(asked.getLast()).contains("mimeType=text/plain");
        assertThat(folder.read(new FolderFile("text", "", "b", "", "text/plain", null)))
                .isEqualTo("downloaded");
    }

    @Test
    @DisplayName("A file that cannot be read throws, rather than seeming to have no text")
    void aFileThatCannotBeReadThrows() {
        answers.put(
                "/files/doc", new MockLowLevelHttpResponse().setStatusCode(500).setContent("backend error"));

        assertThatThrownBy(() -> folder.read(new FolderFile("doc", "", "Retro - Transcript", "", MEET_DOC, null)))
                .hasMessageContaining("Retro - Transcript");
    }
}

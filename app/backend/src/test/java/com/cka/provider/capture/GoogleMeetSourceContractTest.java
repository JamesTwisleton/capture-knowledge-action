package com.cka.provider.capture;

import com.google.api.client.http.LowLevelHttpRequest;
import com.google.api.client.http.LowLevelHttpResponse;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpRequest;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import com.google.api.services.drive.Drive;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import tools.jackson.databind.json.JsonMapper;

/** Google's own client, over a made-up Drive that files meetings as Meet does: a folder for each. */
@DisplayName("Google Drive, as a place meetings are captured from")
class GoogleMeetSourceContractTest extends CaptureContract {

    /** By the meeting's folder. {@code null} for a transcript that cannot be read. */
    private final Map<String, Meeting> meetings = new LinkedHashMap<>();

    private boolean reachable = true;

    private record Meeting(String title, String transcript) {}

    private final MockHttpTransport drive = new MockHttpTransport() {
        @Override
        public LowLevelHttpRequest buildRequest(String method, String url) {
            return new MockLowLevelHttpRequest(url) {
                @Override
                public LowLevelHttpResponse execute() {
                    return answer(URLDecoder.decode(url, StandardCharsets.UTF_8));
                }
            };
        }
    };

    private MockLowLevelHttpResponse answer(String asked) {
        if (!reachable) {
            return refused();
        }
        for (var meeting : meetings.entrySet()) {
            if (asked.contains("/files/transcript-" + meeting.getKey() + "/export")) {
                var transcript = meeting.getValue().transcript();
                return transcript == null ? refused() : new MockLowLevelHttpResponse().setContent(transcript);
            }
        }
        if (asked.contains("'google-meet' in parents")) {
            return files(meetings.keySet().stream()
                    .map(folder -> Map.<String, Object>of(
                            "id", folder, "name", "a", "mimeType", "application/vnd.google-apps.folder"))
                    .toList());
        }
        if (asked.contains("in parents")) {
            return files(meetings.entrySet().stream()
                    .filter(meeting -> asked.contains("'" + meeting.getKey() + "' in parents"))
                    .map(meeting -> Map.<String, Object>of(
                            "id",
                            "transcript-" + meeting.getKey(),
                            "parents",
                            List.of(meeting.getKey()),
                            "name",
                            meeting.getValue().title() + " – Transcript",
                            "mimeType",
                            "application/vnd.google-apps.document"))
                    .toList());
        }
        return json(Map.of("id", "google-meet", "name", "Google Meet"));
    }

    private static MockLowLevelHttpResponse refused() {
        return new MockLowLevelHttpResponse().setStatusCode(401).setContent("invalid token " + TOKEN);
    }

    private static MockLowLevelHttpResponse files(List<Map<String, Object>> files) {
        return json(Map.of("files", files));
    }

    private static MockLowLevelHttpResponse json(Object answer) {
        return new MockLowLevelHttpResponse()
                .setContentType("application/json")
                .setContent(JsonMapper.shared().writeValueAsString(answer));
    }

    @Override
    MeetingSource source() {
        var client = new Drive.Builder(drive, GsonFactory.getDefaultInstance(), null)
                .setApplicationName("test")
                .build();
        return new GoogleMeetSource(new GoogleDriveRecordingFolder(client, "google-meet"), Duration.ZERO);
    }

    @Override
    String providerName() {
        return "google-drive";
    }

    @Override
    void addMeeting(String title, String speech) {
        meetings.put("folder-" + meetings.size() + "-", new Meeting(title, speech));
    }

    /** Meet makes the document first and writes into it later. */
    @Override
    Runnable addUnfinished(String title, String speech) {
        var folder = "folder-" + meetings.size() + "-";
        meetings.put(folder, new Meeting(title, ""));
        return () -> meetings.put(folder, new Meeting(title, speech));
    }

    @Override
    void addUnreadable(String title) {
        addMeeting(title, null);
    }

    @Override
    void becomeUnreachable() {
        reachable = false;
    }
}

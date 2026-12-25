package com.cka.provider.capture;

import com.cka.provider.ProviderHealth;
import com.google.api.client.http.HttpResponseException;
import com.google.api.services.drive.Drive;
import com.google.api.services.drive.model.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.stereotype.Component;

/**
 * One Google Drive folder, as {@link GoogleMeetSource} sees it (T09, second pass). Everything that
 * knows Drive exists is here; nothing here decides anything.
 *
 * <p>Read-only, and one folder with the folders directly inside it. The OAuth scope is
 * {@code drive.readonly} and every query is fenced to those, so the worst a bug here can do is
 * read something it should not have — CKA never writes to Drive, and the recordings are the one
 * thing it cannot replace.
 */
@Component
@ConditionalOnProperty(prefix = "cka.provider", name = "capture", havingValue = "google-drive")
public class GoogleDriveRecordingFolder implements RecordingFolder {

    /**
     * What Drive calls a Google Doc. Meet writes transcripts and Gemini notes as Docs rather than
     * text files, and a Doc has no bytes to download — it has to be exported to a format, which
     * is why {@link #read} cannot be a plain media download.
     */
    private static final String GOOGLE_DOC = "application/vnd.google-apps.document";

    /**
     * Asked for by name, because the default is a much smaller set and a missing field comes back
     * as {@code null} rather than as an error — an omission here would surface as a
     * {@code NullPointerException} in the watcher, a layer away from its cause.
     */
    private static final String FIELDS =
            "nextPageToken, files(id, name, parents, mimeType, webViewLink, shortcutDetails(targetId, targetMimeType))";

    private static final String FOLDER = "application/vnd.google-apps.folder";

    /** How many folders one query asks about, so a year of meetings is a few requests a poll. */
    private static final int FOLDERS_PER_QUERY = 50;

    private final Drive drive;
    private final String folderId;

    GoogleDriveRecordingFolder(Drive drive, @Value("${cka.capture.google-drive.folder-id}") String folderId) {
        // Checked here as the credentials are, so a missing one is a sentence at startup rather
        // than a query for "'' in parents" failing on every poll.
        if (folderId == null || folderId.isBlank()) {
            throw new IllegalStateException("No Google Drive folder: set GOOGLE_DRIVE_FOLDER_ID in app/.env "
                    + "(cka.capture.google-drive.folder-id), or set CKA_PROVIDER_CAPTURE=none to start the "
                    + "stack without capture.");
        }
        this.drive = drive;
        this.folderId = folderId;
    }

    /**
     * The folder's own files and those one level down. Since July 2026 Meet puts each meeting in
     * its own folder inside "Google Meet", and moves the old "Meet Recordings" in beside them, so
     * the configured folder may hold nothing but folders.
     *
     * <p>Shortcuts last, because the watcher keeps the first of two files with one name, and a
     * shortcut may point at something this account cannot open.
     */
    @Override
    public List<FolderFile> list() {
        try {
            var files = new ArrayList<File>();
            var folders = new ArrayList<String>();
            for (var file : filesIn(List.of(folderId))) {
                if (FOLDER.equals(file.getMimeType())) {
                    folders.add(file.getId());
                } else {
                    files.add(file);
                }
            }
            for (int from = 0; from < folders.size(); from += FOLDERS_PER_QUERY) {
                var batch = folders.subList(from, Math.min(from + FOLDERS_PER_QUERY, folders.size()));
                filesIn(batch).stream()
                        .filter(file -> !FOLDER.equals(file.getMimeType()))
                        .forEach(files::add);
            }
            return files.stream()
                    .sorted(Comparator.comparing(file -> file.getShortcutDetails() != null))
                    .map(this::folderFile)
                    .toList();
        } catch (IOException e) {
            // Unchecked, because ContentListener's contract has no checked exception and the
            // watcher is the one place that decides what a failed look means — it logs and polls
            // again. Wrapping here keeps that decision in one place rather than two.
            throw failed("Could not list the Drive folder " + folderId, e);
        }
    }

    /**
     * Every page, not the first. Drive returns 100 files by default and a team's recordings
     * folder passes that within a few months — at which point the watcher would stop seeing new
     * meetings, silently, because the ones it can see are all already handed on.
     *
     * <p>{@code trashed = false} because a deleted recording is still returned otherwise, and
     * re-capturing something somebody deliberately threw away is the one outcome nobody wants.
     */
    private List<File> filesIn(List<String> folderIds) throws IOException {
        var inAnyOfThem =
                folderIds.stream().map(id -> "'" + id + "' in parents").collect(Collectors.joining(" or ", "(", ")"));
        var files = new ArrayList<File>();
        String page = null;
        do {
            var response = drive.files()
                    .list()
                    .setQ(inAnyOfThem + " and trashed = false")
                    .setFields(FIELDS)
                    .setPageSize(100)
                    .setPageToken(page)
                    .execute();
            files.addAll(response.getFiles());
            page = response.getNextPageToken();
        } while (page != null);
        return files;
    }

    /**
     * A shortcut stands for the file it points at: somebody who attended a meeting but did not
     * host it gets shortcuts, and a shortcut has no content of its own to read.
     */
    private FolderFile folderFile(File file) {
        var shortcut = file.getShortcutDetails();
        var parent = file.getParents() == null ? "" : file.getParents().getFirst();
        return shortcut == null
                ? new FolderFile(file.getId(), parent, file.getName(), linkFor(file), file.getMimeType())
                : new FolderFile(
                        shortcut.getTargetId(), parent, file.getName(), linkFor(file), shortcut.getTargetMimeType());
    }

    /**
     * A Doc is exported as plain text; anything else is read as it is. A recording has no text
     * worth returning and is never asked for — the watcher reads a transcript and notes, and
     * takes only the link from a recording.
     */
    @Override
    public String read(FolderFile file) {
        try {
            var bytes = GOOGLE_DOC.equals(file.mimeType())
                    ? drive.files()
                            .export(file.id(), "text/plain")
                            .executeMedia()
                            .getContent()
                    : drive.files().get(file.id()).executeMedia().getContent();
            try (bytes) {
                return new String(bytes.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            // Thrown, not reported as empty, so the watcher can tell a failure from no text.
            throw failed("Could not read \"" + file.name() + "\" from Drive", e);
        }
    }

    private static IllegalStateException failed(String what, IOException e) {
        return refusal(e)
                .map(refusal -> new IllegalStateException(what + ": " + refusal))
                .orElseGet(() -> new IllegalStateException(what, e));
    }

    /**
     * A refusal in CKA's words, because Google's go to the log and the status page, and may quote the token. One
     * of the sign-in, such as a refresh token that has been withdrawn, comes wrapped.
     */
    private static Optional<String> refusal(Exception e) {
        return NestedExceptionUtils.getMostSpecificCause(e) instanceof HttpResponseException refused
                ? Optional.of("Google answered " + refused.getStatusCode() + (refused == e ? "" : " to CKA's sign-in"))
                : Optional.empty();
    }

    /**
     * One cheap call against the configured folder. Asking Drive for the folder itself rather
     * than listing its contents, because the question is whether the credential works and the
     * folder is reachable — not how much is in it.
     */
    @Override
    public ProviderHealth checkHealth() {
        try {
            var folder = drive.files().get(folderId).setFields("id, name").execute();
            return ProviderHealth.up("watching the Drive folder \"" + folder.getName() + "\"");
        } catch (Exception e) {
            var what = "cannot reach the Drive folder " + folderId;
            return refusal(e)
                    .map(refusal -> ProviderHealth.down(what + ": " + refusal))
                    .orElseGet(() -> ProviderHealth.down(what, e));
        }
    }

    /**
     * {@code webViewLink} is what opens the file in a browser, which is what a person clicking
     * through from a vault note wants. Drive omits it for some files, so a note always has
     * something to link to even then.
     */
    private String linkFor(File file) {
        return file.getWebViewLink() != null
                ? file.getWebViewLink()
                : "https://drive.google.com/file/d/" + file.getId() + "/view";
    }
}

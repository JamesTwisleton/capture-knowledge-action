package com.cka.provider.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.cka.core.CapturedContent;
import com.cka.core.PageReference;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.provider.ProviderHealth;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * T06 against a real directory. There is nothing to mock: the whole of this provider is what it
 * writes and where, so a stubbed filesystem would assert the test's own idea of the answer.
 */
@DisplayName("The Markdown vault writes one readable note per captured item")
class MarkdownVaultKnowledgeProviderTest {

    /** Pinned, so a disambiguating suffix is a value a test can name. */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-08T14:32:05Z"), ZoneOffset.UTC);

    @TempDir
    Path vault;

    private static final Summary SUMMARY = Summary.builder()
            .text("- #142 — agreed done, to be closed.")
            .producedBy(Provenance.builder()
                    .provider("anthropic")
                    .model("claude-sonnet-5")
                    .build())
            .promptVersion(3)
            .build();

    private static CapturedContent content(String title) {
        return CapturedContent.builder()
                .sourceUri("https://drive.google.com/file/d/abc123")
                .title(title)
                .contentType("Sprint Refinement")
                .transcript("Priya: #142 is merged and verified, so it can be closed.")
                .platformSummary("The team agreed #142 is done.")
                .build();
    }

    private MarkdownVaultKnowledgeProvider provider() {
        return new MarkdownVaultKnowledgeProvider(vault.toString(), CLOCK);
    }

    private static Path fileOf(PageReference page) {
        return Path.of(URI.create(page.location()));
    }

    private static String nameOf(PageReference page) {
        return fileOf(page).getFileName().toString();
    }

    private static String textOf(PageReference page) throws IOException {
        return Files.readString(fileOf(page));
    }

    /** Which of these the vault no longer has. Nothing ever has "gone", which so says if CKA is sure at all. */
    private Set<String> deleted(String... ids) {
        return provider().deleted("default", Set.of(ids));
    }

    private static void noteWithId(Path file, String id) throws IOException {
        Files.writeString(file, "---\ntitle: Retro\ncka-id: " + id + "\n---\n\nBody.");
    }

    @Test
    @DisplayName("The note is named after the item and lands in the vault")
    void theNoteIsNamedAfterTheItem() {
        var page = provider().store("default", content("Sprint Refinement 2026-10-07"), SUMMARY);

        assertThat(nameOf(page)).isEqualTo("Sprint Refinement 2026-10-07.md");
        assertThat(fileOf(page)).isRegularFile();
    }

    @Test
    @DisplayName("The reference points at something that opens, not an internal key")
    void theReferencePointsAtSomethingThatOpens() {
        // PageReference.location is what a person clicks in T16's stored knowledge view, so it
        // has to be openable rather than the vault-relative id repeated.
        var page = provider().store("default", content("Sprint Refinement 2026-10-07"), SUMMARY);

        assertThat(page.location()).startsWith("file:").endsWith(".md").contains("Sprint%20Refinement");
    }

    @Test
    @DisplayName("The note carries the transcript and the summary, both labelled")
    void theNoteCarriesTheTranscriptAndTheSummary() throws IOException {
        var page = provider().store("default", content("Sprint Refinement 2026-10-07"), SUMMARY);

        assertThat(textOf(page))
                .contains("- #142 — agreed done, to be closed.")
                .contains("Priya: #142 is merged and verified, so it can be closed.")
                .contains("\n# Summary\n")
                .contains("\n# Transcript\n");
    }

    @Test
    @DisplayName("A stored note is read back as it was written, apart from its properties")
    void aStoredNoteIsReadBack() throws IOException {
        var page = provider().store("default", content("Refinement"), SUMMARY);
        var written = textOf(page);

        var read = provider().read("default", page.id(), "Refinement").orElseThrow();

        assertThat(read).startsWith("# Refinement\n").doesNotContain("cka-pipeline");
        assertThat(written).endsWith("\n---\n\n" + read);
    }

    @Test
    @DisplayName("A note from before T24, known by its path, is read there, if its title and pipeline are right")
    void aNoteFromBeforeIsReadByItsPath() throws IOException {
        // "Plan: A" and "Plan? A" are given the same file name, so a deleted note's can be reused.
        Files.writeString(vault.resolve("Plan A.md"), "---\ntitle: \"Plan? A\"\n---\n\nText\n");
        assertThat(provider().read("default", "Plan A.md", "Plan? A")).contains("Text\n");
        assertThat(provider().read("default", "Plan A.md", "Plan: A")).isEmpty();
        assertThat(provider().read("team-b", "Plan A.md", "Plan? A")).isEmpty();

        Files.delete(vault.resolve("Plan A.md"));
        var later = provider().store("default", content("Plan? A"), SUMMARY);
        assertThat(nameOf(later)).isEqualTo("Plan A.md");
        assertThat(provider().read("default", "Plan A.md", "Plan? A"))
                .as("the later meeting's note has an ID of its own")
                .isEmpty();
    }

    @Test
    @DisplayName("What is not a readable note is not found: a folder, a missing vault, a name no file can have")
    void whatIsNotANoteIsNotFound() throws IOException {
        Files.writeString(vault.resolve("broken.md"), "---\ntitle: [\n---\nText");
        Files.writeString(vault.resolve("plain.md"), "No properties.");
        for (var id : List.of("", ".", "broken.md", "plain.md", "plain.md/x.md", "nul\0.md")) {
            assertThat(provider().read("default", id, "Refinement")).as(id).isEmpty();
        }
        assertThat(new MarkdownVaultKnowledgeProvider(vault.resolve("gone").toString(), CLOCK)
                        .read("default", "a.md", "Refinement"))
                .isEmpty();
    }

    @Test
    @DisplayName("A vault that is itself a link can be read")
    void aLinkedVaultIsRead() throws IOException {
        var page = provider().store("default", content("Refinement"), SUMMARY);
        var link = Files.createSymbolicLink(vault.resolve("link"), vault);

        assertThat(new MarkdownVaultKnowledgeProvider(link.toString(), CLOCK).read("default", page.id(), "Refinement"))
                .isPresent();
    }

    @Test
    @DisplayName("Two pipelines sharing a vault each see only their own notes")
    void twoPipelinesSeeOnlyTheirOwnNotes() {
        var ours = provider().store("team-a", content("Stand-up"), SUMMARY).id();

        assertThat(provider().deleted("team-a", Set.of(ours))).isEmpty();
        assertThat(provider().deleted("team-b", Set.of(ours))).containsExactly(ours);
        assertThat(provider().read("team-a", ours, "Stand-up")).isPresent();
        assertThat(provider().read("team-b", ours, "Stand-up")).isEmpty();
    }

    @ParameterizedTest
    @DisplayName("A note with no pipeline of ours belongs to the first one, as every note once did")
    @ValueSource(
            strings = {"", "cka-pipeline:\n", "cka-pipeline: \"\"\n", "cka-pipeline: []\n", "pipeline: Q4 sales\n"})
    void aNoteWithNoPipelineBelongsToTheFirst(String property) throws IOException {
        Files.writeString(vault.resolve("Old.md"), "---\ncka-id: a\n" + property + "---\n");

        assertThat(deleted("a")).isEmpty();
        assertThat(provider().deleted("team-b", Set.of("a"))).containsExactly("a");
    }

    @Test
    @DisplayName("A note Obsidian has edited, or that was filed into a folder, is still found")
    void aNoteObsidianEditedOrFiledIsStillFound() throws IOException {
        // Editing any property in Obsidian's panel rewrites the front matter, values unquoted, and
        // filing a note into a folder moves it. Missing either would read as a deleted note, and
        // the meeting would be summarised again.
        Files.createDirectories(vault.resolve("Refinements"));
        noteWithId(vault.resolve("Refinements/Edited.md"), "0f8fad5b-d9cb-469f-a165-70867728950e");
        Files.createDirectories(vault.resolve(".trash"));
        noteWithId(vault.resolve(".trash/Gone.md"), "binned");

        assertThat(deleted("0f8fad5b-d9cb-469f-a165-70867728950e", "binned")).containsExactly("binned");
        assertThat(provider().read("default", "0f8fad5b-d9cb-469f-a165-70867728950e", "Another title"))
                .contains("Body.\n");
    }

    @Test
    @DisplayName("Of a note and its copy, one is enough, and the same one is always read")
    void aCopiedNoteIsStillThere() throws IOException {
        var page = provider().store("default", content("Retro"), SUMMARY);
        Files.writeString(vault.resolve("A copy.md"), textOf(page) + "Written into the copy.");

        assertThat(provider().read("default", page.id(), "Retro").orElseThrow()).contains("Written into the copy.");
        Files.delete(vault.resolve("A copy.md"));
        assertThat(deleted(page.id())).isEmpty();
        Files.delete(fileOf(page));
        assertThat(deleted(page.id())).containsExactly(page.id());
    }

    @Test
    @DisplayName("While a note's front matter cannot be read, no note counts as deleted")
    void unreadableFrontMatterMakesTheAnswerIncomplete() throws IOException {
        // Somebody's own note, opening with a rule. It may be the one that seems to be missing.
        assertThat(deleted("gone")).containsExactly("gone");
        Files.writeString(vault.resolve("Mine.md"), "---\nAgenda: items: x\n---\n");

        assertThat(deleted("gone")).isEmpty();
    }

    @Test
    @DisplayName("A value Obsidian left unquoted is read as written, not as a time or a date")
    void anUnquotedValueIsReadAsWritten() throws IOException {
        noteWithId(vault.resolve("a.md"), "1:1");
        noteWithId(vault.resolve("b.md"), "2026-11-08");

        assertThat(deleted("1:1", "2026-11-08", "gone")).containsExactly("gone");
    }

    @Test
    @DisplayName("A note filed into a folder that is a link is still found, though not shown")
    void aNoteFiledIntoALinkedFolderIsFound(@TempDir Path elsewhere) throws IOException {
        noteWithId(elsewhere.resolve("Filed.md"), "filed");
        Files.createSymbolicLink(vault.resolve("Archive"), elsewhere);

        assertThat(deleted("filed", "gone")).containsExactly("gone");
        assertThat(provider().read("default", "filed", "Retro"))
                .as("what is outside the vault")
                .isEmpty();
    }

    @Test
    @DisplayName("While a linked folder is out of reach, no note counts as deleted")
    void aLinkThatLeadsNowhereMakesTheAnswerIncomplete() throws IOException {
        Files.createSymbolicLink(vault.resolve("Archive"), vault.resolve("unmounted"));

        assertThat(deleted("gone")).isEmpty();
    }

    @Test
    @DisplayName("A vault that is a link leading nowhere is an error, not an empty vault")
    void aVaultThatLeadsNowhereIsAnError() throws IOException {
        var link = Files.createSymbolicLink(vault.resolve("link"), vault.resolve("unmounted"));
        var provider = new MarkdownVaultKnowledgeProvider(link.toString(), CLOCK);

        assertThatThrownBy(() -> provider.deleted("default", Set.of("a"))).isInstanceOf(UncheckedIOException.class);
    }

    @Test
    @DisplayName("A link back to a folder already being read does not stop the check")
    void aLinkLoopDoesNotMakeTheAnswerIncomplete() throws IOException {
        Files.createSymbolicLink(vault.resolve("Loop"), vault);

        assertThat(deleted("gone")).containsExactly("gone");
    }

    @Test
    @DisplayName("A vault reached through a link is read like any other")
    void aVaultReachedThroughALinkIsRead() throws IOException {
        Files.createDirectories(vault.resolve("real"));
        var link = Files.createSymbolicLink(vault.resolve("link"), vault.resolve("real"));
        var linked = new MarkdownVaultKnowledgeProvider(link.toString(), CLOCK);
        var page = linked.store("default", content("Retro"), SUMMARY);

        assertThat(linked.deleted("default", Set.of(page.id()))).isEmpty();
        assertThat(linked.read("default", page.id(), "Retro")).isPresent();
    }

    @Test
    @DisplayName("While a folder cannot be opened no note counts as deleted, unless it is a hidden one")
    void aFolderThatCannotBeOpenedMakesTheAnswerIncomplete() throws IOException {
        var hidden = Files.createDirectories(vault.resolve(".locked"));
        var shown = Files.createDirectories(vault.resolve("locked"));
        // Root opens anything, as in a container; there is nothing to see there.
        assumeFalse("root".equals(System.getProperty("user.name")));
        try {
            Files.setPosixFilePermissions(hidden, Set.of());
            assertThat(deleted("gone")).containsExactly("gone");

            Files.setPosixFilePermissions(shown, Set.of());
            assertThat(deleted("gone")).isEmpty();
        } finally {
            Files.setPosixFilePermissions(hidden, PosixFilePermissions.fromString("rwx------"));
            Files.setPosixFilePermissions(shown, PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    @DisplayName("The note links back to the recording it came from")
    void theNoteLinksBackToTheRecording() throws IOException {
        var page = provider().store("default", content("Sprint Refinement 2026-10-07"), SUMMARY);

        assertThat(textOf(page)).contains("[Recording](https://drive.google.com/file/d/abc123");
    }

    @Test
    @DisplayName("A file on CKA's machine is named and is no link, because it opens nothing for whoever reads the note")
    void aLocalSourceIsNoLink() throws IOException {
        var dropped = CapturedContent.builder()
                .sourceUri("file:///data/transcripts/Retro.vtt")
                .title("Retro")
                .contentType("Retro")
                .transcript("Priya: 142 is merged.")
                .build();

        assertThat(textOf(provider().store("default", dropped, SUMMARY)))
                .contains("· From `file:///data/transcripts/Retro.vtt`\n");
    }

    @Test
    @DisplayName("Front matter records the content type, the model and the prompt version")
    void frontMatterRecordsProvenance() throws IOException {
        // Obsidian reads YAML front matter as a note's properties, so this is what makes the
        // vault searchable by type and traceable to the model and prompt that produced it —
        // the same facts T14 records in the audit chain, readable without the application.
        var note = textOf(provider().store("default", content("Sprint Refinement 2026-10-07"), SUMMARY));

        assertThat(note).startsWith("---\n");
        assertThat(note).containsSubsequence("---", "content-type:", "Sprint Refinement", "---");
        assertThat(note).contains("anthropic").contains("claude-sonnet-5").contains("prompt-version: 3");
    }

    @Test
    @DisplayName("The content type is a wiki link, so Obsidian groups notes by it")
    void theContentTypeIsAWikiLink() throws IOException {
        var note = textOf(provider().store("default", content("Sprint Refinement 2026-10-07"), SUMMARY));

        assertThat(note).contains("Capture type: [[Sprint Refinement]]");
    }

    @Test
    @DisplayName("An undetermined type says so, and is not a wiki link")
    void anUndeterminedTypeSaysSo() throws IOException {
        // [[Unknown]] would give Obsidian a page collecting every note CKA could not identify,
        // which is a worse thing to have than no page. The line says which prompt ran instead.
        var undetermined = CapturedContent.builder()
                .sourceUri("https://drive.google.test/x")
                .title("Copy of Meeting started 2026/06/27 21:43 BST")
                .contentType(CapturedContent.UNKNOWN_CONTENT_TYPE)
                .transcript("Priya: hello.")
                .build();

        var note = textOf(provider().store("default", undetermined, SUMMARY));

        assertThat(note).contains("Capture type: unknown, used default summary prompt");
        assertThat(note).doesNotContain("[[Unknown]]");
    }

    @Test
    @DisplayName("The note says who summarised it, not only the front matter")
    void theNoteSaysWhoSummarisedIt() throws IOException {
        // The front matter is Obsidian's property panel and the search index; this is for the
        // person reading the page, who should not have to open a drawer to learn which model
        // wrote what they are reading.
        var note = textOf(provider().store("default", content("Sprint Refinement"), SUMMARY));

        assertThat(note).contains("Summarised by anthropic/claude-sonnet-5, prompt v3");
    }

    @Test
    @DisplayName("A summary's own headings are pushed below the section heading above them")
    void aSummarysOwnHeadingsArePushedBelow() throws IOException {
        // An LLM writes whatever heading levels it likes, and in practice starts at "#". Left
        // alone, its first heading renders *larger* than the "Summary" heading above it and the
        // page reads as three documents pasted together.
        var withHeadings = Summary.builder()
                .text("# Meeting Summary\n\n## What was decided\n\n- A thing.\n\n### Detail\n\nMore.")
                .producedBy(SUMMARY.producedBy())
                .promptVersion(1)
                .build();

        var note = textOf(provider().store("default", content("Sprint Refinement"), withHeadings));

        assertThat(note).contains("\n# Summary\n");
        assertThat(note).contains("\n## Meeting Summary\n");
        assertThat(note).contains("\n### What was decided\n");
        assertThat(note).contains("\n#### Detail\n");
        // The model's structure survives the shift; only its depth changes.
        assertThat(note).doesNotContain("\n# Meeting Summary");
    }

    @Test
    @DisplayName("A comment inside a code block in a summary is not mistaken for a heading")
    void aCommentInACodeBlockIsNotAHeading() throws IOException {
        var withCode = Summary.builder()
                .text("# Decisions\n\n```bash\n# install deps\nnpm ci\n```")
                .producedBy(SUMMARY.producedBy())
                .promptVersion(1)
                .build();

        var note = textOf(provider().store("default", content("Sprint Refinement"), withCode));

        assertThat(note).contains("## Decisions").contains("\n# install deps\n");
    }

    @Test
    @DisplayName("A summary that already starts below the section heading is left alone")
    void aSummaryThatAlreadyStartsBelowIsLeftAlone() throws IOException {
        var alreadyDeep = Summary.builder()
                .text("## Decisions\n\n- A thing.")
                .producedBy(SUMMARY.producedBy())
                .promptVersion(1)
                .build();

        var note = textOf(provider().store("default", content("Sprint Refinement"), alreadyDeep));

        assertThat(note).contains("## Decisions").doesNotContain("### Decisions");
    }

    @Test
    @DisplayName("A title that would be an illegal filename is still written")
    void aTitleThatWouldBeAnIllegalFilenameIsStillWritten() {
        // Meeting titles are whatever someone typed into a calendar invite. A slash is a
        // directory separator, and the rest are rejected outright by Windows and by some
        // network filesystems — none of that should cost the team a captured meeting.
        var page = provider().store("default", content("Q3/Q4 planning: \"scope\" <draft> | v2?"), SUMMARY);

        assertThat(fileOf(page)).isRegularFile();
        // Spaces stay: legal everywhere, and what makes a vault readable. What has to go is the
        // set that is not legal — separators, and the characters Windows rejects outright.
        assertThat(nameOf(page)).doesNotContain("/", "\\", ":", "*", "?", "\"", "<", ">", "|");
    }

    @Test
    @DisplayName("A title too long for a filesystem is cut on a character boundary")
    void aTitleTooLongForAFilesystemIsCut() {
        // Filesystems cap a name at 255 *bytes*, and a Japanese character is three of them — so
        // a title well short of 255 characters can still be too long, and cutting the string
        // rather than the bytes can slice a character in half and leave invalid UTF-8 in a name.
        var page = provider().store("default", content("会議".repeat(200)), SUMMARY);

        assertThat(fileOf(page)).isRegularFile();
        assertThat(nameOf(page).getBytes(StandardCharsets.UTF_8)).hasSizeLessThan(255);
        assertThat(nameOf(page)).doesNotContain("\uFFFD").endsWith(".md");
    }

    @Test
    @DisplayName("A title cannot write outside the vault")
    void aTitleCannotWriteOutsideTheVault() throws IOException {
        // The title reaches here from a capture provider, which got it from a meeting platform.
        // Treating it as a path would make "../" in a calendar invite enough to write anywhere
        // the backend can reach.
        var page = provider().store("default", content("../../etc/passwd"), SUMMARY);

        assertThat(fileOf(page).normalize()).startsWith(vault);
        try (var inVault = Files.walk(vault)) {
            assertThat(inVault.filter(Files::isRegularFile))
                    .allSatisfy(f -> assertThat(f).hasParent(vault));
        }
    }

    @Test
    @DisplayName("A second item with the same title does not overwrite the first")
    void aSecondItemWithTheSameTitleDoesNotOverwriteTheFirst() throws IOException {
        var first = provider().store("default", content("Stand-up"), SUMMARY);
        var second = provider()
                .store(
                        "default",
                        content("Stand-up"),
                        Summary.builder()
                                .text("A different summary.")
                                .producedBy(SUMMARY.producedBy())
                                .promptVersion(SUMMARY.promptVersion())
                                .build());

        assertThat(nameOf(first)).isEqualTo("Stand-up.md");
        // Underscored, for two reasons. A title often carries a date of its own, so a
        // space-joined suffix would leave a reader guessing which date is the meeting's; and an
        // underscore needs no escaping in either of Obsidian's link styles, where a bracket
        // would end a [text](path) link early.
        // Named for when it was stored, so the note says which stand-up it was rather than only
        // that it was not the first. The clock is pinned, so this is the value and not a shape.
        assertThat(nameOf(second)).isEqualTo("Stand-up_2026-11-08_143205.md");
        // Nothing in the name needs escaping in a Markdown link target beyond the spaces the
        // title itself contributes, which Obsidian encodes.
        assertThat(nameOf(second)).doesNotContain("(", ")", "[", "]");
        assertThat(textOf(first)).contains("- #142 — agreed done, to be closed.");
        assertThat(textOf(second)).contains("A different summary.");
    }

    @Test
    @DisplayName("A vault directory that does not exist yet is created")
    void aVaultDirectoryThatDoesNotExistIsCreated() {
        // The volume is mounted empty on a fresh clone, and a missing directory must not cost
        // the first captured meeting — the same gap SqlitePersistenceConfiguration fills.
        var nested = vault.resolve("not/created/yet");

        var page = new MarkdownVaultKnowledgeProvider(nested.toString(), CLOCK)
                .store("default", content("Stand-up"), SUMMARY);

        assertThat(fileOf(page)).isRegularFile();
    }

    @Test
    @DisplayName("A vault that cannot say which one it is gets no note, however often it is tried")
    void noNoteWithoutAnId() throws IOException {
        Files.createDirectory(vault.resolve(".cka-vault-id"));

        assertThatThrownBy(() -> provider().store("default", content("Retro"), SUMMARY))
                .isInstanceOf(UncheckedIOException.class);

        try (var files = Files.list(vault)) {
            assertThat(files).containsExactly(vault.resolve(".cka-vault-id"));
        }
    }

    @Test
    @DisplayName("A stored note leaves nothing else in the vault but its hidden ID")
    void aStoredNoteLeavesNothingElseInTheVault() throws IOException {
        // The note is written to a temporary file and moved into place, so the vault must hold
        // the note and nothing else — a .cka-writing- file left behind would sit in somebody's
        // Obsidian folder, and an empty .md would show there as a blank note.
        provider().store("default", content("Sprint Refinement 2026-10-07"), SUMMARY);

        try (var files = Files.list(vault)) {
            assertThat(files.filter(file -> !file.endsWith(".cka-vault-id")))
                    .singleElement()
                    .satisfies(f -> {
                        assertThat(f.getFileName().toString()).isEqualTo("Sprint Refinement 2026-10-07.md");
                        assertThat(f).isNotEmptyFile();
                    });
        }
    }

    @Test
    @DisplayName("The note is readable by someone other than the process that wrote it")
    void theNoteIsReadableByOthers() throws IOException {
        // The whole point of a vault on a mounted volume is that a person opens it on the host
        // while CKA writes from inside a container — a different account on the same machine.
        // createTempFile creates owner-only and move carries that through, so without widening
        // it the note exists and nobody else can read it, which an acceptance run found on Linux
        // and a Mac never shows because Docker Desktop maps the uid.
        var page = provider().store("default", content("Sprint Refinement 2026-10-07"), SUMMARY);

        var permissions = Files.getPosixFilePermissions(fileOf(page));
        assertThat(permissions).contains(PosixFilePermission.GROUP_READ, PosixFilePermission.OTHERS_READ);
    }

    @Test
    @DisplayName("The health check reports up when the vault can be written to")
    void theHealthCheckReportsUpWhenTheVaultCanBeWrittenTo() {
        var health = provider().checkHealth();

        assertThat(health.up()).isTrue();
        assertThat(health.detail()).contains(vault.toString());
    }

    @Test
    @DisplayName("The health check does not create a missing vault, which would read as every note deleted")
    void theHealthCheckDoesNotCreateTheVault() {
        var missing = vault.resolve("unmounted");

        assertThat(new MarkdownVaultKnowledgeProvider(missing.toString(), CLOCK).checkHealth())
                .isEqualTo(ProviderHealth.down("there is no vault at " + missing + ". The first note creates it"));
        assertThat(missing).doesNotExist();
    }

    @Test
    @DisplayName("The health check reports down, and says why, when the vault is a file")
    void theHealthCheckReportsDownWhenTheVaultIsAFile() throws IOException {
        // A mount gone wrong is the realistic failure: the path resolves to something that is
        // not a directory, and every write would fail. checkHealth reports; it must not throw.
        var notADirectory = Files.writeString(vault.resolve("oops.txt"), "not a vault");

        var health = new MarkdownVaultKnowledgeProvider(notADirectory.toString(), CLOCK).checkHealth();

        assertThat(health.up()).isFalse();
        assertThat(health.detail()).endsWith(notADirectory + ": FileSystemException");
    }

    @Test
    @DisplayName("The health check leaves nothing behind in the vault")
    void theHealthCheckLeavesNothingBehind() throws IOException {
        var subject = provider();
        subject.checkHealth();
        subject.checkHealth();

        try (var files = Files.list(vault)) {
            assertThat(files).isEmpty();
        }
    }
}

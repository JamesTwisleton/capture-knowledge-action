package com.cka.demo;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/**
 * Puts real issue numbers into {@code docs/prd/meeting-script.md} (T22). Run it through
 * {@code app/scripts/fill-meeting-script.sh}. It refuses rather than guesses: a wrong number is only
 * noticed after several people have recorded a call.
 */
public final class MeetingScript {

    /** Filled with a number no issue has. */
    static final String NO_SUCH_TICKET = "no-such-ticket";

    /** Transcribers tend to write smaller numbers as words, and the trigger check needs digits. */
    static final int LOWEST_SPOKEN = 10;

    /** Far enough past the newest issue that a few more can be created without reaching it. */
    static final int GAP = 50;

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{(.+?)}}");

    private MeetingScript() {}

    /** An issue as {@code gh issue list --json number,title} prints it. */
    record GitHubIssue(int number, String title) {}

    public static void main(String[] args) throws IOException {
        var onGitHub = List.of(JsonMapper.shared().readValue(System.in, GitHubIssue[].class));
        var filled = fill(Files.readString(Path.of(args[0])), SeedIssue.all(), onGitHub);
        System.out.writeBytes(filled.getBytes(StandardCharsets.UTF_8));
    }

    static String fill(String script, List<SeedIssue> seeds, List<GitHubIssue> onGitHub) {
        return PLACEHOLDER
                .matcher(script)
                .replaceAll(match -> String.valueOf(numberOf(match.group(1), seeds, onGitHub)));
    }

    private static int numberOf(String key, List<SeedIssue> seeds, List<GitHubIssue> onGitHub) {
        if (key.equals(NO_SUCH_TICKET)) {
            return GAP + onGitHub.stream().mapToInt(GitHubIssue::number).max().orElseThrow();
        }
        var title = seeds.stream()
                .filter(seed -> seed.key().equals(key))
                .map(SeedIssue::title)
                .findFirst()
                .orElseThrow(
                        () -> new IllegalStateException("The script names " + key + ", which is not a seed issue"));
        var numbers = onGitHub.stream()
                .filter(issue -> issue.title().equals(title))
                .map(GitHubIssue::number)
                .toList();
        if (numbers.size() != 1) {
            throw new IllegalStateException("Expected one issue titled \"" + title + "\", found " + numbers);
        }
        if (numbers.getFirst() < LOWEST_SPOKEN) {
            throw new IllegalStateException(key + " is number " + numbers.getFirst()
                    + "; it is read aloud, so it must be at least " + LOWEST_SPOKEN);
        }
        return numbers.getFirst();
    }
}

package com.cka.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Reads the guide and the code it describes, so it needs the whole repository and not only the back end. */
@DisplayName("The setup guide says what CKA really shows (T20)")
class SetupGuideTest {

    private static final Path REPOSITORY = Path.of("../..");
    private static final String GUIDE = read(REPOSITORY.resolve("docs/setup.md"));
    private static final String SETUP = read(REPOSITORY.resolve("app/setup.sh"));
    private static final String COMPOSE = read(REPOSITORY.resolve("app/docker-compose.yml"));

    @Test
    @DisplayName("Everything in bold is on a screen, or printed by a script")
    void boldWordsAreCkasOwn() {
        var screens =
                shownBy(Stream.concat(sources("app/frontend/app", ".tsx"), sources("app/frontend/components", ".tsx")));
        var printed = shownBy(Stream.of(
                        "app/setup.sh",
                        "app/start.sh",
                        "app/scripts/google-consent.sh",
                        "app/backend/src/main/java/com/cka/provider/capture/GoogleConsent.java")
                .map(REPOSITORY::resolve));

        var bold = found("\\*\\*([^*]+)\\*\\*");

        assertThat(bold).hasSizeGreaterThan(30);
        assertThat(bold).allSatisfy(words -> {
            var exactly = Pattern.quote(words).replaceAll("\\s+", "\\\\E\\\\s+\\\\Q");
            // A whole label on a screen, because "Try again" is also part of other sentences. From the
            // start of a line a script prints, because the rest of it can hold an address.
            var label = Pattern.compile("(?:^|['\">\n])\\s*" + exactly + "\\s*['\"<\n]");
            var line = Pattern.compile("[\"\n]\\s*" + exactly);
            assertThat(label.matcher(screens).find() || line.matcher(printed).find())
                    .as(words)
                    .isTrue();
        });
    }

    @Test
    @DisplayName("It has each question of setup.sh, in the same order")
    void hasEveryQuestion() {
        var question = Pattern.compile("(?m)^\\d of \\d\\. .+$");
        var asked = question.matcher(SETUP).results().map(MatchResult::group).toList();

        assertThat(asked).hasSize(5);
        assertThat(found("\\| \\*\\*(\\d of \\d\\. [^*]+)\\*\\*")).isEqualTo(asked);
    }

    @Test
    @DisplayName("Every script it runs is there to run, and every file it names is one CKA uses")
    void filesAreReal() {
        var scripts = found("(?m)^\\./(\\S+)$");
        assertThat(scripts).contains("app/setup.sh", "app/start.sh");
        assertThat(scripts)
                .allSatisfy(script -> assertThat(REPOSITORY.resolve(script)).isExecutable());

        var used = SETUP + COMPOSE;
        assertThat(found("app/((?:data|\\.env)[^\\s`]*)"))
                .contains("data/secrets/cka.access.local-password", "data/vault", ".env")
                .allSatisfy(file -> assertThat(used).contains(file.replace("data/secrets/", "")));
        assertThat(found("`([A-Z]+(?:_[A-Z]+)+)`"))
                .isNotEmpty()
                .allSatisfy(setting -> assertThat(COMPOSE).contains("${" + setting));
    }

    @Test
    @DisplayName("The command that stops CKA stops every container")
    void stopsEverything() {
        var containers = Pattern.compile("container_name: (\\S+)")
                .matcher(COMPOSE)
                .results()
                .map(container -> container.group(1))
                .toList();

        assertThat(found("`docker stop ([^`]+)`"))
                .singleElement()
                .satisfies(named -> assertThat(named.split(" ")).containsExactlyInAnyOrderElementsOf(containers));
    }

    @Test
    @DisplayName("The words it suggests saying ask for exactly one ticket to be closed")
    void theExampleWorks() {
        var spoken =
                found("(?m)^> (Let's look[^\\n]*(?:\\n> [^\\n]*)*)").getFirst().replace("\n> ", " ");
        var phrase = new TriggerPhrase(found("keeps \"([^\"]+)\"").getFirst());

        assertThat(read(REPOSITORY.resolve("app/.env.example"))).contains("CKA_TRIGGER_PHRASE=\"for the rubber duck\"");
        assertThat(Transcript.sentences(spoken)).anyMatch(sentence -> phrase.isSaidWith("2", sentence));
        assertThat(Transcript.sentences(spoken)).noneMatch(sentence -> phrase.isSaidWith("1", sentence));
    }

    private static List<String> found(String pattern) {
        return Pattern.compile(pattern)
                .matcher(GUIDE)
                .results()
                .map(match -> match.group(1))
                .toList();
    }

    private static String shownBy(Stream<Path> files) {
        return files.map(SetupGuideTest::read)
                // A comment is not shown to anybody.
                .map(source -> source.replaceAll("(?m)^\\s*(//|#|\\*|/\\*).*$", ""))
                .collect(Collectors.joining("\n"));
    }

    private static Stream<Path> sources(String folder, String suffix) {
        try (var files = Files.walk(REPOSITORY.resolve(folder))) {
            return files.filter(file -> file.toString().endsWith(suffix)).toList().stream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

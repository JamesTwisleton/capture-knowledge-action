package com.cka.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** Real files and real SQLite databases, with real data next to the demo's in every test. */
@DisplayName("The wipe reaches the demo's own database and vault, and nothing else (T19)")
class DemoDataTest {

    @TempDir
    private Path directory;

    private DemoFolders folders;
    private final List<JdbcTemplate> open = new ArrayList<>();

    @BeforeEach
    void installation() {
        folders = DemoFolders.in(directory);
    }

    @AfterEach
    void close() {
        open.forEach(DemoFolders::close);
    }

    /** Changes the installation, and says which database CKA opens and which vault it is told to use. */
    private interface Mistake {
        Setup make(DemoFolders folders) throws IOException;
    }

    private record Setup(Path database, String vault) {}

    /** Each has one thing wrong, and would reach real data if that one thing were allowed. */
    static Stream<Arguments> mistakes() {
        var hardlyUsed = Stream.of(
                        "INSERT INTO prompt (content_type, version, instructions) VALUES ('Retro', 1, 'x')",
                        "INSERT INTO prompt (content_type, version, instructions) VALUES ('General', 2, 'x')",
                        "INSERT INTO action_threshold (pipeline_id, mention, mention_floor, close)"
                                + " VALUES ('other', 0.9, 0.5, 0.9)",
                        "UPDATE action_threshold SET mention = 0.7",
                        "UPDATE action_threshold SET mention_floor = 0.4",
                        "UPDATE action_threshold SET close = 0.8",
                        "UPDATE action_threshold SET mention_moved_at = 1",
                        "UPDATE action_threshold SET mention_floor_moved_at = 1")
                .map(change ->
                        mistake("a real database where only this was done: " + change, "the database holds data", f -> {
                            realDatabaseWith(f, change);
                            return new Setup(f.database(), f.vault().toString());
                        }));
        return Stream.concat(
                hardlyUsed,
                Stream.of(
                        mistake(
                                "DB_PATH is the real database",
                                "not both directly inside",
                                f -> new Setup(
                                        f.data().resolve("db/cka.db"), f.vault().toString())),
                        mistake(
                                "VAULT_PATH is the real vault",
                                "not both directly inside",
                                f -> new Setup(
                                        f.database(), f.data().resolve("vault").toString())),
                        mistake(
                                "VAULT_PATH climbs out of data/demo",
                                "not both directly inside",
                                f -> new Setup(f.database(), f.data() + "/demo/../vault")),
                        mistake(
                                "VAULT_PATH is a relative path to the real vault",
                                "not both directly inside",
                                f -> new Setup(
                                        f.database(),
                                        Path.of("")
                                                .toAbsolutePath()
                                                .relativize(f.data().resolve("vault"))
                                                .toString())),
                        mistake(
                                "VAULT_PATH is the secrets",
                                "not both directly inside",
                                f -> new Setup(
                                        f.database(),
                                        f.data().resolve("secrets").toString())),
                        mistake(
                                "VAULT_PATH is all of data",
                                "not both directly inside",
                                f -> new Setup(f.database(), f.data().toString())),
                        mistake(
                                "VAULT_PATH is data/demo itself",
                                "not both directly inside",
                                f -> new Setup(f.database(), f.data() + "/demo")),
                        mistake("the demo's database is a link to the real one", "not both directly inside", f -> {
                            Files.createSymbolicLink(f.database(), f.data().resolve("db/cka.db"));
                            return new Setup(f.database(), f.vault().toString());
                        }),
                        mistake("the demo's vault is a link to the real one", "not both directly inside", f -> {
                            Files.createSymbolicLink(f.vault(), f.data().resolve("vault"));
                            return new Setup(f.database(), f.vault().toString());
                        }),
                        mistake("the demo's vault is a link to the secrets", "not both directly inside", f -> {
                            Files.createSymbolicLink(f.vault(), Path.of("../secrets"));
                            return new Setup(f.database(), f.vault().toString());
                        }),
                        // CKA's vault removes ".." before it follows links, so it writes to the real one. The system
                        // does not,
                        // and would end up in data/demo/vault.
                        mistake(
                                "the vault's path means the demo's only to the system",
                                "not both directly inside",
                                f -> {
                                    Files.createDirectories(f.data().resolve("demo/deep/er"));
                                    Files.createSymbolicLink(
                                            f.data().resolve("demo/link"),
                                            f.data().resolve("demo/deep/er"));
                                    return new Setup(f.database(), f.data() + "/demo/link/../../vault");
                                }),
                        mistake("the vault is another demo's", "not both directly inside", f -> {
                            var other = Files.createDirectories(f.data().resolve("copy/data/demo/vault"));
                            return new Setup(f.database(), other.toString());
                        }),
                        mistake("data/demo is a link to the folder of the real ones", "not both directly inside", f -> {
                            Files.delete(f.data().resolve("demo"));
                            Files.createSymbolicLink(
                                    f.data().resolve("demo"), f.data().resolve("db"));
                            Files.move(f.data().resolve("vault"), f.data().resolve("db/vault"));
                            Files.createDirectory(f.data().resolve("vault"));
                            return new Setup(f.database(), f.vault().toString());
                        }),
                        mistake("the vault's mark is a link to a real note", "the vault holds files", f -> {
                            Files.createDirectory(f.vault());
                            Files.createSymbolicLink(
                                    f.vault().resolve(DemoData.VAULT_MARK),
                                    f.data().resolve("vault").resolve(DemoFolders.REAL_NOTE));
                            return new Setup(f.database(), f.vault().toString());
                        }),
                        // Two more that no path can show: the same thing Docker does when the wrong folder is mounted.
                        mistake(
                                "the demo's database is the real one under a second name",
                                "the database holds data",
                                f -> {
                                    Files.createLink(f.database(), f.data().resolve("db/cka.db"));
                                    return new Setup(f.database(), f.vault().toString());
                                }),
                        mistake("the demo's vault holds the real notes", "the vault holds files", f -> {
                            Files.createDirectory(f.vault());
                            Files.createLink(
                                    f.vault().resolve(DemoFolders.REAL_NOTE),
                                    f.data().resolve("vault").resolve(DemoFolders.REAL_NOTE));
                            return new Setup(f.database(), f.vault().toString());
                        })));
    }

    /** Started and hardly used, and then in the demo's place. */
    private static void realDatabaseWith(DemoFolders folders, String change) throws IOException {
        var real = folders.data().resolve("db/started.db");
        var jdbc = DemoFolders.open(real);
        jdbc.update(change);
        DemoFolders.close(jdbc);
        Files.createLink(folders.database(), real);
    }

    private static Arguments mistake(String name, String reason, Mistake mistake) {
        return Arguments.of(name, reason, mistake);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mistakes")
    @DisplayName("One mistake is enough to refuse, and not a byte of the real data changes")
    void refusesAndChangesNothing(String name, String reason, Mistake mistake) throws IOException {
        var setup = mistake.make(folders);
        var jdbc = open(setup.database());
        var before = folders.realData();
        var demoBefore = filesIn(folders.data().resolve("demo"));

        assertThatThrownBy(() -> wipe(jdbc, setup.vault()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(reason);

        assertThat(before).hasSizeGreaterThan(2);
        assertThat(folders.realData()).isEqualTo(before);
        assertThat(filesIn(folders.data().resolve("demo"))).isEqualTo(demoBefore);
    }

    @Test
    @DisplayName("SQLite is asked which file is open, so a database in memory is refused whatever the settings say")
    void refusesADatabaseInMemory() {
        var jdbc = open(Path.of(":memory:"));

        assertThatThrownBy(() -> wipe(jdbc, folders.vault().toString()))
                .hasMessageContaining("not both directly inside");
    }

    /** The control for the tests above. */
    @Test
    @DisplayName("With nothing wrong, the demo's data goes and the real data stays, byte for byte")
    void wipesTheDemosOwn() throws IOException {
        var jdbc = open(folders.database());
        var before = folders.realData();
        wipe(jdbc, folders.vault().toString());
        DemoFolders.fillEveryTable(jdbc);
        Files.writeString(folders.vault().resolve("Demo note.md"), "x");
        Files.writeString(
                Files.createDirectory(folders.vault().resolve("Filed")).resolve("Another.md"), "x");

        wipe(jdbc, folders.vault().toString());

        assertThat(filesIn(folders.vault())).containsExactly(DemoData.VAULT_MARK);
        assertThat(folders.realData()).isEqualTo(before);
    }

    @Test
    @DisplayName(
            "Every table is left exactly as a new installation has it, except that no version of the settings is lost")
    void leavesANewDatabase() {
        var jdbc = open(folders.database());
        var fresh = open(directory.resolve("fresh.db"));
        wipe(jdbc, folders.vault().toString());
        DemoFolders.fillEveryTable(jdbc);
        jdbc.update("INSERT INTO prompt (content_type, version, instructions) VALUES ('General', 2, 'Edited')");
        jdbc.update("UPDATE action_threshold SET mention = 0.7, mention_floor = 0.6, close = 0.8,"
                + " mention_moved_at = 1, mention_floor_moved_at = 1");
        jdbc.update("UPDATE trial_mode SET changed_at = 1, changed_by = 'Priya'");

        wipe(jdbc, folders.vault().toString());

        var tables = fresh.queryForList(
                "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite%'"
                        + " AND name <> 'flyway_schema_history'",
                String.class);
        assertThat(tables).contains("meeting", "action", "audit_entry", "failed_event", "action_threshold");
        assertThat(jdbc.queryForList("SELECT * FROM pipeline_configuration")).hasSize(1);
        tables.remove("pipeline_configuration");
        assertThat(tables)
                .allSatisfy(table -> assertThat(jdbc.queryForList("SELECT * FROM " + table))
                        .as(table)
                        .isEqualTo(fresh.queryForList("SELECT * FROM " + table)));
    }

    @Test
    @DisplayName("A wipe never ends a trial (T28)")
    void keepsATrialOn() {
        var jdbc = open(folders.database());
        wipe(jdbc, folders.vault().toString());
        jdbc.update("UPDATE trial_mode SET is_on = 1");

        wipe(jdbc, folders.vault().toString());

        assertThat(jdbc.queryForObject("SELECT is_on FROM trial_mode", Integer.class))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("Links inside the demo's vault are not followed, and Obsidian's settings stay")
    void followsNoLink() throws IOException {
        var jdbc = open(folders.database());
        wipe(jdbc, folders.vault().toString());
        var before = folders.realData();
        Files.createSymbolicLink(folders.vault().resolve("Real"), folders.data().resolve("vault"));
        Files.createSymbolicLink(
                folders.vault().resolve("Linked.md"),
                folders.data().resolve("vault").resolve(DemoFolders.REAL_NOTE));
        Files.writeString(
                Files.createDirectory(folders.vault().resolve(".obsidian")).resolve("template.md"), "x");

        wipe(jdbc, folders.vault().toString());

        assertThat(folders.realData()).isEqualTo(before);
        assertThat(folders.vault().resolve(".obsidian/template.md")).exists();
        assertThat(folders.vault().resolve("Linked.md")).exists();
    }

    @Test
    @DisplayName("A mark that shares its file with a secret is never written to")
    void neverWritesOverAMark() throws IOException {
        Files.createDirectory(folders.vault());
        Files.createLink(
                folders.vault().resolve(DemoData.VAULT_MARK), folders.data().resolve("secrets/cka.llm.api-key"));
        var before = folders.realData();

        wipe(open(folders.database()), folders.vault().toString());

        assertThat(folders.realData()).isEqualTo(before);
    }

    @Test
    @DisplayName("A vault whose own name starts with a dot is emptied too")
    void emptiesAHiddenVault() throws IOException {
        var vault = Files.createDirectory(folders.data().resolve("demo/.vault"));
        Files.createFile(vault.resolve(DemoData.VAULT_MARK));
        var note = Files.createFile(vault.resolve("Note.md"));

        wipe(open(folders.database()), vault.toString());

        assertThat(note).doesNotExist();
    }

    @Test
    @DisplayName("Relative paths to the demo's own database and vault mean those")
    void understandsARelativePath() throws IOException {
        assertThat(DemoData.inOneDemoFolder("target/data/demo/cka.db", "target/data/demo/vault"))
                .isEqualTo(Path.of("target").toRealPath().resolve("data/demo/vault"));
    }

    @Test
    @DisplayName("The folder a Mac has looked at still counts as empty")
    void hiddenFilesAreNotData() throws IOException {
        Files.createDirectory(folders.vault());
        Files.writeString(folders.vault().resolve(".DS_Store"), "x");
        Files.writeString(folders.vault().resolve(".private.md"), "x");

        wipe(open(folders.database()), folders.vault().toString());

        assertThat(folders.vault().resolve(DemoData.VAULT_MARK)).exists();
        assertThat(folders.vault().resolve(".private.md")).exists();
    }

    private static void wipe(JdbcTemplate jdbc, String vault) {
        DemoData.afterEveryCheck(jdbc, vault).wipe();
    }

    private JdbcTemplate open(Path database) {
        var jdbc = DemoFolders.open(database);
        open.add(jdbc);
        return jdbc;
    }

    private static List<String> filesIn(Path folder) throws IOException {
        try (var files = Files.walk(folder)) {
            return files.filter(Files::isRegularFile)
                    .map(file -> folder.relativize(file).toString())
                    .sorted()
                    .toList();
        }
    }
}

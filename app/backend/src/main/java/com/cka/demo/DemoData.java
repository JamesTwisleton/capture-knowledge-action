package com.cka.demo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcOperations;

/**
 * The demo's own database and vault, and the only thing that deletes local data.
 *
 * <p>{@link #afterEveryCheck} is the only way to get one. It trusts no setting: SQLite says which file it
 * has open, links are followed to where they really lead, and data that reset did not mark is refused.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class DemoData {

    /** "CKAD", in the field SQLite keeps in a file's header for saying what the file is. */
    static final int DATABASE_MARK = 0x434B4144;

    /** Also a warning to whoever opens the vault. */
    static final String VAULT_MARK = "Reset deletes every note in this folder.txt";

    /** Every table except Flyway's own and the two that migrations put rows in. */
    private static final String TABLES = """
            SELECT name FROM sqlite_master WHERE type = 'table'
                AND name NOT LIKE 'sqlite%' AND name NOT IN ('flyway_schema_history', 'prompt', 'action_threshold')""";

    private final JdbcOperations jdbc;
    private final Path vault;

    static DemoData afterEveryCheck(JdbcOperations jdbc, String vaultPath) {
        try {
            // Empty for a database in memory. Not read from the settings, which only say what was meant.
            var database =
                    jdbc.queryForObject("SELECT file FROM pragma_database_list WHERE name = 'main'", String.class);
            var vault = inOneDemoFolder(database, vaultPath);
            require(
                    isMarked(jdbc) || isEmpty(jdbc),
                    "the database holds data, and does not say that it is the demo's. " + startEmpty(database));
            require(
                    Files.notExists(vault) || Files.exists(vault.resolve(VAULT_MARK)) || isEmpty(vault),
                    "the vault holds files, and does not say that it is the demo's. " + startEmpty(vault.toString()));
            return new DemoData(jdbc, vault);
        } catch (IOException e) {
            throw new IllegalStateException("Demo reset refused, and nothing was changed: could not check " + e, e);
        }
    }

    /** @return where the vault really is */
    static Path inOneDemoFolder(String database, String vaultPath) throws IOException {
        // The vault's provider removes ".." from its path before it follows any link, so this must too.
        var vault = real(Path.of(vaultPath).toAbsolutePath().normalize());
        var folder = real(Path.of(database).toAbsolutePath()).getParent();
        require(
                folder.endsWith(Path.of("data", "demo")) && folder.equals(vault.getParent()),
                "the database and the vault are not both directly inside data/demo, so they may be the real ones");
        return vault;
    }

    /** Follows every link in it, and works for a path whose last parts do not exist yet. */
    private static Path real(Path path) throws IOException {
        return Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                ? path.toRealPath()
                : real(path.getParent()).resolve(path.getFileName());
    }

    private static boolean isMarked(JdbcOperations jdbc) {
        return Integer.valueOf(DATABASE_MARK).equals(jdbc.queryForObject("PRAGMA application_id", Integer.class));
    }

    private static boolean isEmpty(JdbcOperations jdbc) {
        return jdbc.queryForList(TABLES, String.class).stream()
                .allMatch(table ->
                        jdbc.queryForList("SELECT 1 FROM " + table + " LIMIT 1").isEmpty());
    }

    /** Hidden files do not count: a Mac leaves one in every folder that was looked at. */
    private static boolean isEmpty(Path vault) throws IOException {
        try (var files = Files.list(vault)) {
            return files.allMatch(file -> file.getFileName().toString().startsWith("."));
        }
    }

    private static String startEmpty(String what) {
        return "If it is the demo's, stop CKA, move " + what + " away, start CKA and reset again";
    }

    private static void require(boolean passed, String reason) {
        if (!passed) {
            throw new IllegalStateException("Demo reset refused, and nothing was changed: " + reason + ".");
        }
    }

    /** Leaves both as a new installation has them, and marked. Part of the caller's transaction. */
    void wipe() {
        jdbc.queryForList(TABLES, String.class).forEach(table -> jdbc.update("DELETE FROM " + table));
        // What the migrations put there. DemoDataTest compares the result with a new database.
        jdbc.update("DELETE FROM prompt WHERE version > 1 OR content_type NOT IN ('Sprint Refinement', 'General')");
        jdbc.update("DELETE FROM action_threshold WHERE pipeline_id <> 'default'");
        jdbc.update("""
                UPDATE action_threshold SET mention = 0.9, mention_floor = 0.5, close = 0.9,
                    mention_moved_at = NULL, mention_floor_moved_at = NULL""");
        jdbc.execute("PRAGMA application_id = " + DATABASE_MARK);
        try {
            Files.createDirectories(vault);
            Files.writeString(
                    vault.resolve(VAULT_MARK), "This is the CKA demo's vault. Keep nothing of your own in it.\n");
            // Goes through no link, so nothing outside the vault can be reached.
            Files.walkFileTree(vault, new DeleteNotes());
        } catch (IOException e) {
            throw new UncheckedIOException("Could not empty the demo's vault", e);
        }
    }

    private static class DeleteNotes extends SimpleFileVisitor<Path> {

        /** Such as Obsidian's settings. */
        @Override
        public FileVisitResult preVisitDirectory(Path folder, BasicFileAttributes attributes) {
            return folder.getFileName().toString().startsWith(".")
                    ? FileVisitResult.SKIP_SUBTREE
                    : FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
            if (attributes.isRegularFile() && file.toString().endsWith(".md")) {
                Files.delete(file);
            }
            return FileVisitResult.CONTINUE;
        }
    }
}

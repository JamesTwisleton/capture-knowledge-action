package com.cka.demo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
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

    static final Path DEMO = Path.of("data", "demo");

    /** "CKAD", in the field SQLite keeps in a file's header for saying what the file is. */
    static final int DATABASE_MARK = 0x434B4144;

    /** Also a warning to whoever opens the vault. */
    static final String VAULT_MARK = "Reset deletes every note in this folder.txt";

    /**
     * Every table except Flyway's own, the three that migrations put rows in, and the versions of the settings:
     * a new database has one as soon as CKA starts, and the database lets nobody delete them. Without its row in
     * trial_mode, CKA would change no ticket.
     */
    private static final String TABLES = """
            SELECT name FROM sqlite_master WHERE type = 'table'
                AND name NOT LIKE 'sqlite%'
                AND name NOT IN ('flyway_schema_history', 'prompt', 'action_threshold', 'pipeline_configuration',
                    'trial_mode')""";

    /** Prompts people wrote, which are always added and never changed in place. */
    private static final String ADDED_PROMPTS =
            "FROM prompt WHERE version > 1 OR content_type NOT IN ('Sprint Refinement', 'General')";

    private static final String MOVED_LINES = """
            FROM action_threshold WHERE pipeline_id <> 'default' OR mention <> 0.9 OR mention_floor <> 0.5
                OR close <> 0.9 OR mention_moved_at IS NOT NULL OR mention_floor_moved_at IS NOT NULL""";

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
                    Files.notExists(vault) || isMarked(vault) || isEmpty(vault),
                    "the vault holds files, and does not say that it is the demo's. " + startEmpty(vault.toString()));
            return new DemoData(jdbc, vault);
        } catch (IOException e) {
            throw new IllegalStateException(
                    "Demo reset refused, and no notes or history were deleted: could not check " + e, e);
        }
    }

    /** @return where the vault really is */
    static Path inOneDemoFolder(String database, String vaultPath) throws IOException {
        // The vault's provider removes ".." from its path before it follows any link, so this must too.
        var vault = real(Path.of(vaultPath).toAbsolutePath().normalize());
        var folder = real(Path.of(database).toAbsolutePath()).getParent();
        require(
                folder.endsWith(DEMO) && folder.equals(vault.getParent()),
                "the database and the vault are not both directly inside data/demo, so they may be the real ones");
        return vault;
    }

    /** Follows every link in it, and works for a path whose last parts do not exist yet. */
    static Path real(Path path) throws IOException {
        return Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                ? path.toRealPath()
                : real(path.getParent()).resolve(path.getFileName());
    }

    private static boolean isMarked(JdbcOperations jdbc) {
        return Integer.valueOf(DATABASE_MARK).equals(jdbc.queryForObject("PRAGMA application_id", Integer.class));
    }

    /** Read from the file's header, so that a database can be refused before it is opened. */
    static boolean isMarkedDatabase(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try (var in = Files.newInputStream(file)) {
            var header = in.readNBytes(72);
            return header.length == 72 && ByteBuffer.wrap(header).getInt(68) == DATABASE_MARK;
        }
    }

    private static boolean isEmpty(JdbcOperations jdbc) {
        return jdbc.queryForList(TABLES, String.class).stream().allMatch(table -> hasNone(jdbc, "FROM " + table))
                && hasNone(jdbc, ADDED_PROMPTS)
                && hasNone(jdbc, MOVED_LINES);
    }

    private static boolean hasNone(JdbcOperations jdbc, String rows) {
        return jdbc.queryForList("SELECT 1 " + rows + " LIMIT 1").isEmpty();
    }

    /** A link does not count, because it can lead to a real file. */
    static boolean isMarked(Path vault) {
        return Files.isRegularFile(vault.resolve(VAULT_MARK), LinkOption.NOFOLLOW_LINKS);
    }

    /** Hidden files do not count: a Mac leaves one in every folder that was looked at. */
    private static boolean isEmpty(Path vault) throws IOException {
        try (var files = Files.list(vault)) {
            return files.allMatch(DemoData::isHidden);
        }
    }

    private static boolean isHidden(Path path) {
        return path.getFileName().toString().startsWith(".");
    }

    private static String startEmpty(String what) {
        return "If it is the demo's, stop CKA, move " + what + " away, start CKA and reset again";
    }

    private static void require(boolean passed, String reason) {
        if (!passed) {
            throw new IllegalStateException(
                    "Demo reset refused, and no notes or history were deleted: " + reason + ".");
        }
    }

    /** Leaves the tables as a new installation has them, no notes, and both marked. In the caller's transaction. */
    void wipe() {
        jdbc.queryForList(TABLES, String.class).forEach(table -> jdbc.update("DELETE FROM " + table));
        // What the migrations put there. DemoDataTest compares the result with a new database.
        jdbc.update("DELETE " + ADDED_PROMPTS);
        jdbc.update("DELETE FROM action_threshold WHERE pipeline_id <> 'default'");
        jdbc.update("""
                UPDATE action_threshold SET mention = 0.9, mention_floor = 0.5, close = 0.9,
                    mention_moved_at = NULL, mention_floor_moved_at = NULL""");
        // Not whether it is on: a wipe never ends a trial, and the reset is refused during one.
        jdbc.update("DELETE FROM trial_mode WHERE id <> 1");
        jdbc.update("UPDATE trial_mode SET changed_at = NULL, changed_by = NULL");
        jdbc.execute("PRAGMA application_id = " + DATABASE_MARK);
        try {
            Files.createDirectories(vault);
            if (!isMarked(vault)) {
                Files.createFile(vault.resolve(VAULT_MARK)); // Fails if the name is taken, by a link too.
            }
            // Goes through no link, so nothing outside the vault can be reached.
            Files.walkFileTree(vault, new DeleteNotes());
        } catch (IOException e) {
            throw new UncheckedIOException("Could not empty the demo's vault", e);
        }
    }

    private class DeleteNotes extends SimpleFileVisitor<Path> {

        /** Such as Obsidian's settings. */
        @Override
        public FileVisitResult preVisitDirectory(Path folder, BasicFileAttributes attributes) {
            return isHidden(folder) && !folder.equals(vault) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
            if (attributes.isRegularFile() && file.toString().endsWith(".md") && !isHidden(file)) {
                Files.delete(file);
            }
            return FileVisitResult.CONTINUE;
        }
    }
}

package com.cka.demo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** An installation's {@code data} folder, with real data beside the demo's empty folder. */
record DemoFolders(Path data) {

    static final String REAL_NOTE = "Board meeting.md";

    static DemoFolders in(Path directory) {
        try {
            var folders = new DemoFolders(
                    Files.createDirectories(directory.toRealPath().resolve("data")));
            for (var name : new String[] {"db", "vault", "secrets", "demo"}) {
                Files.createDirectory(folders.data.resolve(name));
            }
            var real = open(folders.data.resolve("db/cka.db"));
            fillEveryTable(real);
            close(real);
            Files.writeString(folders.data.resolve("vault").resolve(REAL_NOTE), "What the board decided");
            Files.writeString(folders.data.resolve("secrets/cka.llm.api-key"), "made up");
            Files.writeString(folders.data.resolve("secrets/how to rotate.md"), "made up");
            return folders;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    Path database() {
        return data.resolve("demo/cka.db");
    }

    Path vault() {
        return data.resolve("demo/vault");
    }

    /** A database at this path, migrated as CKA's is. */
    static JdbcTemplate open(Path file) {
        var source = new SingleConnectionDataSource("jdbc:sqlite:" + file, true);
        Flyway.configure().dataSource(source).load().migrate();
        return new JdbcTemplate(source);
    }

    static void close(JdbcTemplate jdbc) {
        ((SingleConnectionDataSource) jdbc.getDataSource()).destroy();
    }

    /** One row in each table there is, whatever its columns, so that a table added later is covered. */
    static void fillEveryTable(JdbcTemplate jdbc) {
        for (var table : jdbc.queryForList(
                "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite%'"
                        + " AND name <> 'flyway_schema_history'",
                String.class)) {
            var values = jdbc.queryForList("SELECT type FROM pragma_table_info('" + table + "')", String.class).stream()
                    .map(type -> switch (type) {
                        case "INTEGER" -> "77";
                        case "REAL" -> "0.3";
                        case "BLOB" -> "x'00'";
                        default -> "'made up'";
                    })
                    .toList();
            jdbc.update("INSERT INTO " + table + " VALUES (" + String.join(", ", values) + ")");
        }
    }

    /** Every file outside the demo's folder with its bytes, so that any change at all shows. */
    Map<String, String> realData() {
        var files = new HashMap<String, String>();
        for (var folder : new String[] {"db", "vault", "secrets"}) {
            try (var all = Files.walk(data.resolve(folder))) {
                for (var file : all.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                        .toList()) {
                    files.put(data.relativize(file).toString(), new String(Files.readAllBytes(file), "ISO-8859-1"));
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return files;
    }
}

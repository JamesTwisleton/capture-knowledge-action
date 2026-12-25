package com.cka.testsupport;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** SQLite with CKA's own tables, for a test that needs a real store and no Spring context. */
public final class EmptyDatabase {

    private EmptyDatabase() {}

    public static JdbcOperations in(Path folder) {
        return in(folder, "latest");
    }

    /** As an installation has it that was last started with this version of the schema. */
    public static JdbcOperations in(Path folder, String version) {
        var url = "jdbc:sqlite:" + folder.resolve("cka.db");
        Flyway.configure()
                .dataSource(url, null, null)
                .locations("classpath:db/migration")
                .target(version)
                .load()
                .migrate();
        return new JdbcTemplate(new DriverManagerDataSource(url));
    }
}

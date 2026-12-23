package com.cka.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcOperations;

@DisplayName("The database check never shows a password")
class DatabaseHealthTest {

    @ParameterizedTest
    @CsvSource({
        "jdbc:sqlite:/data/db/cka.db, jdbc:sqlite:/data/db/cka.db",
        "jdbc:postgresql://db:5432/cka?user=cka&password=s3cret, jdbc:postgresql://db:5432/cka",
        "jdbc:sqlserver://db:1433;password=s3cret, jdbc:sqlserver://db:1433",
        "jdbc:mysql://cka:s3cret@db/cka, jdbc:mysql://db/cka",
        "jdbc:mysql://cka:s3?cret@db/cka, jdbc:mysql://db/cka"
    })
    @DisplayName("Whether it is up or down, the URL is shown without its options and its user")
    void theUrlIsShownWithoutSecrets(String url, String shown) {
        var database = new DataSourceProperties();
        database.setUrl(url);
        var jdbc = mock(JdbcOperations.class);
        var health = new DatabaseHealth(jdbc, database);

        assertThat(health.check().detail()).isEqualTo("connected to " + shown);

        when(jdbc.queryForObject(anyString(), any(Class.class)))
                .thenThrow(new DataAccessResourceFailureException("refused s3cret"));
        assertThat(health.check().detail()).isEqualTo("cannot query " + shown + ": DataAccessResourceFailureException");
    }
}

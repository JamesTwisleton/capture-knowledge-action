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
        "jdbc:sqlite:/data/db/cka.db, sqlite",
        "jdbc:postgresql://db:5432/cka?user=cka&password=p@s3cret, postgresql",
        "jdbc:oracle:thin:scott/s3cret@db:1521:cka, oracle"
    })
    @DisplayName("Whether it is up or down, only the kind of database is named")
    void onlyTheKindIsNamed(String url, String shown) {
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

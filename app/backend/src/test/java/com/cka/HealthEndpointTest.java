package com.cka;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The health endpoint is Actuator's, not ours, so this asserts it is actually exposed
 * rather than re-testing Spring's implementation of it. The container healthcheck and
 * T04's connectivity slice both depend on this URL existing.
 *
 * <p>Deliberately a real HTTP call over a real port, using the JDK's own client: it is
 * the same thing the healthcheck does, and it avoids the test-autoconfigure modules,
 * which Spring Boot 4 rearranged.
 */
// The broker is switched off, as in the SQL provider tests and for the same reason: this test
// is about /actuator/health being exposed, and a pipeline stage subscribing to a broker that
// is not running fails the context at startup by design — see config/AGENTS.md.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "cka.provider.eventbus=none")
@DisplayName("Actuator health endpoint")
class HealthEndpointTest {

    /** Its own: starting CKA on the developer's changes what is in it. */
    @DynamicPropertySource
    static void ownDatabase(DynamicPropertyRegistry registry) throws IOException {
        var database = Files.createTempDirectory("cka-health").resolve("cka.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
    }

    @LocalServerPort
    private int port;

    @Test
    @DisplayName("/actuator/health is exposed and reports UP")
    void actuatorHealthIsExposedAndReportsUp() throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());

        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("\"status\":\"UP\""), response.body());
    }
}

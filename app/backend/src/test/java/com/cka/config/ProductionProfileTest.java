package com.cka.config;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.context.annotation.Bean;

/** Runs the real settings on a bare web server, so that no other setting decides the answer. */
@DisplayName("The production profile")
class ProductionProfileTest {

    @ImportAutoConfiguration(TomcatServletWebServerAutoConfiguration.class)
    static class SaysItsOwnAddress {
        @Bean
        HttpServlet answer() {
            return new HttpServlet() {
                @Override
                protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
                    response.getWriter().print(request.getRequestURL());
                }
            };
        }
    }

    private static String addressSeenBehindCaddy(String... arguments) throws Exception {
        try (var application = new SpringApplicationBuilder(SaysItsOwnAddress.class).run(arguments)) {
            var port = application.getEnvironment().getRequiredProperty("local.server.port");
            var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/"))
                    .header("X-Forwarded-For", "203.0.113.7")
                    .header("X-Forwarded-Proto", "https")
                    .header("X-Forwarded-Host", "cka.example.com")
                    .build();
            return HttpClient.newHttpClient()
                    .send(request, BodyHandlers.ofString())
                    .body();
        }
    }

    @Test
    @DisplayName("CKA knows its public address is the HTTPS one, which sign-in sends to the identity provider")
    void publicAddress() throws Exception {
        assertThat(addressSeenBehindCaddy("--server.port=0", "--spring.profiles.active=production"))
                .isEqualTo("https://cka.example.com/");
    }

    @Test
    @DisplayName("Without it, forwarded headers are not believed")
    void elsewhere() throws Exception {
        assertThat(addressSeenBehindCaddy("--server.port=0")).startsWith("http://localhost:");
    }
}

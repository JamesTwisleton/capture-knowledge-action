package com.cka.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;

import com.cka.pipeline.FailedSteps;
import com.cka.testsupport.Browser;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.function.support.RouterFunctionMapping;
import org.springframework.web.servlet.mvc.method.RequestMappingInfoHandlerMapping;

/**
 * The endpoints are read from the running application, so one added later is covered without
 * anybody remembering this test.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.access.local-password=made-up-for-this-test",
            "cka.api.allowed-origin=" + Browser.FRONT_END,
            // So that /mcp is refused for want of the key, and not because it is switched off.
            "cka.mcp.assistant-key=made-up-for-this-test-0123456789"
        })
@DisplayName("Everything is refused unless it is listed")
class EveryEndpointTest {

    /** What anybody may call. Adding to this list is a decision, so it is made here and reviewed. */
    private static final Set<String> OPEN = Set.of("GET /actuator/health");

    @TempDir
    private static Path directory;

    @LocalServerPort
    private int port;

    @Autowired
    private WebApplicationContext application;

    @MockitoSpyBean
    private FailedSteps failed;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + directory.resolve("cka.db"));
    }

    /** Stands in for an endpoint somebody adds and forgets to list in SecurityConfiguration. */
    @TestConfiguration
    @RestController
    static class ForgottenEndpoints {

        @GetMapping("/api/forgotten")
        String read() {
            return "a transcript";
        }

        @PostMapping("/api/forgotten")
        String change() {
            return "a closed ticket";
        }
    }

    @Test
    @DisplayName("Only the health check answers somebody who is not signed in, whatever endpoints exist")
    void anonymousCallersAreRefusedEverywhere() {
        // A valid forged-request token, so that what refuses a POST is the missing sign-in.
        var stranger = new Browser(port).openSignInPage();
        var answers = new TreeMap<String, Integer>();
        endpointsOf(application).forEach(endpoint -> answers.put(endpoint, call(stranger, endpoint)));
        for (var path : functionalPaths()) {
            for (var method : RequestMethod.values()) {
                answers.put(method + " " + path, call(stranger, method + " " + path));
            }
        }

        assertThat(answers)
                .containsKeys("POST /mcp", "GET /api/captures/unstored", "POST /api/forgotten", "GET /actuator/flyway");
        // Tomcat turns every TRACE away with a 405 before CKA sees it.
        answers.keySet().removeIf(endpoint -> endpoint.startsWith("TRACE "));
        assertThat(answers)
                .allSatisfy((endpoint, status) ->
                        assertThat(status).as(endpoint).isEqualTo(OPEN.contains(endpoint) ? 200 : 401));
    }

    /** Spring AI's MCP server adds its endpoint this way. A route prints as "(POST && /mcp) -> ...". */
    private Set<String> functionalPaths() {
        return application.getBeansOfType(RouterFunctionMapping.class).values().stream()
                .map(mapping -> String.valueOf(mapping.getRouterFunction()))
                .flatMap(routes ->
                        Pattern.compile("(?<!Lambda)/[^\\s)]*").matcher(routes).results())
                .map(MatchResult::group)
                .collect(Collectors.toSet());
    }

    /** Each as {@code GET /api/actions}. One that names no method answers them all. */
    static Set<String> endpointsOf(WebApplicationContext application) {
        var endpoints = new TreeSet<String>();
        application
                .getBeansOfType(RequestMappingInfoHandlerMapping.class)
                .values()
                .forEach(mapping -> mapping.getHandlerMethods()
                        .keySet()
                        .forEach(endpoint -> endpoint.getPatternValues().forEach(pattern -> {
                            var methods = endpoint.getMethodsCondition().getMethods();
                            for (var method : methods.isEmpty() ? Set.of(RequestMethod.values()) : methods) {
                                endpoints.add(method + " " + pattern);
                            }
                        })));
        return endpoints;
    }

    private static int call(Browser browser, String endpoint) {
        var call = endpoint.split(" ");
        var path = call[1].replaceAll("\\{[^}]+}", "1").replace("**", "1");
        return browser.change(call[0], path, "{}").statusCode();
    }

    @Test
    @DisplayName("There are two lists of rules, and no endpoints of a kind the test above cannot find")
    void nothingEscapesTheTestAbove() {
        assertThat(application.getBeansOfType(SecurityFilterChain.class))
                .as("another filter chain can open paths this test never sees: cover it before allowing it")
                .containsOnlyKeys("assistantsNeedTheKey", "everythingIsRefusedUnlessListed");
        assertThat(functionalPaths())
                .as("functional endpoints: the MCP server's one path")
                .containsExactly("/mcp");
        assertThat(application.getServletContext().getServletRegistrations())
                .as("a servlet of its own: cover its paths before allowing it")
                .containsOnlyKeys("dispatcherServlet");
    }

    @Test
    @DisplayName("An endpoint nobody listed is refused even to an administrator")
    void aForgottenEndpointIsClosed() {
        var administrator = new Browser(port).signInAsLocal("made-up-for-this-test");

        assertThat(administrator.get("/actuator/flyway").statusCode()).isEqualTo(200);
        assertThat(administrator.get("/api/forgotten").statusCode()).isEqualTo(403);
        assertThat(administrator.post("/api/forgotten", "{}").statusCode()).isEqualTo(403);
    }

    @Test
    @DisplayName("The health check says up and nothing else")
    void healthSaysOnlyUp() {
        assertThat(new Browser(port).get("/actuator/health").body()).isEqualTo("{\"status\":\"UP\"}");
    }

    @Test
    @DisplayName("A refused caller is given no session to keep")
    void refusalCreatesNoSession() {
        assertThat(new Browser(port).get("/api/me").headers().map()).doesNotContainKey("Set-Cookie");
    }

    @Test
    @DisplayName("A fault in CKA reaches a permitted caller as a 500 and not as a refusal")
    void errorsReachAPermittedCaller() {
        doThrow(new IllegalStateException("Broken on purpose")).when(failed).open();
        var administrator = new Browser(port).signInAsLocal("made-up-for-this-test");

        assertThat(administrator.get("/api/failed-steps").statusCode()).isEqualTo(500);
    }
}

package com.cka.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.cka.core.CapturedContent;
import com.cka.provider.Provider;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.ContentListener;
import com.cka.provider.capture.MeetingSource;
import com.cka.provider.capture.RecordingFolder;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.decision.questions.QuestionProvider;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.llm.LlmProvider;
import com.cka.provider.prompt.PromptStore;
import com.cka.provider.workitem.WorkItemProvider;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.mcp.annotation.method.tool.utils.McpJsonSchemaGenerator;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keeps {@code docs/mcp-spec.md} true (T18). The tools and the provider shapes in it are written by this test, from
 * the running server and from the provider interfaces. The table of requests is written by hand and compared.
 *
 * <p>When it fails after a change you meant, write them again, then read what changed:
 * {@code ./mvnw test -Dtest=McpSpecTest -Dcka.spec.write=true}
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"cka.provider.eventbus=none", "cka.mcp.assistant-key=" + McpSpecTest.KEY})
@DisplayName("The published MCP spec says what the code does")
class McpSpecTest {

    static final String KEY = "made-up-for-this-test-0123456789";

    private static final Path ROOT = Path.of("../..");
    private static final Path SPEC = ROOT.resolve("docs/mcp-spec.md");
    private static final Pattern GENERATED =
            Pattern.compile("(<!-- generated: (\\S+) -->\n).*?(<!-- end -->)", Pattern.DOTALL);
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT, SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();

    private static final List<Class<? extends Provider>> SPECIFIED = List.of(
            Provider.class,
            ContentListener.class,
            LlmProvider.class,
            KnowledgeProvider.class,
            DecisionProvider.class,
            WorkItemProvider.class);

    /** CKA's own insides, and the parts of a provider. The spec says why. */
    private static final List<Class<? extends Provider>> LEFT_OUT = List.of(
            AuditStore.class,
            EventBus.class,
            MeetingSource.class,
            PromptStore.class,
            QuestionProvider.class,
            RecordingFolder.class);

    /** A server is asked and answers, so it cannot call CKA when something is new, as a {@link ContentListener} does. */
    private interface Listening {
        NewContent listen(@Nullable String after);
    }

    private record NewContent(List<CapturedContent> content, String next) {}

    @TempDir
    private static Path directory;

    @LocalServerPort
    private int port;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping requests;

    @DynamicPropertySource
    static void scratchData(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + directory.resolve("cka.db"));
        registry.add("cka.vault.path", () -> directory.resolve("vault").toString());
    }

    /** The development container mounts the back end alone. CI has everything, so there it is never skipped. */
    @BeforeEach
    void theDocumentIsHere() {
        assumeTrue(Files.exists(ROOT.resolve("docs")) || System.getenv("CI") != null, "docs is not mounted here");
    }

    @Test
    @DisplayName("Every tool and every provider's shape is in it, as they are now")
    void theGeneratedPartsAreCurrent() throws Exception {
        var blocks = new LinkedHashMap<String, String>();
        blocks.put("instructions", "> " + ask(McpSyncClient::getServerInstructions) + "\n");
        blocks.put("tools", offered().stream().map(McpSpecTest::describe).collect(Collectors.joining("\n")));
        SPECIFIED.forEach(provider -> blocks.put(
                provider.getSimpleName(),
                operations(provider).map(McpSpecTest::describe).collect(Collectors.joining("\n"))));

        var document = Files.readString(SPEC);
        assertThat(GENERATED.matcher(document).results().map(block -> block.group(2)))
                .as("the generated parts")
                .containsExactlyElementsOf(blocks.keySet());
        assertThat(document).as("the words CKA looks for in a failure").contains(WorkItemProvider.MAY_BE_DONE);
        var current = GENERATED
                .matcher(document)
                .replaceAll(block -> Matcher.quoteReplacement(
                        block.group(1) + "\n" + blocks.get(block.group(2)) + "\n" + block.group(3)));
        if (Boolean.getBoolean("cka.spec.write")) {
            Files.writeString(SPEC, current);
        }

        // Not the whole document twice: the command would be lost under it, and Git shows the difference better.
        assertThat(Files.readString(SPEC).equals(current)).withFailMessage("""
                        A tool or a provider changed, so docs/mcp-spec.md is out of date. Run this in app/backend:

                            ./mvnw test -Dtest=McpSpecTest -Dcka.spec.write=true

                        Then read the change to docs/mcp-spec.md and commit it.""").isTrue();
    }

    @Test
    @DisplayName("Listening is still the one thing whose shape is written in this test")
    void listeningHasNotChanged() {
        // stop() and notCaptured() are CKA's own bookkeeping, so no server is asked for them.
        assertThat(ContentListener.class.getDeclaredMethods())
                .extracting(Method::toGenericString)
                .filteredOn(method -> !method.contains(".lambda$"))
                .containsExactlyInAnyOrder(
                        "public default void " + ContentListener.class.getName() + ".listen(" + Consumer.class.getName()
                                + "<" + CapturedContent.class.getName() + ">)",
                        "public default void " + ContentListener.class.getName() + ".stop()",
                        "public abstract java.util.Map<java.lang.String, java.lang.String> "
                                + ContentListener.class.getName() + ".notCaptured()");
    }

    @Test
    @DisplayName("Every request of the web API is in its table, with a tool that exists or a reason there is none")
    void theTableOfRequestsIsComplete() throws Exception {
        var listed = new LinkedHashMap<String, String>();
        Pattern.compile("^\\| `([A-Z]+ /api/\\S*)` \\| (.+?) \\|$", Pattern.MULTILINE)
                .matcher(Files.readString(SPEC))
                .results()
                .forEach(row -> assertThat(listed.put(row.group(1), row.group(2)))
                        .as(row.group(1) + " is listed once")
                        .isNull());

        var served = new ArrayList<String>();
        requests.getHandlerMethods()
                .keySet()
                .forEach(request -> request.getPatternValues().stream()
                        .filter(path -> path.startsWith("/api/"))
                        .forEach(path -> {
                            var methods = request.getMethodsCondition().getMethods();
                            assertThat(methods)
                                    .as(path + " says which methods it answers")
                                    .isNotEmpty();
                            methods.forEach(method -> served.add(method + " " + path));
                        }));
        assertThat(listed.keySet())
                .as("the table in docs/mcp-spec.md is written by hand: each request needs a row with its tool, or"
                        + " \"None. \" and why")
                .containsExactlyInAnyOrderElementsOf(served);

        var tools = offered().stream().map(Tool::name).toList();
        var used = new TreeSet<String>();
        listed.forEach((request, cell) -> {
            var names = Pattern.compile("`(\\w+)`")
                    .matcher(cell)
                    .results()
                    .map(name -> name.group(1))
                    .toList();
            assertThat(tools).as(request).containsAll(names);
            if (!cell.startsWith("None. ")) {
                assertThat(names)
                        .as(request + " has a tool, or \"None. \" and why")
                        .isNotEmpty();
                used.addAll(names);
            }
        });
        // What only an assistant can do, because the web API has no search.
        used.add("search_meeting_notes");
        assertThat(used).containsExactlyInAnyOrderElementsOf(tools);
    }

    @Test
    @DisplayName("Every kind of provider is specified, or left out on purpose")
    void noProviderIsForgotten() {
        var scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition found) {
                return found.getMetadata().isInterface();
            }
        };
        scanner.addIncludeFilter(new AssignableTypeFilter(Provider.class));

        assertThat(scanner.findCandidateComponents("com.cka"))
                .extracting(found -> found.getBeanClassName())
                .containsExactlyInAnyOrderElementsOf(Stream.concat(LEFT_OUT.stream(), SPECIFIED.stream())
                        .map(Class::getName)
                        .toList());
    }

    @Test
    @DisplayName("The README and the public site link to it")
    void itCanBeFound() throws Exception {
        assertThat(Files.readString(ROOT.resolve("README.md"))).contains("](docs/mcp-spec.md)");
        assertThat(Files.readString(ROOT.resolve("site/index.html")))
                .contains(
                        "href=\"https://github.com/JamesTwisleton/capture-knowledge-action/blob/main/docs/mcp-spec.md\"");
    }

    /** What a client is told, in the order of their names. */
    private List<Tool> offered() {
        return ask(client -> client.listTools().tools()).stream()
                .sorted(Comparator.comparing(Tool::name))
                .toList();
    }

    private <T> T ask(Function<McpSyncClient, T> question) {
        try (var client = McpClient.sync(HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                        .requestBuilder(HttpRequest.newBuilder().header("Authorization", "Bearer " + KEY))
                        .build())
                .build()) {
            client.initialize();
            return question.apply(client);
        }
    }

    private static String describe(Tool tool) {
        var hints = tool.annotations();
        return "#### `%s`\n\n%s\n\nHints: `readOnlyHint` %s, `destructiveHint` %s, `idempotentHint` %s, `openWorldHint` %s.\n\n%s"
                .formatted(
                        tool.name(),
                        tool.description(),
                        hints.readOnlyHint(),
                        hints.destructiveHint(),
                        hints.idempotentHint(),
                        hints.openWorldHint(),
                        schemas(
                                json(JSON.writeValueAsString(tool.inputSchema())),
                                json(JSON.writeValueAsString(tool.outputSchema()))));
    }

    /** What this interface itself asks for, in the order of their names. */
    private static Stream<Method> operations(Class<? extends Provider> provider) {
        var shape = provider == ContentListener.class ? Listening.class : provider;
        return Arrays.stream(shape.getDeclaredMethods())
                .filter(method -> !method.isSynthetic() && !Modifier.isStatic(method.getModifiers()))
                .sorted(Comparator.comparing(Method::getName));
    }

    private static String describe(Method operation) {
        return "#### `" + operation.getName().replaceAll("([A-Z])", "_$1").toLowerCase() + "`\n\n"
                + schemas(
                        json(McpJsonSchemaGenerator.generateForMethodInput(operation)),
                        answer(operation.getGenericReturnType()));
    }

    /** MCP wants an object, so whatever is not one goes in a field called result, which is left out when empty. */
    private static @Nullable Map<String, Object> answer(Type type) {
        if (type == void.class) {
            return null;
        }
        if (type instanceof Class<?> found && found.isRecord()) {
            return json(McpJsonSchemaGenerator.generateFromType(type));
        }
        var optional = type instanceof ParameterizedType generic && generic.getRawType() == Optional.class;
        var schema = json(McpJsonSchemaGenerator.generateFromType(
                optional ? ((ParameterizedType) type).getActualTypeArguments()[0] : type));
        var wrapped = new LinkedHashMap<String, Object>(
                Map.of("type", "object", "properties", Map.of("result", schema), "additionalProperties", false));
        if (!optional) {
            wrapped.put("required", List.of("result"));
        }
        return wrapped;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> json(String schema) {
        Map<String, Object> read = JSON.readValue(schema, Map.class);
        read.remove("$schema"); // The same everywhere, so the document says it once.
        return read;
    }

    private static String schemas(Object takes, @Nullable Object answers) {
        return "<details><summary>Schemas</summary>\n\nTakes:\n\n```json\n" + JSON.writeValueAsString(takes)
                + "\n```\n\n"
                + (answers == null
                        ? "Answers nothing.\n"
                        : "Answers:\n\n```json\n" + JSON.writeValueAsString(answers) + "\n```\n")
                + "\n</details>\n";
    }
}

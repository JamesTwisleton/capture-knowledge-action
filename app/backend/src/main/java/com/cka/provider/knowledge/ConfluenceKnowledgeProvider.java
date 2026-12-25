package com.cka.provider.knowledge;

import com.cka.core.CapturedContent;
import com.cka.core.PageReference;
import com.cka.core.Summary;
import com.cka.provider.ProviderHealth;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * One Confluence Cloud space (T24): one page per meeting, through REST API v2.
 *
 * <p>Every request that fails or is refused is a {@link ConfluenceException}, and nothing is retried here.
 */
public class ConfluenceKnowledgeProvider implements KnowledgeProvider {

    /** Enough of Confluence's answer to act on, and not a proxy's whole error page. */
    private static final int MAX_REASON = 300;

    /** Confluence takes 255. The rest is for what sets a second page with the same title apart. */
    private static final int MAX_TITLE = 220;

    /** The most that Confluence takes, and answers with, at once. So there is never a second page of answers. */
    private static final int MAX_IDS = 250;

    private final String pagesUrl;
    private final String spaceUrl;
    private final String cloudId;
    private final String spaceKey;
    private final ConfluencePage page;
    private final boolean recaptureDeletedPages;
    private final Clock clock;
    private final RestClient confluence;

    /** A space keeps its ID, so it is asked for once. */
    private volatile String spaceId;

    ConfluenceKnowledgeProvider(
            String apiUrl,
            String cloudId,
            String spaceKey,
            String email,
            String token,
            ConfluencePage page,
            boolean recaptureDeletedPages,
            Clock clock) {
        require(cloudId.matches("[0-9a-fA-F-]{36}"), "CONFLUENCE_CLOUD_ID", "the site's cloud ID");
        require(spaceKey.matches("~?[\\w.-]+"), "CONFLUENCE_SPACE", "a space's key, for example CKA");
        require(
                email.matches("[!-~&&[^:]]+@[!-~&&[^:]]+"),
                "CONFLUENCE_EMAIL",
                "the email address of the token's account");
        // Checked here because a key with a space or a line break in it was pasted wrongly.
        require(token.matches("[!-~]+"), "the file data/secrets/cka.knowledge.confluence.token", "an API token");
        var api = apiUrl + "/ex/confluence/" + cloudId + "/wiki/api/v2";
        this.pagesUrl = api + "/pages";
        this.spaceUrl = api + "/spaces?keys=" + spaceKey;
        this.cloudId = cloudId;
        this.spaceKey = spaceKey;
        this.page = page;
        this.recaptureDeletedPages = recaptureDeletedPages;
        this.clock = clock;
        var http = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        http.setReadTimeout(Duration.ofSeconds(30));
        var signIn = Base64.getEncoder().encodeToString((email + ":" + token).getBytes(StandardCharsets.UTF_8));
        this.confluence = RestClient.builder()
                .requestFactory(http)
                .defaultHeaders(headers -> headers.setBasicAuth(signIn))
                .defaultStatusHandler(status -> !status.is2xxSuccessful(), (request, response) -> {
                    // The reason is stored and shown, and Confluence, or a proxy before it, may repeat the
                    // token. Reading that much more means one that is cut short is still recognised.
                    var answer = new String(
                            response.getBody().readNBytes(MAX_REASON + signIn.length()), StandardCharsets.UTF_8);
                    // Its beginning will do: "=" and "/" are written differently in JSON and in addresses.
                    var reason =
                            answer.contains(start(token)) || answer.contains(start(signIn)) || answer.contains(email)
                                    ? "(its answer repeated the token or the account)"
                                    : answer.substring(0, Math.min(answer.length(), MAX_REASON));
                    var status = response.getStatusCode().value();
                    throw new Refusal("Confluence answered " + status + ": " + reason, status);
                })
                .build();
    }

    private static String start(String secret) {
        return secret.substring(0, Math.min(secret.length(), 16));
    }

    private static void require(boolean valid, String setting, String expected) {
        if (!valid) {
            throw new IllegalStateException("Set " + setting + " in app/ to " + expected
                    + ", or set CKA_PROVIDER_KNOWLEDGE=markdown-vault to keep notes in a folder.");
        }
    }

    /**
     * Confluence refuses a second page with the same title in a space, as 400, which is also what it says of
     * any other mistake. So a refused title is tried with the time after it, and then with something nobody
     * else has. Looking for the title instead would miss a page that this account may not see.
     */
    @Override
    public PageReference store(String pipelineId, CapturedContent content, Summary summary) {
        var store = storeId();
        var title = title(content.title());
        var dated = title + "_" + MarkdownVaultKnowledgeProvider.SUFFIX.format(LocalDateTime.now(clock));
        var body = page.write(pipelineId, content, summary);
        ConfluenceException refused = null;
        for (var free :
                List.of(title, dated, dated + "_" + UUID.randomUUID().toString().substring(0, 8))) {
            try {
                var created = create(free, body);
                return PageReference.builder()
                        .store(store)
                        .id(created.id())
                        .location(
                                created.links() == null
                                        ? "page " + created.id()
                                        : created.links().base()
                                                + created.links().webui())
                        .build();
            } catch (ConfluenceException e) {
                // Which of the two says that a title is taken is not in Confluence's description.
                if (!e.isStatus(400) && !e.isStatus(409)) {
                    throw e;
                }
                refused = e;
            }
        }
        throw refused;
    }

    private Page create(String title, String body) {
        return attempt(
                "create a page",
                () -> confluence
                        .post()
                        .uri(URI.create(pagesUrl))
                        .body(Map.of(
                                "spaceId",
                                spaceId(),
                                "status",
                                "current",
                                "title",
                                title,
                                "body",
                                Map.of("representation", "storage", "value", body)))
                        .retrieve()
                        .body(Page.class));
    }

    private static String title(String title) {
        var line = ConfluencePage.printable(title).replaceAll("\\s+", " ").strip();
        var end = Math.min(line.length(), MAX_TITLE);
        // Not half of an emoji.
        if (end < line.length() && Character.isLowSurrogate(line.charAt(end))) {
            end--;
        }
        return line.isEmpty() ? "Untitled" : line.substring(0, end);
    }

    /** By their IDs, which are the space's and the site's own: a site can be renamed. */
    @Override
    public String storeId() {
        return "confluence:" + cloudId + "/" + spaceId();
    }

    private String spaceId() {
        if (spaceId == null) {
            spaceId = findSpace()
                    .orElseThrow(() -> new ConfluenceException(
                            "Confluence has no space " + spaceKey + " that CKA's account can see", null));
        }
        return spaceId;
    }

    private Optional<String> findSpace() {
        return attempt(
                        "find the space",
                        () -> confluence
                                .get()
                                .uri(URI.create(spaceUrl))
                                .retrieve()
                                .body(Spaces.class))
                .results()
                .stream()
                .filter(space -> spaceKey.equalsIgnoreCase(space.key()))
                .map(Space::id)
                .findFirst();
    }

    @Override
    public Optional<String> read(String pipelineId, String pageId, String title) {
        // From CKA's own database, and still nothing else may become part of an address.
        if (!pageId.matches("[0-9]+")) {
            return Optional.empty();
        }
        try {
            var found = attempt(
                    "read a page",
                    () -> confluence
                            .get()
                            .uri(URI.create(pagesUrl + "/" + pageId + "?body-format=storage"))
                            .retrieve()
                            .body(Page.class));
            if ("trashed".equals(found.status())) {
                return Optional.empty();
            }
            if (found.body() == null || found.body().storage() == null) {
                throw new ConfluenceException("Confluence gave page " + pageId + " without its text", null);
            }
            return ConfluencePage.read(pipelineId, found.body().storage().value());
        } catch (ConfluenceException e) {
            if (e.isStatus(404)) {
                return Optional.empty();
            }
            throw e;
        }
    }

    /**
     * Those in the space's trash. One that is not found may only be hidden from CKA's account. So may one that
     * was deleted from the trash too, and that is not noticed either.
     */
    @Override
    public Set<String> deleted(String pipelineId, Set<String> pageIds) {
        var deleted = new HashSet<String>();
        var ids = List.copyOf(pageIds);
        for (var from = 0; from < ids.size(); from += MAX_IDS) {
            var some = ids.subList(from, Math.min(from + MAX_IDS, ids.size()));
            var url = pagesUrl + "?status=trashed&limit=" + MAX_IDS + "&id=" + String.join(",", some);
            attempt(
                            "look for deleted pages",
                            () -> confluence
                                    .get()
                                    .uri(URI.create(url))
                                    .retrieve()
                                    .body(Pages.class))
                    .results()
                    .stream()
                    .filter(found -> "trashed".equals(found.status()) && some.contains(found.id()))
                    .forEach(found -> deleted.add(found.id()));
        }
        return deleted;
    }

    @Override
    public boolean deletingAsksAgain() {
        return recaptureDeletedPages;
    }

    @Override
    public ProviderHealth checkHealth() {
        try {
            return findSpace().isPresent()
                    ? ProviderHealth.up("can see the space " + spaceKey + "; permission to write is not checked")
                    : ProviderHealth.down("there is no space " + spaceKey + " that CKA's account can see");
        } catch (ConfluenceException e) {
            return ProviderHealth.down(
                    e.isStatus(401)
                            ? "Confluence refused the API token. It may have expired, as each does within a year, or lack "
                                    + "one of the scopes that .env.example lists"
                            : "cannot look for the space " + spaceKey + ": Confluence "
                                    + (e.status() == null ? "did not answer" : "answered " + e.status()));
        } catch (Exception e) {
            return ProviderHealth.down("cannot look for the space " + spaceKey, e);
        }
    }

    /** Runs one request, and says what was being attempted if it fails. */
    private <T> T attempt(String doing, Supplier<T> request) {
        var could = "Could not " + doing + " in the space " + spaceKey + ". ";
        T answer;
        try {
            answer = request.get();
        } catch (RestClientException e) {
            throw e.getCause() instanceof Refusal refusal
                    ? new ConfluenceException(could + refusal.getMessage(), refusal.status)
                    : new ConfluenceException(could + e.getMessage(), null);
        }
        if (answer == null) {
            throw new ConfluenceException(could + "Its answer was empty", null);
        }
        return answer;
    }

    /** Spring makes it the cause of its own, as it does any failure to read an answer. */
    private static final class Refusal extends IOException {
        private final int status;

        private Refusal(String message, int status) {
            super(message);
            this.status = status;
        }
    }

    private record Spaces(List<Space> results) {
        private Spaces {
            results = results == null ? List.of() : results;
        }
    }

    private record Space(String id, String key) {}

    private record Pages(List<Page> results) {
        private Pages {
            results = results == null ? List.of() : results;
        }
    }

    private record Page(
            String id,
            String status,
            Body body,
            @JsonProperty("_links") Links links) {}

    private record Body(Storage storage) {}

    private record Storage(String value) {}

    private record Links(String base, String webui) {}
}

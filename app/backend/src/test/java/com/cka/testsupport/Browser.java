package com.cka.testsupport;

import java.io.IOException;
import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * One person's browser: it keeps cookies, and sends CKA's forged-request token with each change as
 * the front end does. Redirects are followed by hand, because the last one goes to a front end
 * that is not running.
 */
public class Browser {

    /** Not the default, port 3000, so that code which ignores the setting fails. */
    public static final String FRONT_END = "http://localhost:3999";

    private final CookieManager cookies = new CookieManager();
    private final HttpClient client =
            HttpClient.newBuilder().cookieHandler(cookies).build();
    private final URI backend;
    private String csrfToken = "";

    public Browser(int port) {
        backend = URI.create("http://localhost:" + port);
    }

    public String sessionId() {
        return cookies.getCookieStore().getCookies().stream()
                .filter(cookie -> cookie.getName().equals("JSESSIONID"))
                .map(HttpCookie::getValue)
                .findFirst()
                .orElseThrow();
    }

    public HttpResponse<String> get(String path) {
        return send(to(path));
    }

    public HttpResponse<String> post(String path, String json, String... headers) {
        return change("POST", path, json, headers);
    }

    /** @param headers a name, its value, the next name, and so on */
    public HttpResponse<String> change(String method, String path, String json, String... headers) {
        var request =
                to(path).header("X-CSRF-TOKEN", csrfToken).method(method, HttpRequest.BodyPublishers.ofString(json));
        return send(headers.length == 0 ? request : request.headers(headers));
    }

    /**
     * What a plain form could send, but with the token too, so that what refuses it is the endpoint.
     *
     * @param contentType null to leave it out
     */
    public HttpResponse<String> postForm(String path, String contentType, String body) {
        var form = HttpRequest.newBuilder(backend.resolve(path)).header("X-CSRF-TOKEN", csrfToken);
        if (contentType != null) {
            form.header("Content-Type", contentType);
        }
        return send(form.POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    /** For a request a test wants to shape itself, such as a forged one. */
    public HttpRequest.Builder to(String path) {
        return HttpRequest.newBuilder(backend.resolve(path)).header("Content-Type", "application/json");
    }

    public HttpResponse<String> send(HttpRequest.Builder request) {
        try {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Opens Spring's sign-in page, which holds a valid token even for somebody not signed in. */
    public Browser openSignInPage() {
        csrfToken = firstMatch(
                "name=\"_csrf\"[^>]*value=\"([^\"]+)\"", get("/login").body());
        return this;
    }

    public Browser signInAsLocal(String password) {
        return signIn("local", password);
    }

    public Browser signIn(String username, String password) {
        return openSignInPage().submitSignIn(username, password);
    }

    /** From the sign-in page that is open already. */
    public Browser submitSignIn(String username, String password) {
        var form = "username=" + encoded(username) + "&password=" + encoded(password) + "&_csrf=" + encoded(csrfToken);
        follow(send(HttpRequest.newBuilder(backend.resolve("/login"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))));
        return this;
    }

    /** @return the page sign-in ended on: the front end's address, or the error page's text */
    public String signInThrough(String registration) {
        return follow(get("/oauth2/authorization/" + registration));
    }

    private String follow(HttpResponse<String> response) {
        while (response.headers().firstValue("Location").isPresent()) {
            var next = response.uri()
                    .resolve(response.headers().firstValue("Location").get());
            if (next.toString().equals(FRONT_END)) {
                csrfToken =
                        firstMatch("\"csrfToken\":\"([^\"]+)\"", get("/api/me").body());
                return FRONT_END;
            }
            response = send(HttpRequest.newBuilder(next));
        }
        return response.body();
    }

    private static String encoded(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String firstMatch(String pattern, String text) {
        var matcher = Pattern.compile(pattern).matcher(text);
        if (!matcher.find()) {
            throw new IllegalStateException("No " + pattern + " in: " + text);
        }
        return matcher.group(1);
    }
}

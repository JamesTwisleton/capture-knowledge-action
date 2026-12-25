package com.cka.testsupport;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * An OpenID Connect provider that signs in whoever the test says, over real HTTP with real
 * signatures. It follows the specification as CKA's author read it, so it cannot show what Google
 * or Okta really send.
 */
public class FakeIdentityProvider {

    public static final String CLIENT_ID = "cka-test";

    private final RSAKey key;
    private final HttpServer server;
    private Map<String, Object> idTokenClaims = Map.of();
    private Map<String, Object> userInfo = Map.of();
    private String nonce;
    private String refusal;

    public FakeIdentityProvider() {
        try {
            key = new RSAKeyGenerator(2048).keyID("test").generate();
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (JOSEException | IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/.well-known/openid-configuration", exchange -> json(exchange, metadata()));
        server.createContext("/keys", exchange -> json(exchange, new JWKSet(key.toPublicJWK()).toJSONObject()));
        server.createContext("/authorize", this::authorize);
        server.createContext("/token", exchange -> json(exchange, tokens()));
        server.createContext("/userinfo", exchange -> json(exchange, with(userInfo, "sub", "1138")));
        server.start();
    }

    public String issuer() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /** The next sign-in is this person's, as the ID token and the user info endpoint describe them. */
    public void nextPersonIs(Map<String, Object> idTokenClaims, Map<String, Object> userInfo) {
        this.idTokenClaims = idTokenClaims;
        this.userInfo = userInfo;
        this.refusal = null;
    }

    /** The next sign-in is refused by the provider, in these words. */
    public void nextSignInIsRefused(String description) {
        refusal = description;
    }

    private Map<String, Object> metadata() {
        return Map.of(
                "issuer", issuer(),
                "authorization_endpoint", issuer() + "/authorize",
                "token_endpoint", issuer() + "/token",
                "jwks_uri", issuer() + "/keys",
                "userinfo_endpoint", issuer() + "/userinfo",
                "subject_types_supported", new String[] {"public"});
    }

    private void authorize(HttpExchange exchange) throws IOException {
        var query = UriComponentsBuilder.fromUri(exchange.getRequestURI())
                .build()
                .getQueryParams()
                .toSingleValueMap();
        nonce = query.get("nonce");
        var answer = refusal == null
                ? "?code=a-code"
                : "?error=access_denied&error_description=" + URLEncoder.encode(refusal, StandardCharsets.UTF_8);
        exchange.getResponseHeaders()
                .add("Location", query.get("redirect_uri") + answer + "&state=" + query.get("state"));
        exchange.sendResponseHeaders(302, -1);
        exchange.close();
    }

    private Map<String, Object> tokens() {
        var claims = new JWTClaimsSet.Builder()
                .issuer(issuer())
                .audience(CLIENT_ID)
                .subject("1138")
                .issueTime(new Date())
                .expirationTime(Date.from(Instant.now().plusSeconds(60)))
                .claim("nonce", nonce);
        idTokenClaims.forEach(claims::claim);
        var idToken = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims.build());
        try {
            idToken.sign(new RSASSASigner(key));
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
        return Map.of("access_token", "opaque", "token_type", "Bearer", "id_token", idToken.serialize());
    }

    private static Map<String, Object> with(Map<String, Object> claims, String name, String value) {
        var all = new HashMap<>(claims);
        all.put(name, value);
        return all;
    }

    private static void json(HttpExchange exchange, Map<String, Object> body) {
        var bytes = JSONObjectUtils.toJSONString(body).getBytes(StandardCharsets.UTF_8);
        try (exchange) {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

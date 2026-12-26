package com.cka.security;

import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;
import static org.springframework.security.authorization.AuthorityAuthorizationManager.hasRole;
import static org.springframework.security.authorization.AuthorizationManagers.anyOf;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.RequestCacheConfigurer;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2LoginAuthenticationFilter;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AuthorizationManagerWebInvocationPrivilegeEvaluator.HttpServletRequestTransformer;
import org.springframework.security.web.access.PathPatternRequestTransformer;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/** Who can sign in, and which role each endpoint needs (T26). */
@Slf4j
@Configuration
@ConditionalOnWebApplication // PipelineRestartTest starts CKA without one, and then there is nothing to call
@EnableConfigurationProperties(AccessLists.class)
class SecurityConfiguration {

    private final boolean localAccount;
    private final boolean identityProvider;
    private final SignInLimits limits;

    SecurityConfiguration(
            @Value("${cka.access.local-password}") String localPassword,
            ObjectProvider<ClientRegistrationRepository> identityProviders,
            Environment environment,
            SignInLimits limits) {
        this.limits = limits;
        localAccount = !localPassword.isBlank();
        identityProvider = identityProviders.getIfAvailable() != null;
        if (environment.acceptsProfiles(Profiles.of("production")) && (localAccount || !identityProvider)) {
            throw new IllegalStateException("The production profile needs an identity provider"
                    + " (spring.security.oauth2.client.*) and no local account (cka.access.local-password).");
        }
        if (!localAccount && !identityProvider) {
            log.warn("Nobody can sign in: add the secret cka.access.local-password, or configure an identity provider");
        }
    }

    /** Every endpoint is listed here with the role it needs. One that is not listed is refused. */
    @Bean
    SecurityFilterChain everythingIsRefusedUnlessListed(
            HttpSecurity http,
            AccessLists access,
            MetricsKey metricsKey,
            @Value("${cka.api.allowed-origin}") String frontEnd) {
        http.authorizeHttpRequests(requests -> requests
                // Not a way in: this is how a 400 or 500 from a permitted request reaches the caller.
                .dispatcherTypeMatchers(DispatcherType.ERROR)
                .permitAll()
                .requestMatchers(GET, "/actuator/health")
                .permitAll()
                // Any signed-in person, so that somebody with no role can be told so.
                .requestMatchers(GET, "/api/me")
                .authenticated()
                // Reading what CKA did with meetings, and whether it is working.
                .requestMatchers(
                        GET,
                        "/api/actions",
                        "/api/captures/unstored",
                        "/api/failed-steps",
                        "/api/meetings",
                        "/api/meetings/{chainId}/chain",
                        "/api/meetings/{chainId}/note",
                        "/api/status",
                        "/api/trust",
                        "/api/unmatched-mentions")
                .hasRole(Role.VIEWER.name())
                .requestMatchers(
                        POST,
                        "/api/actions/accept",
                        "/api/actions/reject",
                        "/api/actions/{id}/retry",
                        "/api/captures/unstored/retry",
                        "/api/failed-steps/{id}/retry")
                .hasRole(Role.APPROVER.name())
                // Settings, and whatever nobody has yet decided an approver may do.
                .requestMatchers(
                        GET,
                        "/actuator/flyway",
                        "/api/prompts",
                        "/api/suggestions",
                        "/api/thresholds",
                        "/api/work-items")
                .hasRole(Role.ADMINISTRATOR.name())
                .requestMatchers(
                        POST,
                        "/api/actions/{id}/dismiss",
                        "/api/demo/reset",
                        "/api/failed-steps/{id}/dismiss",
                        "/api/failed-steps/{id}/switch",
                        "/api/prompts",
                        "/api/unmatched-mentions/{id}/dismiss",
                        "/api/unmatched-mentions/{id}/link")
                .hasRole(Role.ADMINISTRATOR.name())
                // Prometheus cannot sign in, so it may send a key instead (T27).
                .requestMatchers(GET, "/actuator/prometheus")
                .access(anyOf(hasRole(Role.ADMINISTRATOR.name()), metricsKey))
                .requestMatchers(PUT, "/api/thresholds")
                .hasRole(Role.ADMINISTRATOR.name())
                .anyRequest()
                .denyAll());

        // 401 rather than a redirect to the sign-in page, which fetch() would follow. Registered as
        // a default: authenticationEntryPoint() would switch Spring's sign-in page off.
        http.exceptionHandling(errors -> errors.defaultAuthenticationEntryPointFor(
                (request, response, refused) -> {
                    response.setStatus(HttpStatus.UNAUTHORIZED.value());
                    var why = SignInLimits.whyEnded(request.getSession(false));
                    if (why != null) {
                        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                        response.getWriter().write("{\"endedBecause\":\"" + why + "\"}");
                    }
                },
                AnyRequestMatcher.INSTANCE));
        // Before the session is read, so that one whose time is up signs nobody in.
        http.addFilterBefore(
                (request, response, chain) -> {
                    var asked = (HttpServletRequest) request;
                    var session = asked.getSession(false);
                    if (session != null) {
                        limits.check(session, asked.getHeader(SignInLimits.PERSON_ACTIVE) != null);
                    }
                    chain.doFilter(request, response);
                },
                SecurityContextHolderFilter.class);
        // Signing in always returns to the front end, so there is no request to remember.
        http.requestCache(RequestCacheConfigurer::disable);
        http.cors(Customizer.withDefaults());
        http.logout(logout ->
                logout.logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)));

        if (localAccount) {
            http.formLogin(form -> form.successHandler(startAt(frontEnd)));
        }
        if (identityProvider) {
            http.oauth2Login(login -> login.successHandler(startAt(frontEnd))
                    .withObjectPostProcessor(new LogWhySignInFailed())
                    .userInfoEndpoint(userInfo -> userInfo.oidcUserService(new VerifiedEmailUserService(access))
                            // Used when the "openid" scope is missing, where nothing verifies an address.
                            .userService(request -> {
                                throw new OAuth2AuthenticationException(new OAuth2Error(
                                        "openid_scope_missing",
                                        "The registration must ask for the openid scope",
                                        null));
                            })));
        }
        return http.build();
    }

    /** Every way of signing in must end here, or the session has no limits and its first request fails. */
    private AuthenticationSuccessHandler startAt(String frontEnd) {
        return (request, response, person) -> {
            limits.start(request.getSession());
            response.sendRedirect(frontEnd);
        };
    }

    /**
     * {@code /api/me} asks the list above what somebody may do. Spring makes a stand-in request for that, which
     * throws when the list's first rule asks what kind of request it is.
     */
    @Bean
    HttpServletRequestTransformer standInForAnOrdinaryRequest() {
        var usual = new PathPatternRequestTransformer();
        return standIn -> new HttpServletRequestWrapper(usual.transform(standIn)) {
            @Override
            public DispatcherType getDispatcherType() {
                return DispatcherType.REQUEST;
            }
        };
    }

    /**
     * Spring's page says "Invalid credentials" whatever went wrong, so the log has to say what did.
     * Set on the filter because {@code failureHandler(...)} would switch that page's message off.
     */
    private static final class LogWhySignInFailed implements ObjectPostProcessor<OAuth2LoginAuthenticationFilter> {

        private final AuthenticationFailureHandler page = new SimpleUrlAuthenticationFailureHandler("/login?error");

        @Override
        public <F extends OAuth2LoginAuthenticationFilter> F postProcess(F filter) {
            filter.setAuthenticationFailureHandler((request, response, failure) -> {
                // The provider's own words can be in here, so they are kept to one line.
                log.warn(
                        "Sign-in failed: {}",
                        String.valueOf(failure.getMessage()).replaceAll("[\\p{Cc}\\u2028\\u2029]", " "));
                page.onAuthenticationFailure(request, response, failure);
            });
            return filter;
        }
    }

    /** Declared even when empty, so that {@code spring.security.user.*} cannot add an account of its own. */
    @Bean
    UserDetailsService localAccount(@Value("${cka.access.local-password}") String password) {
        var accounts = new InMemoryUserDetailsManager();
        if (localAccount) {
            accounts.createUser(User.withUsername("local")
                    .password(PasswordEncoderFactories.createDelegatingPasswordEncoder()
                            .encode(password))
                    .authorities(Role.ADMINISTRATOR.authorities())
                    .build());
        }
        return accounts;
    }

    /** The front end is on another port, so the browser needs telling that it may call and send its cookie. */
    @Bean
    UrlBasedCorsConfigurationSource corsConfigurationSource(@Value("${cka.api.allowed-origin}") String frontEnd) {
        var frontEndOnly = new CorsConfiguration();
        frontEndOnly.setAllowedOrigins(List.of(frontEnd));
        frontEndOnly.setAllowedMethods(List.of("GET", "POST", "PUT"));
        frontEndOnly.setAllowedHeaders(List.of("Content-Type", "X-CSRF-TOKEN", SignInLimits.PERSON_ACTIVE));
        frontEndOnly.setAllowCredentials(true);
        var everywhere = new UrlBasedCorsConfigurationSource();
        everywhere.registerCorsConfiguration("/**", frontEndOnly);
        return everywhere;
    }
}

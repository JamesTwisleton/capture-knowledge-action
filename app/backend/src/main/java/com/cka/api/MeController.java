package com.cka.api;

import com.cka.security.Role;
import com.cka.security.SignInLimits;
import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.access.WebInvocationPrivilegeEvaluator;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Who is signed in, and what the front end needs to act for them. */
@RestController
@ConditionalOnWebApplication // Some tests start CKA without one, and then there are no endpoints to list.
@RequiredArgsConstructor
class MeController {

    /** Named after its bean, because Actuator has another of this type. */
    private final RequestMappingHandlerMapping requestMappingHandlerMapping;

    private final WebInvocationPrivilegeEvaluator access;
    private final SignInLimits limits;
    private final Clock clock;

    @GetMapping("/api/me")
    Me me(Principal person, HttpServletRequest request, CsrfToken csrf) {
        var highest = Arrays.stream(Role.values())
                .filter(role -> request.isUserInRole(role.name()))
                .reduce((lower, higher) -> higher)
                .orElse(null);
        var end = limits.endOf(request.getSession());
        var secondsLeft = Duration.between(clock.instant(), end.at()).toSeconds();
        return new Me(person.getName(), highest, mayAsk(), csrf.getToken(), secondsLeft, end.because());
    }

    /** Asked of the list in {@code SecurityConfiguration}, so that no other list of who may do what is needed. */
    private List<String> mayAsk() {
        var person = SecurityContextHolder.getContext().getAuthentication();
        return requestMappingHandlerMapping.getHandlerMethods().keySet().stream()
                .flatMap(endpoint -> endpoint.getPatternValues().stream()
                        .filter(path -> path.startsWith("/api/"))
                        .flatMap(path -> endpoint.getMethodsCondition().getMethods().stream()
                                .filter(method -> access.isAllowed("", path, method.name(), person))
                                .map(method -> method + " " + path)))
                .sorted()
                .toList();
    }

    /**
     * @param role null for somebody signed in whom no administrator has named
     * @param may each request that will not be refused for want of a role, such as {@code POST /api/actions/{id}/retry}
     * @param csrfToken to send back as {@code X-CSRF-TOKEN} with every change
     * @param secondsLeft until they are signed out, if they do nothing more
     * @param endsBecause which limit signs them out then
     */
    record Me(
            String name,
            Role role,
            List<String> may,
            String csrfToken,
            long secondsLeft,
            SignInLimits.Ending endsBecause) {}
}

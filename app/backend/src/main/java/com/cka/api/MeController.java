package com.cka.api;

import com.cka.security.Role;
import com.cka.security.SignInLimits;
import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import lombok.RequiredArgsConstructor;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Who is signed in, and what the front end needs to act for them. */
@RestController
@RequiredArgsConstructor
class MeController {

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
        return new Me(person.getName(), highest, csrf.getToken(), secondsLeft, end.because());
    }

    /**
     * @param role null for somebody signed in whom no administrator has named
     * @param csrfToken to send back as {@code X-CSRF-TOKEN} with every change
     * @param secondsLeft until they are signed out, if they do nothing more
     * @param endsBecause which limit signs them out then
     */
    record Me(String name, Role role, String csrfToken, long secondsLeft, SignInLimits.Ending endsBecause) {}
}

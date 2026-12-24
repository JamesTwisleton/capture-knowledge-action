package com.cka.api;

import com.cka.security.Role;
import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import java.util.Arrays;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Who is signed in, and what the front end needs to act for them. */
@RestController
class MeController {

    @GetMapping("/api/me")
    Me me(Principal person, HttpServletRequest request, CsrfToken csrf) {
        var highest = Arrays.stream(Role.values())
                .filter(role -> request.isUserInRole(role.name()))
                .reduce((lower, higher) -> higher)
                .orElse(null);
        return new Me(person.getName(), highest, csrf.getToken());
    }

    /**
     * @param role null for somebody signed in whom no administrator has named
     * @param csrfToken to send back as {@code X-CSRF-TOKEN} with every change
     */
    record Me(String name, Role role, String csrfToken) {}
}

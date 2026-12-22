package com.cka.security;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Who has which role: the email addresses an administrator listed in configuration. */
@ConfigurationProperties("cka.access")
record AccessLists(Set<String> viewers, Set<String> approvers, Set<String> administrators) {

    AccessLists {
        viewers = normalised(viewers);
        approvers = normalised(approvers);
        administrators = normalised(administrators);
    }

    /** The highest role an address is listed for, or empty for somebody nobody has named. */
    Optional<Role> roleOf(String email) {
        if (administrators.contains(email)) {
            return Optional.of(Role.ADMINISTRATOR);
        }
        if (approvers.contains(email)) {
            return Optional.of(Role.APPROVER);
        }
        return viewers.contains(email) ? Optional.of(Role.VIEWER) : Optional.empty();
    }

    static String normalised(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    private static Set<String> normalised(Set<String> emails) {
        return emails.stream().map(AccessLists::normalised).collect(Collectors.toUnmodifiableSet());
    }
}

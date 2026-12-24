package com.cka.security;

import java.util.Arrays;
import java.util.List;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/** What a person may do, lowest first. Each role includes the ones before it. */
public enum Role {
    /** Reads. */
    VIEWER,
    /** Also accepts, rejects and retries. */
    APPROVER,
    /** Also changes prompts, thresholds and settings. */
    ADMINISTRATOR;

    List<GrantedAuthority> authorities() {
        return Arrays.stream(values())
                .filter(role -> role.compareTo(this) <= 0)
                .<GrantedAuthority>map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                .toList();
    }
}

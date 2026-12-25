package com.cka.security;

import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.stereotype.Component;

/**
 * How long somebody stays signed in. The servlet container's own limit cannot do this: it counts every
 * request, and an open page sends one every 3 seconds by itself.
 *
 * <p>A session that has ended is kept, signed out, so that the page can be told why.
 */
@Component
@ConditionalOnWebApplication
@RequiredArgsConstructor
public class SignInLimits {

    /** The front end names both lengths in what it says, in {@code sign-in.tsx}. */
    static final Duration IDLE = Duration.ofMinutes(30);

    static final Duration LONGEST = Duration.ofHours(12);

    /** What the front end adds to a request when the person has touched the page since the last one. */
    static final String PERSON_ACTIVE = "X-Person-Active";

    /** How long the container keeps a session nobody asks about, so that the reason outlives a weekend. */
    private static final Duration REMEMBERED = Duration.ofDays(7);

    private static final String SIGNED_IN_AT = "cka.signedInAt";
    private static final String LAST_ACTIVE_AT = "cka.lastActiveAt";
    private static final String ENDED = "cka.ended";

    private final Clock clock;

    public enum Ending {
        IDLE,
        LONGEST
    }

    /** When this sign-in ends if the person does nothing more, and which limit ends it. */
    public record End(Instant at, Ending because) {}

    void start(HttpSession session) {
        session.setMaxInactiveInterval((int) REMEMBERED.toSeconds());
        session.setAttribute(SIGNED_IN_AT, clock.instant());
        session.setAttribute(LAST_ACTIVE_AT, clock.instant());
        session.removeAttribute(ENDED);
    }

    /** Signs the session out if its time is up. Otherwise notes whether the person did something. */
    void check(HttpSession session, boolean personActive) {
        if (session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY) == null) {
            return;
        }
        var end = endOf(session);
        if (!clock.instant().isBefore(end.at())) {
            // The forged-request token stays: the person may have the sign-in page open already.
            session.removeAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
            session.setAttribute(ENDED, end.because());
        } else if (personActive) {
            session.setAttribute(LAST_ACTIVE_AT, clock.instant());
        }
    }

    public End endOf(HttpSession session) {
        var idle = ((Instant) session.getAttribute(LAST_ACTIVE_AT)).plus(IDLE);
        var longest = ((Instant) session.getAttribute(SIGNED_IN_AT)).plus(LONGEST);
        return idle.isBefore(longest) ? new End(idle, Ending.IDLE) : new End(longest, Ending.LONGEST);
    }

    /** Which limit ended this session, or null if neither did. */
    static @Nullable Ending whyEnded(@Nullable HttpSession session) {
        return session == null ? null : (Ending) session.getAttribute(ENDED);
    }
}

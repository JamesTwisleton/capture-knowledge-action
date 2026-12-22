package com.cka.security;

import static java.nio.charset.StandardCharsets.US_ASCII;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.StandardClaimAccessor;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/**
 * Turns what the identity provider says into a person CKA knows: named by their verified email
 * address, holding the role that address is listed for. Without a verified address nobody is
 * signed in at all, so the name is as trustworthy as the provider's word for it.
 */
@RequiredArgsConstructor
class VerifiedEmailUserService implements OAuth2UserService<OidcUserRequest, OidcUser> {

    private final OidcUserService provider = new OidcUserService();
    private final AccessLists access;

    @Override
    public OidcUser loadUser(OidcUserRequest request) {
        var user = provider.loadUser(request);
        var email = verifiedEmail(user);
        var authorities = access.roleOf(email).map(Role::authorities).orElse(List.<GrantedAuthority>of());
        return new DefaultOidcUser(authorities, user.getIdToken(), user.getUserInfo()) {
            @Override
            public String getName() {
                return email;
            }
        };
    }

    /**
     * Providers put the address in the ID token, the user info, or both. The address and its
     * "verified" flag have to come from the same one, or the flag may be about another address.
     * When both have a verified one, the signed ID token wins.
     */
    private static String verifiedEmail(OidcUser user) {
        return Stream.<StandardClaimAccessor>of(user.getIdToken(), user.getUserInfo())
                .filter(Objects::nonNull)
                .filter(claims -> Boolean.TRUE.equals(claims.getEmailVerified()))
                .map(StandardClaimAccessor::getEmail)
                .filter(Objects::nonNull)
                // Lower-casing turns some foreign letters into ordinary ones, and so one address into another.
                .filter(US_ASCII.newEncoder()::canEncode)
                .map(AccessLists::normalised)
                .findFirst()
                .orElseThrow(() -> new OAuth2AuthenticationException(new OAuth2Error(
                        "email_not_verified",
                        "The identity provider gave no verified email address in plain ASCII",
                        null)));
    }
}

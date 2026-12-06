package com.example.questionnaire.security;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

import java.util.Map;
import java.util.Set;

/**
 * Loads the OIDC user (claims come from the ID token; no userinfo call is needed) and replaces
 * its authorities with the app roles from the configured roles claim and role map. Refuses (and
 * logs) a sign-in that carries no app role.
 */
public class OidcRoleUserService implements OAuth2UserService<OidcUserRequest, OidcUser> {

    public static final String ACCESS_DENIED = "access_denied";

    private final OAuth2UserService<OidcUserRequest, OidcUser> delegate;
    private final String rolesClaim;
    private final Map<String, String> roleMap;

    public OidcRoleUserService(String rolesClaim, Map<String, String> roleMap) {
        this(new OidcUserService(), rolesClaim, roleMap);
    }

    public OidcRoleUserService(OAuth2UserService<OidcUserRequest, OidcUser> delegate,
                               String rolesClaim, Map<String, String> roleMap) {
        this.delegate = delegate;
        this.rolesClaim = rolesClaim;
        this.roleMap = roleMap;
    }

    @Override
    public OidcUser loadUser(OidcUserRequest userRequest) throws OAuth2AuthenticationException {
        OidcUser user = delegate.loadUser(userRequest);
        Set<GrantedAuthority> authorities = RoleMapper.map(user.getClaims().get(rolesClaim), roleMap);
        String username = user.getClaims().get("preferred_username") instanceof String s ? s : null;
        if (authorities.isEmpty()) {
            SignInLog.refused(user.getSubject(), username, "no_role");
            throw new OAuth2AuthenticationException(new OAuth2Error(ACCESS_DENIED,
                    "You have no role in the questionnaire app", null));
        }
        String nameAttr = username != null ? "preferred_username" : "sub";
        return new DefaultOidcUser(authorities, user.getIdToken(), user.getUserInfo(), nameAttr);
    }
}

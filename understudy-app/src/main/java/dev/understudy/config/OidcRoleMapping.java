package dev.understudy.config;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;

/**
 * Turns an OpenID Connect provider's claims into Understudy roles and a readable user name, the same
 * way for people signing in to the dashboard and for bearer tokens. A role is granted when the roles
 * claim contains one of its configured values; an account without any gets no role and is refused
 * everything but {@code /api/me}.
 */
final class OidcRoleMapping {

  private final UnderstudySecurityProperties.Oidc settings;
  private final JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();

  OidcRoleMapping(UnderstudySecurityProperties.Oidc settings) {
    this.settings = settings;
  }

  /** A person signed in to the dashboard: claims of the ID token and, if fetched, the user info. */
  OidcUser user(OidcUser user) {
    Map<String, Object> claims = user.getClaims();
    Set<GrantedAuthority> authorities = new LinkedHashSet<>(user.getAuthorities());
    authorities.addAll(roles(claims));
    return new DefaultOidcUser(authorities, user.getIdToken(), user.getUserInfo(), nameClaim(claims));
  }

  /** A machine client or script calling the API with a bearer JWT. */
  JwtAuthenticationToken authentication(Jwt jwt) {
    Set<GrantedAuthority> authorities = new LinkedHashSet<>(scopes.convert(jwt));
    authorities.addAll(roles(jwt.getClaims()));
    return new JwtAuthenticationToken(jwt, authorities, jwt.getClaimAsString(nameClaim(jwt.getClaims())));
  }

  private Set<GrantedAuthority> roles(Map<String, Object> claims) {
    Set<String> values = claimValues(claims);
    Set<GrantedAuthority> roles = new LinkedHashSet<>();
    if (values.stream().anyMatch(settings.viewerValues()::contains)) {
      roles.add(new SimpleGrantedAuthority(Role.VIEWER.authority()));
    }
    if (values.stream().anyMatch(settings.operatorValues()::contains)) {
      roles.add(new SimpleGrantedAuthority(Role.OPERATOR.authority()));
    }
    return roles;
  }

  private String nameClaim(Map<String, Object> claims) {
    Object name = claims.get(settings.userNameClaim());
    return name instanceof String text && !text.isBlank() ? settings.userNameClaim() : IdTokenClaimNames.SUB;
  }

  /**
   * The roles claim as strings. Its name is looked up as is first, since some providers use URLs as
   * claim names (Auth0); otherwise a dotted name is a path into nested claims ({@code realm_access.roles}).
   * A list is taken element by element, a string is split at whitespace like the {@code scope} claim.
   */
  private Set<String> claimValues(Map<String, Object> claims) {
    String name = settings.rolesClaim();
    Object value = claims.containsKey(name) ? claims.get(name) : nested(claims, name.split("\\."));
    Set<String> values = new LinkedHashSet<>();
    if (value instanceof Collection<?> items) {
      items.forEach(item -> values.add(String.valueOf(item)));
    } else if (value instanceof String text) {
      values.addAll(Arrays.asList(text.trim().split("\\s+")));
    }
    return values;
  }

  private static Object nested(Map<String, Object> claims, String[] path) {
    Object value = claims;
    for (String key : path) {
      if (!(value instanceof Map<?, ?> map)) {
        return null;
      }
      value = map.get(key);
    }
    return value;
  }
}

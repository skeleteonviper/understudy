package dev.understudy.config;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** Names who is behind a change, for the audit trail, and tells whether two changes were made by the same person. */
public final class CurrentUser {

  /** Changes Understudy makes by itself: scheduled training and drift demotion. */
  public static final String UNDERSTUDY = "system:understudy";

  /** Claims a person may be known by elsewhere, e.g. as the assignee of a Camunda task. */
  private static final Set<String> IDENTITY_CLAIMS = Set.of("sub", "email", "preferred_username", "upn");

  private CurrentUser() {}

  /**
   * Somebody who made a recorded change.
   *
   * @param name as shown in the audit trail; null when it was not recorded
   * @param id the identity provider's permanent id of the account, which survives a change of name; null without one
   */
  public record Actor(String name, String id) {

    public boolean isCurrentUser() {
      return CurrentUser.is(name) || CurrentUser.is(id);
    }
  }

  public static String name() {
    Authentication authentication = authentication();
    return authentication == null ? UNDERSTUDY : authentication.getName();
  }

  public static Actor actor() {
    return new Actor(name(), claims().get("sub") instanceof String id ? id : null);
  }

  /**
   * Whether this name or id is the signed-in person's. Checks that need a second person must not be passed by writing
   * the same name differently, so case does not count, and neither does which of their identities was recorded.
   */
  public static boolean is(String nameOrId) {
    if (nameOrId == null || nameOrId.isBlank()) {
      return false;
    }
    return Stream.concat(Stream.of(name()), IDENTITY_CLAIMS.stream().map(claims()::get).filter(Objects::nonNull))
        .map(known -> known.toString().strip().toLowerCase(Locale.ROOT))
        .collect(Collectors.toSet())
        .contains(nameOrId.strip().toLowerCase(Locale.ROOT));
  }

  private static Map<String, Object> claims() {
    Authentication authentication = authentication();
    if (authentication instanceof JwtAuthenticationToken token) {
      return token.getTokenAttributes();
    }
    return authentication != null && authentication.getPrincipal() instanceof OidcUser user ? user.getClaims() : Map.of();
  }

  private static Authentication authentication() {
    return SecurityContextHolder.getContext().getAuthentication();
  }
}

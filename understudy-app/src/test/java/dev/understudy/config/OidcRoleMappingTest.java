package dev.understudy.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class OidcRoleMappingTest {

  private static final OidcRoleMapping GROUPS = new OidcRoleMapping(new UnderstudySecurityProperties.Oidc(
      "groups", Set.of("understudy-viewers"), Set.of("understudy-operators"), "preferred_username", Duration.ofHours(8)));

  @Test
  void signedInPersonGetsTheRolesTheirGroupsGrantAndKeepsTheirOtherAuthorities() {
    OidcUser user = GROUPS.user(person(Map.of(
        "preferred_username", "pat",
        "groups", List.of("understudy-operators", "finance"))));

    assertThat(user.getName()).isEqualTo("pat");
    assertThat(names(user.getAuthorities())).containsExactlyInAnyOrder("OIDC_USER", "ROLE_OPERATOR");
  }

  @Test
  void nameFallsBackToTheSubjectWhenTheNameClaimIsMissing() {
    assertThat(GROUPS.user(person(Map.of("groups", List.of()))).getName()).isEqualTo("subject-1");
    assertThat(GROUPS.authentication(jwt(Map.of("groups", "understudy-viewers"))).getName()).isEqualTo("subject-1");
  }

  @Test
  void aSpaceSeparatedStringClaimIsSplit() {
    JwtAuthenticationToken token = GROUPS.authentication(jwt(Map.of("groups", " finance  understudy-viewers ")));

    assertThat(names(token.getAuthorities())).contains("ROLE_VIEWER").doesNotContain("ROLE_OPERATOR");
  }

  @Test
  void bearerTokenKeepsItsScopes() {
    JwtAuthenticationToken token = GROUPS.authentication(jwt(Map.of(
        "scope", "openid understudy", "groups", List.of("understudy-operators"))));

    assertThat(names(token.getAuthorities()))
        .containsExactlyInAnyOrder("SCOPE_openid", "SCOPE_understudy", "ROLE_OPERATOR");
  }

  @Test
  void aClaimNamedLikeAUrlIsReadAsIsBeforeItIsReadAsAPath() {
    OidcRoleMapping namespaced = new OidcRoleMapping(new UnderstudySecurityProperties.Oidc(
        "https://understudy.example.com/roles", Set.of(), Set.of("operator"), "preferred_username", Duration.ofHours(8)));

    JwtAuthenticationToken token = namespaced.authentication(jwt(Map.of(
        "https://understudy.example.com/roles", List.of("operator"))));

    assertThat(names(token.getAuthorities())).contains("ROLE_OPERATOR");
  }

  @Test
  void noMatchingValueGrantsNoRole() {
    JwtAuthenticationToken token = GROUPS.authentication(jwt(Map.of("roles", List.of("understudy-operators"))));

    assertThat(names(token.getAuthorities())).noneMatch(name -> name.startsWith("ROLE_"));
  }

  private static OidcUser person(Map<String, Object> claims) {
    OidcIdToken idToken = OidcIdToken.withTokenValue("id-token")
        .subject("subject-1")
        .issuedAt(Instant.now())
        .expiresAt(Instant.now().plusSeconds(300))
        .claims(all -> all.putAll(claims))
        .build();
    return new DefaultOidcUser(List.of(new SimpleGrantedAuthority("OIDC_USER")), idToken);
  }

  private static Jwt jwt(Map<String, Object> claims) {
    return Jwt.withTokenValue("access-token")
        .header("alg", "RS256")
        .subject("subject-1")
        .claims(all -> all.putAll(claims))
        .build();
  }

  private static Set<String> names(Collection<? extends GrantedAuthority> authorities) {
    return AuthorityUtils.authorityListToSet(authorities);
  }
}

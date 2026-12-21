package dev.understudy.config;

import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.graduation.GraduationService;
import dev.understudy.scorecard.ScorecardService;
import dev.understudy.support.ApiSlice;
import dev.understudy.support.Fixtures;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;

/**
 * Sign-in mode {@code oidc}: people sign in to the dashboard through the provider and keep a session
 * protected by a CSRF token; machine clients send bearer JWTs. Roles come from Keycloak's nested
 * {@code realm_access.roles} claim here.
 */
@SpringJUnitWebConfig(OidcSignInTest.Provider.class)
@TestPropertySource(properties = {
    "understudy.security.mode=oidc",
    "understudy.security.oidc.roles-claim=realm_access.roles",
    "understudy.security.oidc.viewer-values=understudy-viewer,auditor",
    "understudy.security.oidc.operator-values=understudy-operator"})
class OidcSignInTest {

  private static final String TASK_PATH = "/api/tasks/" + TASK;

  /** Bearer tokens the stand-in provider has issued, by token value. */
  private static final Map<String, Jwt> TOKENS = Map.of(
      "operator-token", jwt("operator-token", "ci-pipeline", List.of("understudy-operator")),
      "viewer-token", jwt("viewer-token", "grafana", List.of("auditor")),
      "no-role-token", jwt("no-role-token", "someone", List.of("offline_access")));

  /** What Spring Boot builds from {@code spring.security.oauth2.*}: one client registration and a JWT decoder. */
  @Configuration
  @Import(ApiSlice.class)
  static class Provider {

    @Bean
    ClientRegistrationRepository clientRegistrations() {
      return new InMemoryClientRegistrationRepository(ClientRegistration.withRegistrationId("keycloak")
          .clientId("understudy")
          .clientSecret("secret")
          .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
          .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
          .scope("openid", "profile")
          .authorizationUri("https://login.example.com/realms/camunda/protocol/openid-connect/auth")
          .tokenUri("https://login.example.com/realms/camunda/protocol/openid-connect/token")
          .jwkSetUri("https://login.example.com/realms/camunda/protocol/openid-connect/certs")
          .userNameAttributeName("sub")
          .providerConfigurationMetadata(Map.of("end_session_endpoint", "https://login.example.com/logout"))
          .build());
    }

    @Bean
    JwtDecoder jwtDecoder() {
      return token -> {
        Jwt jwt = TOKENS.get(token);
        if (jwt == null) {
          throw new BadJwtException("Signature invalid");
        }
        return jwt;
      };
    }
  }

  @Autowired private WebApplicationContext context;
  @Autowired private ScorecardService scorecards;
  @Autowired private ClientRegistrationRepository clients;
  @Autowired private ChallengerService challengers;
  @Autowired private GraduationService graduation;
  private MockMvc mvc;

  @BeforeEach
  void mockServices() {
    reset(scorecards, challengers, graduation);
    when(scorecards.all()).thenReturn(List.of());
    when(challengers.train(TASK)).thenReturn(Fixtures.challenger(2, ChallengerStatus.SHADOW));
    mvc = ApiSlice.mockMvc(context);
  }

  // ---- machine clients: bearer JWT -----------------------------------------------------------------

  @Test
  void bearerRolesComeFromTheConfiguredClaim() throws Exception {
    bearer("operator-token", get("/api/me"))
        .andExpect(jsonPath("$.name").value("ci-pipeline"))
        .andExpect(jsonPath("$.roles").value(contains("VIEWER", "OPERATOR")));
    bearer("viewer-token", get("/api/me"))
        .andExpect(jsonPath("$.name").value("grafana"))
        .andExpect(jsonPath("$.roles").value(contains("VIEWER")));
    bearer("no-role-token", get("/api/me"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.roles").value(empty()));
  }

  @Test
  void bearerOperatorChangesStateWithoutCsrfTokenOrSession() throws Exception {
    MvcResult result = bearer("operator-token", post(TASK_PATH + "/challengers"))
        .andExpect(status().isCreated())
        .andReturn();
    assertThat(result.getRequest().getSession(false)).isNull();
  }

  @Test
  void bearerViewerReadsButChangesNothing() throws Exception {
    bearer("viewer-token", get("/api/tasks")).andExpect(status().isOk());
    bearer("viewer-token", post(TASK_PATH + "/challengers"))
        .andExpect(status().isForbidden())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.detail").value(containsString("changes need the OPERATOR role")));
    verifyNoInteractions(challengers);
  }

  @Test
  void anAccountWithoutRoleReadsNothing() throws Exception {
    bearer("no-role-token", get("/api/tasks"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value(containsString("reading needs the VIEWER role")));
    verifyNoInteractions(scorecards);
  }

  @Test
  void invalidOrMissingTokenIsUnauthorizedNotRedirected() throws Exception {
    bearer("forged-token", get("/api/tasks"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, containsString("Bearer")));
    mvc.perform(get("/api/tasks").accept(MediaType.TEXT_HTML))
        .andExpect(status().isUnauthorized());
    verifyNoInteractions(scorecards);
  }

  // ---- people: dashboard session ---------------------------------------------------------------------

  @Test
  void dashboardSendsPeopleToTheProvider() throws Exception {
    mvc.perform(get("/").accept(MediaType.TEXT_HTML))
        .andExpect(status().isFound())
        .andExpect(redirectedUrl("/oauth2/authorization/keycloak"));
  }

  @Test
  void dashboardChangesNeedTheCsrfTokenFromTheCookie() throws Exception {
    Cookie token = mvc.perform(get("/api/me").with(person("OPERATOR")))
        .andExpect(status().isOk())
        .andReturn().getResponse().getCookie("XSRF-TOKEN");
    assertThat(token).isNotNull();
    assertThat(token.isHttpOnly()).as("the dashboard script reads it").isFalse();

    mvc.perform(post(TASK_PATH + "/challengers").with(person("OPERATOR")))
        .andExpect(status().isForbidden())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.detail").value(containsString("CSRF token is missing or invalid")));
    mvc.perform(post(TASK_PATH + "/challengers").with(person("OPERATOR"))
            .cookie(token).header("X-XSRF-TOKEN", "not-" + token.getValue()))
        .andExpect(status().isForbidden());
    verifyNoInteractions(challengers);

    mvc.perform(post(TASK_PATH + "/challengers").with(person("OPERATOR"))
            .cookie(token).header("X-XSRF-TOKEN", token.getValue()))
        .andExpect(status().isCreated());
  }

  @Test
  void signingOutEndsTheSessionHereAndAtTheProvider() throws Exception {
    Cookie token = mvc.perform(get("/api/me").with(person("VIEWER"))).andReturn().getResponse().getCookie("XSRF-TOKEN");
    MockHttpSession session = new MockHttpSession();

    mvc.perform(post("/logout").session(session).cookie(token).header("X-XSRF-TOKEN", token.getValue())
            .with(person("VIEWER").clientRegistration(clients.findByRegistrationId("keycloak"))))
        .andExpect(status().isNoContent())
        .andExpect(header().string(HttpHeaders.LOCATION, startsWith("https://login.example.com/logout?id_token_hint=")));
    assertThat(session.isInvalid()).isTrue();
    mvc.perform(get("/signed-out.html")).andExpect(status().isOk());
  }

  @Test
  void anOldSessionEndsHoweverActiveItIs() throws Exception {
    mvc.perform(get("/api/me").session(sessionOf(Duration.ofHours(7))).with(person("VIEWER"))).andExpect(status().isOk());

    MockHttpSession old = sessionOf(Duration.ofHours(9));
    mvc.perform(get("/api/me").session(old));
    assertThat(old.isInvalid()).isTrue();
  }

  private static MockHttpSession sessionOf(Duration age) {
    return new MockHttpSession() {
      @Override
      public long getCreationTime() {
        return Instant.now().minus(age).toEpochMilli();
      }
    };
  }

  @Test
  void signedInViewerCannotChangeStateEvenWithCsrfToken() throws Exception {
    Cookie token = mvc.perform(get("/api/me").with(person("VIEWER")))
        .andExpect(jsonPath("$.roles").value(contains("VIEWER")))
        .andReturn().getResponse().getCookie("XSRF-TOKEN");

    mvc.perform(post(TASK_PATH + "/challengers").with(person("VIEWER"))
            .cookie(token).header("X-XSRF-TOKEN", token.getValue()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value(containsString("changes need the OPERATOR role")));
    verifyNoInteractions(challengers);
  }

  @Test
  void contentSecurityPolicyAndCrossSiteRefusalStay() throws Exception {
    bearer("operator-token", post(TASK_PATH + "/challengers").header("Sec-Fetch-Site", "cross-site"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value("Changes started by another site are refused."));
    mvc.perform(get("/index.html").with(person("VIEWER")))
        .andExpect(status().isOk())
        .andExpect(header().string("Content-Security-Policy", containsString("default-src 'self'")));
  }

  @Test
  void healthStaysPublic() throws Exception {
    // No Actuator in this slice: 404 rather than 401 or a redirect means security let the probe through.
    mvc.perform(get("/actuator/health")).andExpect(status().isNotFound());
  }

  /** A person signed in through the provider, with the role {@link OidcRoleMapping} would have granted. */
  private static OidcLoginRequestPostProcessor person(String role) {
    return oidcLogin()
        .idToken(token -> token.claim("preferred_username", "pat"))
        .authorities(new SimpleGrantedAuthority("ROLE_" + role));
  }

  private ResultActions bearer(String token, MockHttpServletRequestBuilder request) throws Exception {
    return mvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
  }

  private static Jwt jwt(String value, String userName, List<String> realmRoles) {
    return Jwt.withTokenValue(value)
        .header("alg", "RS256")
        .subject("subject-of-" + userName)
        .claim("preferred_username", userName)
        .claim("realm_access", Map.of("roles", realmRoles))
        .issuedAt(Instant.now())
        .expiresAt(Instant.now().plusSeconds(300))
        .build();
  }
}

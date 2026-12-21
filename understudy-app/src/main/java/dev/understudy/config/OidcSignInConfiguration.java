package dev.understudy.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.security.config.annotation.web.configurers.CsrfConfigurer;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.authentication.logout.LogoutSuccessHandler;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Enterprise sign-in ({@code understudy.security.mode=oidc}) through an OpenID Connect provider such
 * as Keycloak, Microsoft Entra ID or Okta, configured with the standard Spring Boot properties:
 *
 * <ul>
 *   <li>People open the dashboard and are sent to the provider ({@code oauth2Login}, client
 *       registration under {@code spring.security.oauth2.client.*}). Their sign-in is kept in a
 *       session cookie, so CSRF protection is on: the dashboard echoes the {@code XSRF-TOKEN} cookie
 *       in the {@code X-XSRF-TOKEN} header of every change.
 *   <li>Machine clients and CI call the API with a bearer JWT from the same provider
 *       ({@code oauth2ResourceServer}, {@code spring.security.oauth2.resourceserver.jwt.*}). Such
 *       requests stay stateless and need no CSRF token: a browser never adds a bearer token on its own.
 * </ul>
 *
 * Roles come from a configurable claim ({@link OidcRoleMapping}). They are read when a person signs in, so a session ends
 * after {@code understudy.security.oidc.session-max-age} at the latest, or when the person signs out ({@code POST /logout}).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "understudy.security.mode", havingValue = "oidc")
class OidcSignInConfiguration {

  private static final Logger log = LoggerFactory.getLogger(OidcSignInConfiguration.class);

  @Bean
  SignIn oidcSignIn(
      UnderstudySecurityProperties properties, ClientRegistrationRepository clients, Environment environment) {
    if (Binder.get(environment).bind("spring.security.oauth2.resourceserver.jwt.audiences", Bindable.listOf(String.class))
        .orElse(List.of()).isEmpty()) {
      log.warn("spring.security.oauth2.resourceserver.jwt.audiences is not set: the API accepts tokens the provider issued"
          + " for ANY application. Set it to the audience of Understudy's own tokens.");
    }
    OidcRoleMapping roles = new OidcRoleMapping(properties.oidc());
    OidcUserService provider = new OidcUserService();
    PathPatternRequestMatcher.Builder paths = PathPatternRequestMatcher.withDefaults();
    return http -> http
        .oauth2Login(login -> login
            .userInfoEndpoint(userInfo -> userInfo.oidcUserService(request -> roles.user(provider.loadUser(request)))))
        .oauth2ResourceServer(server -> server.jwt(jwt -> jwt.jwtAuthenticationConverter(roles::authentication)))
        // Scripts and API clients get a 401 they can act on, not a redirect to the provider's login page.
        .exceptionHandling(exceptions -> exceptions.defaultAuthenticationEntryPointFor(
            new BearerTokenAuthenticationEntryPoint(),
            new OrRequestMatcher(paths.matcher("/api/**"), paths.matcher("/actuator/**"))))
        .addFilterBefore(new SessionAgeLimit(properties.oidc().sessionMaxAge()), SecurityContextHolderFilter.class)
        .logout(logout -> logout.logoutSuccessHandler(signedOut(clients)))
        .csrf(CsrfConfigurer::spa);
  }

  /**
   * Ends the provider's session too, where it supports that. The dashboard signs out with a script, which cannot follow
   * a redirect to another site, so it is told in the {@code Location} header where to go next.
   */
  private static LogoutSuccessHandler signedOut(ClientRegistrationRepository clients) {
    OidcClientInitiatedLogoutSuccessHandler handler = new OidcClientInitiatedLogoutSuccessHandler(clients);
    handler.setDefaultTargetUrl("/signed-out.html");
    handler.setRedirectStrategy((request, response, url) -> {
      response.setStatus(HttpServletResponse.SC_NO_CONTENT);
      response.setHeader(HttpHeaders.LOCATION, url);
    });
    return handler;
  }

  /** Ends sessions that are too old, whether or not they are in use. */
  private static final class SessionAgeLimit extends OncePerRequestFilter {

    private final Duration maxAge;

    SessionAgeLimit(Duration maxAge) {
      this.maxAge = maxAge;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
      HttpSession session = request.getSession(false);
      if (session != null && Instant.ofEpochMilli(session.getCreationTime()).plus(maxAge).isBefore(Instant.now())) {
        session.invalidate();
      }
      chain.doFilter(request, response);
    }
  }
}

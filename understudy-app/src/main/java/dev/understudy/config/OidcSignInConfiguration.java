package dev.understudy.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.configurers.CsrfConfigurer;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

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
 * Roles come from a configurable claim ({@link OidcRoleMapping}).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "understudy.security.mode", havingValue = "oidc")
class OidcSignInConfiguration {

  @Bean
  SignIn oidcSignIn(UnderstudySecurityProperties properties) {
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
        .csrf(CsrfConfigurer::spa);
  }
}

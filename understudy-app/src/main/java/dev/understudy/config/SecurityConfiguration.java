package dev.understudy.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Protects Understudy's API, which can graduate, deploy and demote decisions in production.
 *
 * <p>Authorization is the same in every sign-in mode: reading ({@code GET}) the API or Actuator needs
 * {@link Role#VIEWER}, every other request to them changes state and needs {@link Role#OPERATOR}.
 * Only health probes are public. How people sign in depends on {@code understudy.security.mode}:
 * {@link BasicSignInConfiguration stateless HTTP Basic} (default) or {@link OidcSignInConfiguration
 * OpenID Connect with bearer JWTs}. A refused request is answered with the API's problem detail.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(UnderstudySecurityProperties.class)
@Import({BasicSignInConfiguration.class, OidcSignInConfiguration.class})
public class SecurityConfiguration {

  private static final Logger log = LoggerFactory.getLogger(SecurityConfiguration.class);

  /** Only same-origin scripts and styles: the dashboard needs no CDN, inline code or framing. */
  private static final String CONTENT_SECURITY_POLICY =
      "default-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'";

  private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

  private static final String VIEWER = Role.VIEWER.name();
  private static final String OPERATOR = Role.OPERATOR.name();

  /**
   * A state-changing request that a browser reports as started by another site, with Fetch Metadata or, where the
   * browser sends none (over plain HTTP, or an old one), with the {@code Origin} header. Clients other than browsers
   * send neither and are not affected.
   */
  private static final RequestMatcher CROSS_SITE_CHANGE = request -> {
    if (SAFE_METHODS.contains(request.getMethod())) {
      return false;
    }
    String site = request.getHeader("Sec-Fetch-Site");
    String origin = request.getHeader("Origin");
    return site != null ? !"same-origin".equals(site) && !"none".equals(site)
        : origin != null && !isOwn(origin, request);
  };

  /** Whether the origin is the host the browser asked, which a proxy may have moved to {@code X-Forwarded-Host}. */
  private static boolean isOwn(String origin, HttpServletRequest request) {
    String host = withoutDefaultPort(origin.replaceFirst("^https?://", ""));
    Stream<String> forwarded = Collections.list(request.getHeaders("X-Forwarded-Host")).stream()
        .flatMap(hosts -> Arrays.stream(hosts.split(",")));
    return Stream.concat(Stream.ofNullable(request.getHeader("Host")), forwarded)
        .anyMatch(own -> withoutDefaultPort(own.trim()).equalsIgnoreCase(host));
  }

  private static String withoutDefaultPort(String host) {
    return host.replaceFirst(":(80|443)$", "");
  }

  /** The mode is read first, so a mistyped mode fails startup with a binding error that names it. */
  @Bean
  SecurityFilterChain securityFilterChain(
      UnderstudySecurityProperties properties,
      HttpSecurity http,
      SignIn signIn,
      @Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) throws Exception {
    log.info("Sign-in mode: {}", properties.mode());
    http
        .authorizeHttpRequests(requests -> requests
            .requestMatchers(CROSS_SITE_CHANGE).denyAll()
            .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
            .requestMatchers("/error", "/signed-out.html").permitAll()
            // Any signed-in account may ask who it is, so the dashboard can explain a missing role.
            .requestMatchers(HttpMethod.GET, "/api/me").authenticated()
            // Generic on purpose: new endpoints are covered by their method, without touching this list.
            .requestMatchers(HttpMethod.GET, "/api/**", "/actuator/**").hasRole(VIEWER)
            .requestMatchers("/api/**", "/actuator/**").hasRole(OPERATOR)
            // The dashboard's own files contain no data; signing in for them starts the browser's login.
            .anyRequest().authenticated())
        .exceptionHandling(exceptions -> exceptions.accessDeniedHandler(problemDetail(exceptionResolver)))
        .headers(headers -> headers.contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY)));
    signIn.configure(http);
    return http.build();
  }

  /** An operator may do everything a viewer may; authorization and {@code /api/me} both apply it. */
  @Bean
  static RoleHierarchy roleHierarchy() {
    return RoleHierarchyImpl.withDefaultRolePrefix().role(OPERATOR).implies(VIEWER).build();
  }

  /**
   * Answers a refused request like every other API error: the API's exception handler writes the
   * problem detail, with a reason a person can act on.
   */
  private static AccessDeniedHandler problemDetail(HandlerExceptionResolver exceptionResolver) {
    return (request, response, denied) -> {
      AccessDeniedException explained = new AccessDeniedException(reason(request, denied), denied);
      if (exceptionResolver.resolveException(request, response, null, explained) == null) {
        response.sendError(HttpServletResponse.SC_FORBIDDEN);
      }
    };
  }

  private static String reason(HttpServletRequest request, AccessDeniedException denied) {
    if (denied instanceof CsrfException) {
      return "The request's CSRF token is missing or invalid. Reload the dashboard and try again.";
    }
    if (CROSS_SITE_CHANGE.matches(request)) {
      return "Changes started by another site are refused.";
    }
    return "Your role does not allow this request: reading needs the VIEWER role, changes need the OPERATOR role.";
  }
}

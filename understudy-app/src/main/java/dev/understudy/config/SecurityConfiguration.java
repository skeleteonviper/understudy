package dev.understudy.config;

import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Protects Understudy's API, which can graduate, deploy and demote decisions in production.
 *
 * <p>The API is stateless HTTP Basic: every request carries its credentials (from
 * {@code spring.security.user.*}), no session or cookie is ever created, and the browser's own login
 * prompt covers the dashboard. The dashboard's static files and the health probe stay public; they
 * contain no data.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfiguration {

  /** Only same-origin scripts and styles: the dashboard needs no CDN, inline code or framing. */
  private static final String CONTENT_SECURITY_POLICY =
      "default-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'";

  private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

  /**
   * A state-changing request that a browser reports (Fetch Metadata) as started by another site.
   * Clients other than browsers send no {@code Sec-Fetch-Site} header and are not affected.
   */
  private static final RequestMatcher CROSS_SITE_CHANGE = request -> {
    String site = request.getHeader("Sec-Fetch-Site");
    return !SAFE_METHODS.contains(request.getMethod())
        && site != null && !"same-origin".equals(site) && !"none".equals(site);
  };

  @Bean
  SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
    return http
        .authorizeHttpRequests(requests -> requests
            .requestMatchers(CROSS_SITE_CHANGE).denyAll()
            // Only health probes are public. The dashboard page needs a login too, so opening it shows the
            // browser's own sign-in prompt and its API calls reuse those credentials: browsers do not
            // reliably prompt when only a script's request gets the 401.
            .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
            .requestMatchers("/error").permitAll()
            .anyRequest().authenticated())
        .httpBasic(Customizer.withDefaults())
        .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        // CSRF tokens protect sessions: this API is stateless Basic auth, creates no session and sets no
        // cookie, so there is no token to bind to. The one credential a browser re-sends on its own, its
        // cached Basic login, is covered by refusing cross-site state changes (CROSS_SITE_CHANGE) above.
        .csrf(AbstractHttpConfigurer::disable)
        .headers(headers -> headers.contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY)))
        .build();
  }
}

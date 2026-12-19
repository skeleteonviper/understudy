package dev.understudy.config;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.autoconfigure.SecurityProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;

/**
 * The default sign-in mode, zero-config for local trials: stateless HTTP Basic. Every request carries
 * its credentials, no session or cookie is ever created, and the browser's own login prompt covers the
 * dashboard.
 *
 * <p>The user from {@code spring.security.user.*} ({@code UNDERSTUDY_USER} / {@code UNDERSTUDY_PASSWORD})
 * is an operator; {@code understudy.security.users} adds more users with their roles. Passwords are
 * checked by Spring Security's default {@code DelegatingPasswordEncoder}, so they carry their algorithm
 * id, e.g. {@code {bcrypt}...}.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "understudy.security.mode", havingValue = "basic", matchIfMissing = true)
@EnableConfigurationProperties(SecurityProperties.class)
class BasicSignInConfiguration {

  /** A password that names its encoding, e.g. {@code {bcrypt}$2a$10$...} or {@code {noop}secret}. */
  private static final Pattern ENCODED = Pattern.compile("^\\{[^}]+}.+$");

  @Bean
  SignIn basicSignIn() {
    return http -> http
        .httpBasic(Customizer.withDefaults())
        .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        // CSRF tokens protect sessions: this mode creates no session and sets no cookie, so there is no
        // token to bind to. The one credential a browser re-sends on its own, its cached Basic login, is
        // covered by refusing cross-site state changes (SecurityConfiguration).
        .csrf(AbstractHttpConfigurer::disable);
  }

  @Bean
  UserDetailsService users(SecurityProperties boot, UnderstudySecurityProperties understudy) {
    List<UserDetails> users = new ArrayList<>();
    users.add(User.withUsername(boot.getUser().getName())
        .password(encodedOrPlain(boot.getUser().getPassword()))
        .roles(Role.OPERATOR.name())
        .build());
    for (UnderstudySecurityProperties.User user : understudy.users()) {
      if (!ENCODED.matcher(user.password()).matches()) {
        // The message must not repeat the password.
        throw new IllegalStateException("The password of Understudy user '" + user.name()
            + "' (understudy.security.users) must start with its encoding id, e.g. {bcrypt}$2a$... or {noop}...");
      }
      users.add(User.withUsername(user.name())
          .password(user.password())
          .roles(user.roles().stream().map(Role::name).toArray(String[]::new))
          .build());
    }
    Set<String> names = new HashSet<>();
    for (UserDetails user : users) {
      if (!names.add(user.getUsername())) {
        throw new IllegalStateException("Understudy user '" + user.getUsername() + "' is configured twice;"
            + " spring.security.user and each entry of understudy.security.users need their own name");
      }
    }
    return new InMemoryUserDetailsManager(users);
  }

  /**
   * As Spring Boot treats {@code spring.security.user.password}: a value without an encoding id is the
   * plain password, so {@code UNDERSTUDY_PASSWORD} keeps working as it always has.
   */
  private static String encodedOrPlain(String password) {
    return ENCODED.matcher(password).matches() ? password : "{noop}" + password;
  }
}

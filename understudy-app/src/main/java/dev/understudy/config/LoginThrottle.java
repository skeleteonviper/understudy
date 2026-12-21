package dev.understudy.config;

import dev.understudy.domain.BusyException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.www.BasicAuthenticationConverter;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Slows down guessing of HTTP Basic passwords: after {@value #MAX_FAILURES} wrong ones in a row for a user from one
 * address, further attempts for that user from there are refused for a minute, even with the right password. It counts
 * per replica and in memory only. It is no replacement for the limits of an identity provider or a proxy.
 */
final class LoginThrottle extends OncePerRequestFilter {

  static final int MAX_FAILURES = 10;
  static final Duration PAUSE = Duration.ofMinutes(1);
  private static final int MAX_TRACKED = 10_000;
  private static final int MAX_NAME_LENGTH = 100;

  private static final Logger log = LoggerFactory.getLogger(LoginThrottle.class);

  /** @param user in lower case, because accounts are found whatever the case and each spelling would get its own tries */
  private record Login(String address, String user) {}

  private record Failures(int count, Instant last) {}

  private final HandlerExceptionResolver exceptionResolver;
  private final Clock clock;
  private final BasicAuthenticationConverter credentials = new BasicAuthenticationConverter();

  /** Bounded: the login that has been quiet for longest is forgotten first. */
  private final Map<Login, Failures> failures = new LinkedHashMap<>() {
    @Override
    protected boolean removeEldestEntry(Map.Entry<Login, Failures> eldest) {
      return size() > MAX_TRACKED;
    }
  };

  LoginThrottle(HandlerExceptionResolver exceptionResolver, Clock clock) {
    this.exceptionResolver = exceptionResolver;
    this.clock = clock;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Optional<Login> login = login(request);
    if (login.isPresent() && isPaused(login.get())) {
      exceptionResolver.resolveException(request, response, null,
          new BusyException("Too many wrong passwords; try again in a minute"));
      return;
    }
    chain.doFilter(request, response);
    login.ifPresent(tried -> record(tried, response.getStatus() == HttpServletResponse.SC_UNAUTHORIZED));
  }

  private Optional<Login> login(HttpServletRequest request) {
    try {
      return Optional.ofNullable(credentials.convert(request)).map(token -> new Login(request.getRemoteAddr(),
          token.getName().substring(0, Math.min(token.getName().length(), MAX_NAME_LENGTH)).toLowerCase(Locale.ROOT)));
    } catch (AuthenticationException malformed) {
      return Optional.empty(); // refused by the authentication filter
    }
  }

  private boolean isPaused(Login login) {
    synchronized (failures) {
      Failures failed = failures.get(login);
      return failed != null && failed.count() >= MAX_FAILURES && clock.instant().isBefore(failed.last().plus(PAUSE));
    }
  }

  private void record(Login login, boolean failed) {
    synchronized (failures) {
      Failures before = failures.remove(login);
      if (!failed) {
        return;
      }
      Instant now = clock.instant();
      boolean again = before != null && now.isBefore(before.last().plus(PAUSE));
      Failures counted = new Failures(again ? before.count() + 1 : 1, now);
      failures.put(login, counted);
      if (counted.count() == MAX_FAILURES) {
        log.warn("{} wrong passwords in a row for one user from {}; pausing that login", MAX_FAILURES, login.address());
      }
    }
  }
}

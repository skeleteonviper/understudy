package dev.understudy.bank;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The API has no login and trusts this machine. A browser on it would also pass on calls of any website that is open, so
 * calls that a browser marks as coming from a web page are refused; curl and services send no such header.
 */
@Component
class OwnPagesOnly extends OncePerRequestFilter {

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (request.getHeader("Origin") != null && !"GET".equals(request.getMethod())) {
      response.sendError(HttpServletResponse.SC_FORBIDDEN, "Calls from web pages are not accepted");
      return;
    }
    chain.doFilter(request, response);
  }
}

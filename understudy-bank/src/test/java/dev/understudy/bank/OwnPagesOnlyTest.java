package dev.understudy.bank;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class OwnPagesOnlyTest {

  @Test
  void refusesCallsFromWebPagesAndTakesAllOthers() throws Exception {
    assertThat(status("https://evil.example")).isEqualTo(403);
    assertThat(status(null)).isEqualTo(200);
  }

  private static int status(String origin) throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/branch/batches");
    if (origin != null) {
      request.addHeader("Origin", origin);
    }
    MockHttpServletResponse response = new MockHttpServletResponse();
    new OwnPagesOnly().doFilter(request, response, new MockFilterChain());
    return response.getStatus();
  }
}

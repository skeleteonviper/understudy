package dev.understudy.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import dev.understudy.support.ApiSlice;
import java.net.InetAddress;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.server.ConfigurableWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;

/** A sign-in misconfiguration stops Understudy from starting, with a message that says what to fix. */
class SignInStartupTest {

  private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
      .withUserConfiguration(ApiSlice.class)
      .withPropertyValues("spring.security.user.name=understudy", "spring.security.user.password=secret");

  @Test
  void passwordsWithoutEncodingIdAreRefusedWithoutBeingRepeated() {
    runner.withPropertyValues(
            "understudy.security.users[0].name=vera",
            "understudy.security.users[0].password=plain-and-secret",
            "understudy.security.users[0].roles=VIEWER")
        .run(context -> {
          assertThat(context).hasFailed();
          assertThat(context.getStartupFailure()).rootCause()
              .hasMessageContaining("'vera'")
              .hasMessageContaining("{bcrypt}")
              .hasMessageNotContaining("plain-and-secret");
        });
  }

  @Test
  void userNamesMustBeUnique() {
    runner.withPropertyValues(
            "understudy.security.users[0].name=understudy",
            "understudy.security.users[0].password={noop}other",
            "understudy.security.users[0].roles=VIEWER")
        .run(context -> assertThat(context.getStartupFailure()).rootCause()
            .hasMessageContaining("'understudy' is configured twice"));
  }

  @Test
  void theDefaultPasswordOnlyServesThisMachine() {
    WebApplicationContextRunner trial = runner.withPropertyValues("spring.security.user.password=understudy");
    trial.run(context -> assertThat(address(context)).isEqualTo(InetAddress.getLoopbackAddress()));
    trial.withPropertyValues("server.address=127.0.0.1").run(context -> assertThat(context).hasNotFailed());
    for (String open : List.of("server.address=0.0.0.0", "management.server.port=8091")) {
      trial.withPropertyValues(open).run(context -> assertThat(context.getStartupFailure()).rootCause()
          .hasMessageContaining("Set UNDERSTUDY_PASSWORD"));
      trial.withPropertyValues(open, "understudy.security.allow-default-password=true")
          .run(context -> assertThat(address(context)).isNull());
    }
    runner.withPropertyValues("spring.security.user.password=a-real-one", "server.address=0.0.0.0")
        .run(context -> assertThat(address(context)).isNull());
  }

  /** What the configuration binds the web server to; null for the address set elsewhere, or all. */
  private static InetAddress address(AssertableWebApplicationContext context) {
    AtomicReference<InetAddress> address = new AtomicReference<>();
    ConfigurableWebServerFactory server = mock(ConfigurableWebServerFactory.class);
    doAnswer(call -> {
      address.set(call.getArgument(0));
      return null;
    }).when(server).setAddress(any());
    context.getBean("defaultPasswordStaysLocal", WebServerFactoryCustomizer.class).customize(server);
    return address.get();
  }

  @Test
  void usersNeedARole() {
    runner.withPropertyValues(
            "understudy.security.users[0].name=vera",
            "understudy.security.users[0].password={noop}vera-secret")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void anUnknownModeFailsStartup() {
    runner.withPropertyValues("understudy.security.mode=odic")
        .run(context -> assertThat(context.getStartupFailure())
            .hasStackTraceContaining("understudy.security.mode"));
  }
}

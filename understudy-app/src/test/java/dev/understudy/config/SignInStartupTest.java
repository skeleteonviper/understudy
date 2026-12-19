package dev.understudy.config;

import static org.assertj.core.api.Assertions.assertThat;

import dev.understudy.support.ApiSlice;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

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

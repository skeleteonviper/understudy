package dev.understudy.support;

import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

import dev.understudy.api.ApiExceptionHandler;
import dev.understudy.api.CurrentUserController;
import dev.understudy.api.TaskController;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.config.SecurityConfiguration;
import dev.understudy.graduation.GraduationService;
import dev.understudy.graduation.PullRequestService;
import dev.understudy.metrics.UnderstudyMetrics;
import dev.understudy.scorecard.ScorecardService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * The API as a client sees it: the real controllers, error mapping and security filter chain (in the
 * sign-in mode the test's properties choose), with the services behind them mocked.
 */
@Configuration
@EnableWebMvc
@EnableWebSecurity
@Import({TaskController.class, CurrentUserController.class, ApiExceptionHandler.class, SecurityConfiguration.class})
public class ApiSlice implements WebMvcConfigurer {

  @Bean
  ScorecardService scorecardService() {
    return mock(ScorecardService.class);
  }

  @Bean
  ChallengerService challengerService() {
    return mock(ChallengerService.class);
  }

  @Bean
  PullRequestService pullRequestService() {
    return mock(PullRequestService.class);
  }

  @Bean
  GraduationService graduationService() {
    return mock(GraduationService.class);
  }

  @Bean
  MeterRegistry meterRegistry() {
    return new SimpleMeterRegistry();
  }

  @Bean
  UnderstudyMetrics metrics(MeterRegistry registry) {
    return Fixtures.metrics(registry);
  }

  /** The dashboard, served as Spring Boot serves {@code classpath:/static/}. */
  @Override
  public void addResourceHandlers(ResourceHandlerRegistry registry) {
    registry.addResourceHandler("/**").addResourceLocations("classpath:/static/");
  }

  /** MockMvc behind the security filter chain, accepting spring-security-test sign-ins such as {@code oidcLogin()}. */
  public static MockMvc mockMvc(WebApplicationContext context) {
    return MockMvcBuilders.webAppContextSetup(context)
        .apply(springSecurity())
        .build();
  }
}

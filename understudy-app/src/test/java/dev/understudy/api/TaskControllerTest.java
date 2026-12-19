package dev.understudy.api;

import static dev.understudy.support.Fixtures.TASK;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.understudy.challenger.AgreementStats;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.challenger.Readiness;
import dev.understudy.config.SecurityConfiguration;
import dev.understudy.domain.ConflictException;
import dev.understudy.domain.NotFoundException;
import dev.understudy.graduation.GraduationProposal;
import dev.understudy.graduation.GraduationService;
import dev.understudy.graduation.GraduationService.DeployedResource;
import dev.understudy.graduation.GraduationService.Deployment;
import dev.understudy.graduation.GraduationService.Download;
import dev.understudy.metrics.UnderstudyMetrics;
import dev.understudy.scorecard.ScorecardService;
import dev.understudy.scorecard.TaskScorecard;
import dev.understudy.scorecard.TaskScorecard.Agreement;
import dev.understudy.scorecard.TaskScorecard.ChallengerView;
import dev.understudy.scorecard.TaskScorecard.Routing;
import dev.understudy.scorecard.TaskScorecard.Stage;
import dev.understudy.scorecard.TaskScorecard.Volume;
import dev.understudy.support.Fixtures;
import io.camunda.client.api.command.ClientException;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.Filter;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * The API as a client sees it: the real controller, error mapping and security filter chain, with
 * the services behind them mocked.
 */
@SpringJUnitWebConfig(TaskControllerTest.WebSlice.class)
class TaskControllerTest {

  private static final String CREDENTIALS =
      "Basic " + Base64.getEncoder().encodeToString("understudy:secret".getBytes(UTF_8));
  private static final String TASK_PATH = "/api/tasks/" + TASK;

  @Configuration
  @EnableWebMvc
  @EnableWebSecurity
  @Import({TaskController.class, ApiExceptionHandler.class, SecurityConfiguration.class})
  static class WebSlice implements WebMvcConfigurer {

    @Bean
    ScorecardService scorecardService() {
      return mock(ScorecardService.class);
    }

    @Bean
    ChallengerService challengerService() {
      return mock(ChallengerService.class);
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

    @Bean
    UserDetailsService users() {
      return new InMemoryUserDetailsManager(User.withUsername("understudy").password("{noop}secret").build());
    }

    /** The dashboard, served as Spring Boot serves {@code classpath:/static/}. */
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
      registry.addResourceHandler("/**").addResourceLocations("classpath:/static/");
    }
  }

  @Autowired private WebApplicationContext context;
  @Autowired private ScorecardService scorecards;
  @Autowired private ChallengerService challengers;
  @Autowired private GraduationService graduation;
  @Autowired private MeterRegistry registry;
  private MockMvc mvc;

  @BeforeEach
  void mockMvc() {
    reset(scorecards, challengers, graduation);
    registry.clear();
    mvc = MockMvcBuilders.webAppContextSetup(context)
        .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
        .build();
  }

  // ---- security --------------------------------------------------------------------------------

  @Test
  void apiNeedsCredentials() throws Exception {
    mvc.perform(get("/api/tasks"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, containsString("Basic")));
    mvc.perform(get("/api/tasks").header(HttpHeaders.AUTHORIZATION,
            "Basic " + Base64.getEncoder().encodeToString("understudy:wrong".getBytes(UTF_8))))
        .andExpect(status().isUnauthorized());
    verifyNoInteractions(scorecards);
  }

  @Test
  void apiAnswersWithCredentialsAndCreatesNoSession() throws Exception {
    when(scorecards.all()).thenReturn(List.of(shadowScorecard()));

    authorized(get("/api/tasks"))
        .andExpect(status().isOk())
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
        .andExpect(jsonPath("$[0].task.processId").value(TASK.processId()))
        .andExpect(jsonPath("$[0].task.elementId").value(TASK.elementId()))
        .andExpect(jsonPath("$[0].stage").value("SHADOW"))
        .andExpect(jsonPath("$[0].live.confidentAgreement").value(0.9))
        .andExpect(jsonPath("$[0].readiness.blockers[0]").value("needs 2 more confident shadow decisions (8 of 10)"))
        .andExpect(jsonPath("$[0].nextStep").value("In shadow: needs 2 more confident shadow decisions (8 of 10)"));
  }

  @Test
  void dashboardAsksTheBrowserToSignIn() throws Exception {
    for (String file : List.of("/", "/index.html", "/app.js", "/app.css")) {
      mvc.perform(get(file))
          .andExpect(status().isUnauthorized())
          .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, containsString("Basic")));
    }
  }

  @Test
  void dashboardOnlyRunsItsOwnScripts() throws Exception {
    authorized(get("/index.html"))
        .andExpect(status().isOk())
        .andExpect(content().string(containsString("app.js")))
        .andExpect(header().string("Content-Security-Policy", containsString("default-src 'self'")));
    authorized(get("/app.js")).andExpect(status().isOk());
    authorized(get("/app.css")).andExpect(status().isOk());
  }

  @Test
  void healthProbeNeedsNoCredentialsButOtherEndpointsDo() throws Exception {
    mvc.perform(get("/actuator/health")).andExpect(status().is(not(401)));
    mvc.perform(get("/actuator/info")).andExpect(status().isUnauthorized());
    mvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
    mvc.perform(get("/actuator/metrics")).andExpect(status().isUnauthorized());
  }

  @Test
  void refusesStateChangesStartedByAnotherSite() throws Exception {
    authorized(post(TASK_PATH + "/challengers").header("Sec-Fetch-Site", "cross-site"))
        .andExpect(status().isForbidden());
    verifyNoInteractions(challengers);

    when(challengers.train(TASK)).thenReturn(Fixtures.challenger(2, ChallengerStatus.SHADOW));
    authorized(post(TASK_PATH + "/challengers").header("Sec-Fetch-Site", "same-origin"))
        .andExpect(status().isCreated());
  }

  // ---- endpoints -------------------------------------------------------------------------------

  @Test
  void trainingAnswersWithTheNewChallenger() throws Exception {
    when(challengers.train(TASK)).thenReturn(Fixtures.challenger(2, ChallengerStatus.SHADOW));

    authorized(post(TASK_PATH + "/challengers"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.version").value(2))
        .andExpect(jsonPath("$.status").value("SHADOW"))
        .andExpect(jsonPath("$.rules").value(2))
        .andExpect(jsonPath("$.features[0]").value("claimAmount"))
        .andExpect(jsonPath("$.backtest.testSize").value(10));
  }

  @Test
  void graduationAnswersWithTheProposal() throws Exception {
    when(graduation.propose(TASK)).thenReturn(GraduationProposal.of(Fixtures.challenger(1, ChallengerStatus.GRADUATED)));

    authorized(post(TASK_PATH + "/graduation"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.directory").value(TASK.slug() + "/v1"))
        .andExpect(jsonPath("$.decisionFile").value("understudy_" + TASK.slug() + ".dmn"))
        .andExpect(jsonPath("$.processFile").value("claim-triage.bpmn"))
        .andExpect(jsonPath("$.reportFile").value("GRADUATION.md"));
  }

  @Test
  void downloadsAreAttachments() throws Exception {
    when(graduation.decision(TASK)).thenReturn(new Download("decision-v1.dmn", "<definitions/>".getBytes(UTF_8)));
    when(graduation.archive(TASK)).thenReturn(new Download("proposal-v1.zip", new byte[] {80, 75}));

    authorized(get(TASK_PATH + "/challenger.dmn"))
        .andExpect(status().isOk())
        .andExpect(content().contentType(MediaType.APPLICATION_XML))
        .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"decision-v1.dmn\""))
        .andExpect(content().string("<definitions/>"));
    authorized(get(TASK_PATH + "/graduation.zip"))
        .andExpect(status().isOk())
        .andExpect(content().contentType("application/zip"))
        .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"proposal-v1.zip\""));
  }

  @Test
  void deploymentAnswersWithTheDeployedResources() throws Exception {
    when(graduation.deploy(TASK)).thenReturn(new Deployment(42, List.of(
        new DeployedResource("decision", "understudy_x", 1, 7), new DeployedResource("process", "claim-triage", 3, 9))));

    authorized(post(TASK_PATH + "/graduation/deployment"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.deploymentKey").value(42))
        .andExpect(jsonPath("$.resources[1].id").value("claim-triage"))
        .andExpect(jsonPath("$.resources[1].version").value(3));
    assertThat(registry.get("understudy.deployments").counter().count()).isEqualTo(1);
  }

  @Test
  void demotionStoresTheTrimmedReason() throws Exception {
    when(challengers.demote(TASK, "wrong on glass claims")).thenReturn(Fixtures.challenger(1, ChallengerStatus.DEMOTED));

    authorized(post(TASK_PATH + "/demotion").contentType(MediaType.APPLICATION_JSON)
            .content("{\"reason\": \"  wrong on glass claims \"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("DEMOTED"));
    verify(challengers).demote(TASK, "wrong on glass claims");
    assertThat(registry.get("understudy.demotions").tag("trigger", "manual").counter().count()).isEqualTo(1);
  }

  @Test
  void demotionNeedsAShortReason() throws Exception {
    authorized(post(TASK_PATH + "/demotion").contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \" \"}"))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.detail").value("reason: must not be blank"));
    authorized(post(TASK_PATH + "/demotion").contentType(MediaType.APPLICATION_JSON)
            .content("{\"reason\": \"" + "x".repeat(501) + "\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.detail").value(containsString("reason: size must be between 0 and 500")));
    authorized(post(TASK_PATH + "/demotion").contentType(MediaType.APPLICATION_JSON).content("{"))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(challengers);
  }

  // ---- errors ----------------------------------------------------------------------------------

  @Test
  void malformedTaskReferenceIsABadRequest() throws Exception {
    authorized(get("/api/tasks/no-separator"))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.title").value("Bad request"))
        .andExpect(jsonPath("$.detail").value(containsString("processId:elementId")));
  }

  @Test
  void unknownTaskIsNotFound() throws Exception {
    when(scorecards.detail(TASK)).thenThrow(new NotFoundException("Understudy has never seen user task " + TASK));

    authorized(get(TASK_PATH))
        .andExpect(status().isNotFound())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(404))
        .andExpect(jsonPath("$.detail").value("Understudy has never seen user task " + TASK));
  }

  @Test
  void conflictListsWhatBlocksTheRequest() throws Exception {
    when(graduation.propose(TASK)).thenThrow(new ConflictException(
        "Challenger v1 of " + TASK + " is not ready to graduate", List.of("needs 2 more confident shadow decisions")));

    authorized(post(TASK_PATH + "/graduation"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.detail").value("Challenger v1 of " + TASK + " is not ready to graduate"))
        .andExpect(jsonPath("$.reasons[0]").value("needs 2 more confident shadow decisions"));
  }

  @Test
  void clusterFailuresAreABadGatewayWithoutTheirInternals() throws Exception {
    when(graduation.deploy(TASK)).thenThrow(new ClientException("io exception: connection refused to 10.1.2.3:26500"));

    String body = authorized(post(TASK_PATH + "/graduation/deployment"))
        .andExpect(status().isBadGateway())
        .andExpect(jsonPath("$.title").value("Camunda cluster error"))
        .andReturn().getResponse().getContentAsString();
    assertThat(body).doesNotContain("10.1.2.3").doesNotContain("Exception");
  }

  @Test
  void unexpectedFailuresRevealNothing() throws Exception {
    when(scorecards.all()).thenThrow(new IllegalStateException("password=hunter2 at Foo.java:42"));

    String body = authorized(get("/api/tasks"))
        .andExpect(status().isInternalServerError())
        .andExpect(jsonPath("$.title").value("Unexpected error"))
        .andReturn().getResponse().getContentAsString();
    assertThat(body).doesNotContain("hunter2").doesNotContain("Foo.java");
  }

  private ResultActions authorized(MockHttpServletRequestBuilder request) throws Exception {
    return mvc.perform(request.header(HttpHeaders.AUTHORIZATION, CREDENTIALS));
  }

  private static TaskScorecard shadowScorecard() {
    String blocker = "needs 2 more confident shadow decisions (8 of 10)";
    return new TaskScorecard(
        TASK,
        true,
        Stage.SHADOW,
        new Volume(1, 40, 0, 120L),
        ChallengerView.of(Fixtures.challenger(1, ChallengerStatus.SHADOW)),
        Agreement.of(new AgreementStats(12, 0, 11, 10, 9)),
        null,
        Routing.of(Map.of()),
        Readiness.of(List.of(blocker)),
        "In shadow: " + blocker);
  }
}

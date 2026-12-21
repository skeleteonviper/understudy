package dev.understudy.config;

import static dev.understudy.support.Fixtures.TASK;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.graduation.GraduationProposal;
import dev.understudy.graduation.GraduationService;
import dev.understudy.graduation.GraduationService.Deployment;
import dev.understudy.graduation.GraduationService.Download;
import dev.understudy.scorecard.ScorecardService;
import dev.understudy.support.ApiSlice;
import dev.understudy.support.Fixtures;
import java.util.Base64;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;

/**
 * Sign-in mode {@code basic} with several users: the default operator from {@code spring.security.user},
 * a viewer with a {@code {noop}} password and a second operator with a {@code {bcrypt}} password.
 */
@SpringJUnitWebConfig(ApiSlice.class)
@TestPropertySource(properties = {
    "spring.security.user.name=understudy",
    "spring.security.user.password=secret"})
class BasicSignInTest {

  private static final String TASK_PATH = "/api/tasks/" + TASK;

  /** A list is bound from one property source, so all users are registered here, the bcrypt hash computed. */
  @DynamicPropertySource
  static void users(DynamicPropertyRegistry registry) {
    registry.add("understudy.security.users[0].name", () -> "vera");
    registry.add("understudy.security.users[0].password", () -> "{noop}vera-secret");
    registry.add("understudy.security.users[0].roles", () -> "VIEWER");
    registry.add("understudy.security.users[1].name", () -> "otto");
    registry.add("understudy.security.users[1].password",
        () -> "{bcrypt}" + new BCryptPasswordEncoder().encode("otto-secret"));
    registry.add("understudy.security.users[1].roles", () -> "OPERATOR");
  }

  @Autowired private WebApplicationContext context;
  @Autowired private ScorecardService scorecards;
  @Autowired private ChallengerService challengers;
  @Autowired private GraduationService graduation;
  private MockMvc mvc;

  @BeforeEach
  void mockServices() {
    reset(scorecards, challengers, graduation);
    when(scorecards.all()).thenReturn(List.of());
    when(graduation.decision(TASK)).thenReturn(new Download("decision-v1.dmn", new byte[] {1}));
    when(graduation.archive(TASK)).thenReturn(new Download("proposal-v1.zip", new byte[] {1}));
    when(challengers.train(TASK)).thenReturn(Fixtures.challenger(2, ChallengerStatus.SHADOW));
    when(challengers.demote(any(), anyString())).thenReturn(Fixtures.challenger(1, ChallengerStatus.DEMOTED));
    when(graduation.propose(TASK)).thenReturn(GraduationProposal.of(Fixtures.challenger(1, ChallengerStatus.GRADUATED)));
    when(graduation.deploy(TASK)).thenReturn(new Deployment(42, List.of()));
    mvc = ApiSlice.mockMvc(context);
  }

  /** Every read endpoint group: scorecards, one task, downloads. */
  static Stream<MockHttpServletRequestBuilder> reads() {
    return Stream.of(
        get("/api/tasks"),
        get(TASK_PATH),
        get(TASK_PATH + "/challenger.dmn"),
        get(TASK_PATH + "/graduation.zip"));
  }

  /** Every state change: training, graduation, deployment, demotion. */
  static Stream<MockHttpServletRequestBuilder> changes() {
    return Stream.of(
        post(TASK_PATH + "/challengers"),
        post(TASK_PATH + "/graduation"),
        post(TASK_PATH + "/graduation/deployment"),
        post(TASK_PATH + "/demotion").contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"drift\"}"));
  }

  @ParameterizedTest
  @MethodSource("reads")
  void viewerReadsEverything(MockHttpServletRequestBuilder read) throws Exception {
    as("vera", "vera-secret", read).andExpect(status().isOk());
  }

  @ParameterizedTest
  @MethodSource("changes")
  void viewerChangesNothing(MockHttpServletRequestBuilder change) throws Exception {
    as("vera", "vera-secret", change)
        .andExpect(status().isForbidden())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(403))
        .andExpect(jsonPath("$.title").value("Forbidden"))
        .andExpect(jsonPath("$.detail").value(containsString("changes need the OPERATOR role")));
    verifyNoInteractions(challengers, graduation);
  }

  @ParameterizedTest
  @MethodSource("changes")
  void operatorsChangeState(MockHttpServletRequestBuilder change) throws Exception {
    as("otto", "otto-secret", change).andExpect(status().is2xxSuccessful());
  }

  @ParameterizedTest
  @MethodSource("reads")
  void operatorsAlsoRead(MockHttpServletRequestBuilder read) throws Exception {
    as("understudy", "secret", read).andExpect(status().isOk());
  }

  @Test
  void meNamesTheUserAndEveryRoleTheyHold() throws Exception {
    as("understudy", "secret", get("/api/me"))
        .andExpect(status().isOk())
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
        .andExpect(jsonPath("$.name").value("understudy"))
        .andExpect(jsonPath("$.roles").value(contains("VIEWER", "OPERATOR")));
    as("vera", "vera-secret", get("/api/me"))
        .andExpect(jsonPath("$.name").value("vera"))
        .andExpect(jsonPath("$.roles").value(contains("VIEWER")));
    mvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
  }

  @Test
  void wrongPasswordIsRefused() throws Exception {
    as("otto", "vera-secret", get("/api/tasks")).andExpect(status().isUnauthorized());
    as("vera", "{noop}vera-secret", get("/api/tasks")).andExpect(status().isUnauthorized());
  }

  @Test
  void aLoginIsPausedAfterTooManyWrongPasswords() throws Exception {
    for (int i = 0; i < LoginThrottle.MAX_FAILURES; i++) {
      as("mallory", "guess-" + i, get("/api/tasks")).andExpect(status().isUnauthorized());
    }
    as("MALLORY", "one-more", get("/api/tasks"))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
    as("vera", "vera-secret", get("/api/tasks")).andExpect(status().isOk());
  }

  @Test
  void changesFromAnotherOriginAreRefusedWithoutFetchMetadata() throws Exception {
    as("otto", "otto-secret", post(TASK_PATH + "/challengers").header("Host", "understudy.example:8090")
        .header("Origin", "http://evil.example"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value("Changes started by another site are refused."));
    as("otto", "otto-secret", post(TASK_PATH + "/challengers").header("Host", "understudy.example").header("Origin", "null"))
        .andExpect(status().isForbidden());
    verifyNoInteractions(challengers);

    as("otto", "otto-secret", post(TASK_PATH + "/challengers").header("Host", "understudy.example:8090")
        .header("Origin", "http://understudy.example:8090")).andExpect(status().isCreated());
    as("otto", "otto-secret", post(TASK_PATH + "/challengers").header("Host", "10.0.0.7:8090")
        .header("X-Forwarded-Host", "understudy.example").header("Origin", "https://understudy.example"))
        .andExpect(status().isCreated());
  }

  @Test
  void actuatorReadsNeedTheViewerRoleAndWritesTheOperatorRole() throws Exception {
    // No Actuator endpoints in this slice: 404 means the request got past security.
    as("vera", "vera-secret", get("/actuator/prometheus")).andExpect(status().isNotFound());
    as("vera", "vera-secret", post("/actuator/loggers/dev.understudy")).andExpect(status().isForbidden());
    mvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
  }

  private ResultActions as(String user, String password, MockHttpServletRequestBuilder request) throws Exception {
    String credentials = Base64.getEncoder().encodeToString((user + ":" + password).getBytes(UTF_8));
    return mvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Basic " + credentials));
  }
}

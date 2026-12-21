package dev.understudy.graduation;

import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.Git;
import dev.understudy.domain.ConflictException;
import dev.understudy.support.Fixtures;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class PullRequestServiceTest {

  private static final Map<String, String> ANSWERS = Map.of(
      "GET /repos/acme/models/git/ref/heads/main", "{\"object\": {\"sha\": \"base1\"}}",
      "POST /repos/acme/models/git/trees", "{\"sha\": \"tree1\"}",
      "POST /repos/acme/models/git/commits", "{\"sha\": \"commit1\"}",
      "POST /repos/acme/models/git/refs", "{}",
      "POST /repos/acme/models/pulls", "{\"html_url\": \"https://git.example/pull/7\"}");

  private static final String REFUSAL = "{\"message\": \"Reference already exists\", \"server\": \"internal-7\"}";

  private final GraduationService graduation = mock(GraduationService.class);
  private final List<String> requests = new ArrayList<>();
  private String refused = "";
  private HttpServer github;

  @BeforeEach
  void github() throws IOException {
    github = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    github.createContext("/", exchange -> {
      String call = exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath();
      requests.add(call + " " + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      byte[] body = (call.equals(refused) ? REFUSAL : ANSWERS.getOrDefault(call, "{}")).getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(call.equals(refused) ? 422 : 200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    github.start();
    when(graduation.current(TASK)).thenReturn(Fixtures.challenger(3, ChallengerStatus.GRADUATED));
    when(graduation.storedFiles(any())).thenReturn(Map.of("GRADUATION.md", "the evidence"));
  }

  @AfterEach
  void close() {
    github.stop(0);
  }

  @Test
  void commitsTheProposalInOneStepAndOpensThePullRequest() {
    assertThat(service("acme/models").open(TASK).url()).isEqualTo("https://git.example/pull/7");

    verify(graduation).recordPullRequest(any(), eq("https://git.example/pull/7"));
    assertThat(requests).hasSize(5);
    assertThat(requests.get(1)).contains("\"path\":\"bpmn/GRADUATION.md\"", "the evidence", "base1");
    assertThat(requests.get(3)).contains("refs/heads/understudy/claim_triage__triage_claim-v3", "commit1");
    assertThat(requests.get(4)).contains("Graduate claim-triage:triage-claim (challenger v3)", "\"base\":\"main\"");
  }

  @Test
  void saysWhichStepGitHubRefused() {
    refused = "POST /repos/acme/models/git/refs";
    assertThatThrownBy(() -> service("acme/models").open(TASK))
        .isInstanceOf(ConflictException.class).hasMessage("GitHub refused POST /git/refs with status 422: Reference already exists");
    assertThat(requests).noneMatch(request -> request.contains("/pulls"));
  }

  @Test
  void needsAConfiguredRepository() {
    assertThatThrownBy(() -> service("").open(TASK))
        .isInstanceOf(ConflictException.class).hasMessageContaining("understudy.git.repository");
    assertThat(requests).isEmpty();
  }

  private PullRequestService service(String repository) {
    UnderstudyProperties plain = Fixtures.properties();
    Git git = new Git("http://127.0.0.1:" + github.getAddress().getPort(), repository, "main", "bpmn", "test-token");
    return new PullRequestService(graduation, new UnderstudyProperties(
        plain.workers(), plain.tasks(), plain.learning(), plain.graduation(), plain.reader(), git, null), new JsonMapper());
  }
}

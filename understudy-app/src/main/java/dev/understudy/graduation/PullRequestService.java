package dev.understudy.graduation;

import dev.understudy.challenger.Challenger;
import dev.understudy.config.CurrentUser;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.Git;
import dev.understudy.domain.ConflictException;
import dev.understudy.domain.TaskRef;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Opens a graduation proposal as a GitHub pull request, for teams that deploy process models from a repository: the
 * change is then reviewed, approved and deployed exactly like any other change.
 */
@Service
public class PullRequestService {

  private static final Logger log = LoggerFactory.getLogger(PullRequestService.class);
  private static final Duration TIMEOUT = Duration.ofSeconds(30);
  private static final int MAX_MESSAGE_LENGTH = 200;

  private final GraduationService graduation;
  private final Git git;
  private final JsonMapper json;
  private final RestClient http;

  public PullRequestService(GraduationService graduation, UnderstudyProperties properties, JsonMapper json) {
    this.graduation = graduation;
    this.git = properties.git();
    this.json = json;
    JdkClientHttpRequestFactory requests =
        new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(TIMEOUT).build());
    requests.setReadTimeout(TIMEOUT);
    this.http = RestClient.builder().requestFactory(requests).build();
  }

  public record PullRequest(String url) {}

  /**
   * Commits the current challenger's proposal to a new branch and opens a pull request for it.
   *
   * @throws ConflictException when no repository is configured or GitHub refuses a step, for example because the
   *     branch of this challenger version already exists
   */
  public PullRequest open(TaskRef task) {
    if (git.repository().isBlank()) {
      throw new ConflictException("No repository is configured; set understudy.git.repository");
    }
    Challenger challenger = graduation.current(task);
    Map<String, String> files = graduation.storedFiles(GraduationProposal.of(challenger));
    String branch = "understudy/%s-v%d".formatted(task.slug(), challenger.version());
    String base = call(HttpMethod.GET, "/git/ref/heads/" + git.baseBranch(), null).path("object").path("sha").asString("");
    String title = "Graduate %s (challenger v%d)".formatted(task, challenger.version());
    List<Map<String, String>> tree = files.entrySet().stream()
        .map(file -> Map.of(
            "path", path(file.getKey()), "mode", "100644", "type", "blob", "content", file.getValue()))
        .toList();
    String treeSha = sha(call(HttpMethod.POST, "/git/trees", Map.of("base_tree", base, "tree", tree)));
    String commit = sha(call(HttpMethod.POST, "/git/commits",
        Map.of("message", title, "tree", treeSha, "parents", List.of(base))));
    call(HttpMethod.POST, "/git/refs", Map.of("ref", "refs/heads/" + branch, "sha", commit));
    String url = call(HttpMethod.POST, "/pulls", Map.of(
        "title", title,
        "head", branch,
        "base", git.baseBranch(),
        "body", files.getOrDefault(GraduationProposal.REPORT_FILE, title))).path("html_url").asString("");
    log.info("{} opened pull request {} for challenger v{} of {}", CurrentUser.name(), url, challenger.version(), task);
    graduation.recordPullRequest(challenger, url);
    return new PullRequest(url);
  }

  private String path(String file) {
    return git.directory().isBlank() ? file : git.directory() + "/" + file;
  }

  private static String sha(JsonNode response) {
    return response.path("sha").asString("");
  }

  /** GitHub's own short message, e.g. "Reference already exists". The rest of the answer is for the log only. */
  private String message(String body) {
    try {
      String message = json.readTree(body).path("message").asString("");
      return message.isBlank() ? "" : ": " + message.substring(0, Math.min(message.length(), MAX_MESSAGE_LENGTH));
    } catch (JacksonException notJson) {
      return "";
    }
  }

  private JsonNode call(HttpMethod method, String path, Object body) {
    try {
      RestClient.RequestBodySpec request = http.method(method)
          .uri(git.apiUrl() + "/repos/" + git.repository() + path)
          .headers(headers -> headers.setBearerAuth(git.token()));
      if (body != null) {
        request.contentType(MediaType.APPLICATION_JSON).body(json.writeValueAsString(body));
      }
      return json.readTree(request.retrieve().body(String.class));
    } catch (RestClientResponseException refused) {
      log.warn("GitHub refused {} {}: {}", method, path, refused.getResponseBodyAsString());
      throw new ConflictException("GitHub refused %s %s with status %d%s".formatted(
          method, path, refused.getStatusCode().value(), message(refused.getResponseBodyAsString())));
    } catch (RestClientException unreachable) {
      throw new ConflictException("GitHub did not answer %s %s".formatted(method, path));
    }
  }
}

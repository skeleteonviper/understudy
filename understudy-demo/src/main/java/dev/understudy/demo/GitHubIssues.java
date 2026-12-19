package dev.understudy.demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Reads the issues of a public project. Anonymous and read-only; GitHub allows 60 such requests an hour. */
final class GitHubIssues {

  private static final int PAGE_SIZE = 100;
  private static final int MAX_PAGES = 30;

  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();
  private final ObjectMapper json = new ObjectMapper();
  private final String repository;

  GitHubIssues(String repository) {
    if (!repository.matches("[\\w.-]+/[\\w.-]+")) {
      throw new IllegalArgumentException("demo.issues.repository must look like owner/name: " + repository);
    }
    this.repository = repository;
  }

  /** Issues of outside users opened since then, newest first. */
  List<GitHubIssue> openedSince(Instant since) throws IOException, InterruptedException {
    List<GitHubIssue> found = new ArrayList<>();
    for (int page = 1; page <= MAX_PAGES; page++) {
      JsonNode items = get("state=all&sort=created&direction=desc&page=" + page);
      for (JsonNode item : items) {
        if (Instant.parse(item.path("created_at").asText()).isBefore(since)) {
          return found;
        }
        add(found, item);
      }
      if (items.size() < PAGE_SIZE) {
        return found;
      }
    }
    return found;
  }

  /** The issues of outside users that changed last: new ones and those with a fresh decision. */
  List<GitHubIssue> recentlyChanged() throws IOException, InterruptedException {
    List<GitHubIssue> found = new ArrayList<>();
    get("state=all&sort=updated&direction=desc").forEach(item -> add(found, item));
    return found;
  }

  private static void add(List<GitHubIssue> found, JsonNode item) {
    GitHubIssue issue = GitHubIssue.of(item);
    if (issue.fromOutside() && !item.has("pull_request")) {
      found.add(issue);
    }
  }

  private JsonNode get(String query) throws IOException, InterruptedException {
    HttpRequest request = HttpRequest.newBuilder(
            URI.create("https://api.github.com/repos/" + repository + "/issues?per_page=" + PAGE_SIZE + "&" + query))
        .timeout(Duration.ofSeconds(30))
        .header("Accept", "application/vnd.github+json")
        .build();
    HttpResponse<String> response = http.send(request, BodyHandlers.ofString());
    if (response.statusCode() != 200) {
      throw new IOException("GitHub answered with status " + response.statusCode());
    }
    return json.readTree(response.body());
  }
}

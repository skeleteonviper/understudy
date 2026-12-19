package dev.understudy.demo;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/** An issue of a public GitHub project, as the issue desk sees it. */
record GitHubIssue(int number, String title, String body, String url, Instant createdAt, boolean fromOutside,
    List<String> labels) {

  private static final int BODY_LIMIT = 6_000;
  private static final Set<String> TEAM = Set.of("OWNER", "MEMBER", "COLLABORATOR");

  static GitHubIssue of(JsonNode json) {
    String body = json.path("body").isTextual() ? json.path("body").asText() : "";
    return new GitHubIssue(
        json.path("number").asInt(),
        json.path("title").asText(),
        body.length() > BODY_LIMIT ? body.substring(0, BODY_LIMIT) + "\n[shortened]" : body,
        json.path("html_url").asText(),
        Instant.parse(json.path("created_at").asText()),
        "User".equals(json.at("/user/type").asText()) && !TEAM.contains(json.path("author_association").asText()),
        StreamSupport.stream(json.path("labels").spliterator(), false).map(label -> label.path("name").asText()).toList());
  }

  /**
   * What the maintainers decided, read from the labels they set (the scheme of the Spring projects). Empty while the
   * issue waits for them, and for copies and internal issues that nobody triages.
   */
  Optional<String> decision() {
    if (labelled("status: forward-port", "status: team-only", "status: waiting-for-triage")) {
      return Optional.empty();
    }
    // Superseded with a type: the team wants it and follows it up in a pull request or another issue.
    if (labelled("status: duplicate") || labelled("status: superseded") && !labelled("type: ")) {
      return Optional.of("DUPLICATE");
    }
    if (labelled("for: external-project", "for: stackoverflow")) {
      return Optional.of("REDIRECT");
    }
    if (labelled("status: invalid", "status: declined")) {
      return Optional.of("DECLINE");
    }
    return labelled("type: ") ? Optional.of("ACCEPT") : Optional.empty();
  }

  boolean waitsForTriage() {
    return labelled("status: waiting-for-triage");
  }

  private boolean labelled(String... prefixes) {
    return labels.stream().anyMatch(label -> Stream.of(prefixes).anyMatch(label::startsWith));
  }

  /** Leaves the labels out: neither the AI nor Understudy may see the answer. */
  Map<String, Object> toVariables(String repository) {
    return Map.of(
        "repository", repository,
        "issueNumber", number,
        "issueTitle", title,
        "issueBody", body,
        "issueUrl", url,
        "createdAt", createdAt.toString());
  }
}

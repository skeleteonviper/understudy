package dev.understudy.demo;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.camunda.zeebe.model.bpmn.Bpmn;
import io.camunda.zeebe.model.bpmn.BpmnModelInstance;
import io.camunda.zeebe.model.bpmn.instance.AdHocSubProcess;
import io.camunda.zeebe.model.bpmn.instance.FlowElement;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class IssueStoryTest {

  @Test
  void theProcessIsValidAndTheAgentHasItsTools() throws IOException {
    try (InputStream in = getClass().getResourceAsStream("/bpmn/github-issue-desk.bpmn")) {
      BpmnModelInstance model = Bpmn.readModelFromStream(in);
      Bpmn.validateModel(model);
      AdHocSubProcess agent = model.getModelElementById("ai-triage-analyst");
      assertThat(agent.getFlowElements()).extracting(FlowElement::getId)
          .containsExactlyInAnyOrder("search-similar-issues", "check-supported-versions");
      FlowElement task = model.getModelElementById(IssueDesk.TRIAGE_TASK);
      assertThat(task).isNotNull();
    }
  }

  @ParameterizedTest
  @CsvSource({
      "type: bug, ACCEPT",
      "type: enhancement, ACCEPT",
      "status: invalid, DECLINE",
      "status: declined|type: enhancement, DECLINE",
      "for: external-project|status: invalid, REDIRECT",
      "for: stackoverflow, REDIRECT",
      "status: duplicate|type: bug, DUPLICATE",
      "status: superseded, DUPLICATE",
      "status: superseded|type: enhancement, ACCEPT",
      "status: waiting-for-triage, ",
      "status: forward-port|type: bug, ",
      "theme: datetime, ",
  })
  void readsTheMaintainersDecisionFromTheirLabels(String labels, String decision) {
    assertThat(issue(List.of(labels.split("\\|"))).decision().orElse(null)).isEqualTo(decision);
  }

  @Test
  void theProcessNeverSeesTheAnswer() {
    assertThat(issue(List.of("type: bug")).toVariables("acme/app").toString()).doesNotContain("type: bug");
  }

  @Test
  void readsAnIssueOfAnOutsideUserWithoutText() throws IOException {
    GitHubIssue issue = GitHubIssue.of(new ObjectMapper().readTree("""
        {"number": 7, "title": "It fails", "body": null, "html_url": "https://github.com/acme/app/issues/7",
         "created_at": "2026-12-01T10:00:00Z", "author_association": "NONE", "user": {"type": "User"},
         "labels": [{"name": "status: waiting-for-triage"}]}"""));

    assertThat(issue.fromOutside()).isTrue();
    assertThat(issue.waitsForTriage()).isTrue();
    assertThat(issue.body()).isEmpty();
  }

  private static GitHubIssue issue(List<String> labels) {
    return new GitHubIssue(1, "Title", "Body", "https://github.com/acme/app/issues/1", Instant.EPOCH, true, labels);
  }
}

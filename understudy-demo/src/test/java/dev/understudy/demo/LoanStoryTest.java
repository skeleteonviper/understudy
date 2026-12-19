package dev.understudy.demo;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.understudy.demo.CreditAnalyst.Assessment;
import dev.understudy.demo.CreditAnalyst.Step;
import io.camunda.zeebe.model.bpmn.Bpmn;
import io.camunda.zeebe.model.bpmn.BpmnModelInstance;
import io.camunda.zeebe.model.bpmn.instance.AdHocSubProcess;
import io.camunda.zeebe.model.bpmn.instance.FlowElement;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

class LoanStoryTest {

  private final ScriptedAnalyst analyst = new ScriptedAnalyst();

  @Test
  void theProcessIsValidAndOffersExactlyTheToolsTheAnalystKnows() throws IOException {
    try (InputStream in = getClass().getResourceAsStream("/bpmn/loan-application.bpmn")) {
      BpmnModelInstance model = Bpmn.readModelFromStream(in);
      Bpmn.validateModel(model);
      AdHocSubProcess agent = model.getModelElementById("ai-credit-analyst");
      assertThat(agent.getFlowElements()).extracting(FlowElement::getId)
          .containsExactlyInAnyOrderElementsOf(CreditAnalyst.TOOLS);
    }
  }

  @Test
  void theAnalystUsesMoreToolsOnlyWhenItNeedsThem() {
    Map<String, Object> small = Map.of("amount", 5_000, "employment", "EMPLOYED", "monthlyIncome", 3_000);
    Map<String, Map<String, Object>> findings = new HashMap<>();

    assertThat(analyst.next(small, findings)).isEqualTo(Step.use("credit-bureau", "sanctions-screening"));

    findings.put("sanctions-screening", Map.of("listed", false));
    findings.put("credit-bureau", Map.of("creditScore", 720));
    assertThat(analyst.next(small, findings).assessment()).extracting(Assessment::recommendation).isEqualTo("APPROVE");

    findings.put("credit-bureau", Map.of("creditScore", 630));
    assertThat(analyst.next(small, findings)).isEqualTo(Step.use("loan-history"));

    findings.put("sanctions-screening", Map.of("listed", true));
    assertThat(analyst.next(small, findings).assessment().sanctionsHit()).isTrue();
  }

  @Test
  void everyApplicantLeadsToAnAssessmentAndAllOutcomesOccur() {
    Set<String> recommendations = new TreeSet<>();
    for (int i = 0; i < 500; i++) {
      LoanApplicant applicant = LoanApplicant.of("LOAN-TEST-" + i);
      Map<String, Map<String, Object>> systems = Map.of(
          "credit-bureau", Map.of("creditScore", applicant.creditScore()),
          "sanctions-screening", Map.of("listed", applicant.sanctioned()),
          "bank-statements", Map.of("verifiedIncome", applicant.verifiedIncome()),
          "loan-history", Map.of("repaidLoans", applicant.repaidLoans()));
      Map<String, Map<String, Object>> findings = new HashMap<>();
      Step step = analyst.next(applicant.toVariables(), findings);
      while (step.assessment() == null) {
        List<String> tools = step.tools();
        assertThat(tools).isNotEmpty().noneMatch(findings::containsKey);
        tools.forEach(tool -> findings.put(tool, systems.get(tool)));
        step = analyst.next(applicant.toVariables(), findings);
      }
      recommendations.add(step.assessment().recommendation());
    }
    assertThat(recommendations).containsExactly("APPROVE", "REFER", "REJECT");
  }

  @Test
  void aModelCannotSkipTheMandatoryChecks() throws IOException {
    JsonNode hasty = new ObjectMapper().readTree("""
        {"tools": [], "reason": "Looks fine", "recommendation": "APPROVE", "risk": "LOW", "confidence": 99}""");

    assertThat(ModelAnalyst.step(hasty, Map.of("credit-bureau", Map.of("creditScore", 720))))
        .isEqualTo(Step.use("sanctions-screening"));
    assertThat(ModelAnalyst.step(hasty, Map.of(
        "credit-bureau", Map.of("creditScore", 720), "sanctions-screening", Map.of("listed", true))).assessment())
        .extracting(Assessment::sanctionsHit).isEqualTo(true);
  }

  @Test
  void underwritersOverruleTheAiWhenTheLoanIsNotAffordable() {
    assertThat(Underwriters.policy(
        Map.of("aiRecommendation", "APPROVE", "aiRisk", "LOW", "affordability", "TIGHT"))).isEqualTo("APPROVE");
    assertThat(Underwriters.policy(
        Map.of("aiRecommendation", "APPROVE", "aiRisk", "LOW", "affordability", "TOO_HIGH"))).isEqualTo("REFER");
    assertThat(Underwriters.policy(
        Map.of("aiRecommendation", "APPROVE", "aiRisk", "MEDIUM", "affordability", "TIGHT"))).isEqualTo("REFER");
    assertThat(Underwriters.policy(
        Map.of("aiRecommendation", "REJECT", "aiRisk", "HIGH", "affordability", "COMFORTABLE"))).isEqualTo("REJECT");
  }
}

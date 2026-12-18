package dev.understudy.demo;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.camunda.zeebe.model.bpmn.Bpmn;
import io.camunda.zeebe.model.bpmn.BpmnModelInstance;
import io.camunda.zeebe.model.bpmn.instance.ExclusiveGateway;
import io.camunda.zeebe.model.bpmn.instance.Process;
import io.camunda.zeebe.model.bpmn.instance.SequenceFlow;
import io.camunda.zeebe.model.bpmn.instance.UserTask;
import io.camunda.zeebe.model.bpmn.instance.zeebe.ZeebeAssignmentDefinition;
import io.camunda.zeebe.model.bpmn.instance.zeebe.ZeebeFormDefinition;
import io.camunda.zeebe.model.bpmn.instance.zeebe.ZeebeUserTask;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

/** Guards the contract between the BPMN, the form and the simulator's constants. */
class ClaimTriageResourcesTest {

  private static final String FORM_ID = "claim-triage-form";

  @Test
  void processIsValidAndExecutable() throws IOException {
    BpmnModelInstance model = readModel();

    Bpmn.validateModel(model);
    Process process = model.getModelElementById(TriageTaskGateway.PROCESS_ID);
    assertThat(process.isExecutable()).isTrue();
    assertThat(process.getName()).isEqualTo("Claim triage");
  }

  @Test
  void triageIsACamundaUserTaskWithTheLinkedFormForTheClaimsTeam() throws IOException {
    UserTask task = readModel().getModelElementById(TriageTaskGateway.TASK_ELEMENT_ID);

    assertThat(task.getName()).isEqualTo("Triage claim");
    assertThat(task.getSingleExtensionElement(ZeebeUserTask.class)).isNotNull();
    assertThat(task.getSingleExtensionElement(ZeebeFormDefinition.class).getFormId())
        .isEqualTo(FORM_ID);
    assertThat(task.getSingleExtensionElement(ZeebeAssignmentDefinition.class).getCandidateGroups())
        .isEqualTo("claims-team");
  }

  @Test
  void gatewayRoutesEveryDecisionWithStandardAsDefault() throws IOException {
    BpmnModelInstance model = readModel();
    ExclusiveGateway gateway = model.getModelElementById("triage-decision");

    assertThat(gateway.getDefault().getTarget().getName()).isEqualTo("Standard assessment");
    assertThat(gateway.getOutgoing())
        .filteredOn(flow -> flow.getConditionExpression() != null)
        .extracting(flow -> flow.getConditionExpression().getTextContent())
        .containsExactlyInAnyOrder(
            condition(TriageDecision.FAST_TRACK), condition(TriageDecision.INVESTIGATE));
    assertThat(gateway.getOutgoing())
        .extracting(SequenceFlow::getTarget)
        .extracting(target -> target.getName())
        .containsExactlyInAnyOrder(
            "Pay out claim", "Standard assessment", "Open fraud investigation");
  }

  @Test
  void formShowsTheClaimReadOnlyAndRequiresADecision() throws IOException {
    JsonNode form;
    try (InputStream in = resource(ClaimTriageDeployer.FORM_RESOURCE)) {
      form = new ObjectMapper().readTree(in);
    }
    List<JsonNode> fields =
        StreamSupport.stream(form.get("components").spliterator(), false)
            .filter(component -> component.has("key"))
            .toList();

    assertThat(form.get("id").asText()).isEqualTo(FORM_ID);
    assertThat(fields)
        .filteredOn(field -> !field.get("key").asText().equals(TriageTaskGateway.DECISION_VARIABLE))
        .allMatch(field -> field.path("readonly").asBoolean())
        .extracting(field -> field.get("key").asText())
        .containsExactlyInAnyOrderElementsOf(
            new Claim("x", 1, ClaimType.GLASS, CustomerTier.GOLD, 0, 1)
                .toVariables()
                .keySet()
                .stream()
                .filter(name -> !name.equals(Claim.CLAIM_ID))
                .toList());
    JsonNode decision =
        fields.stream()
            .filter(field -> field.get("key").asText().equals(TriageTaskGateway.DECISION_VARIABLE))
            .findFirst()
            .orElseThrow();
    assertThat(decision.at("/validate/required").asBoolean()).isTrue();
    assertThat(StreamSupport.stream(decision.get("values").spliterator(), false))
        .extracting(option -> option.get("value").asText())
        .containsExactlyInAnyOrderElementsOf(
            Arrays.stream(TriageDecision.values()).map(Enum::name).toList());
  }

  private static String condition(TriageDecision decision) {
    return "=%s = \"%s\"".formatted(TriageTaskGateway.DECISION_VARIABLE, decision.name());
  }

  private static BpmnModelInstance readModel() throws IOException {
    try (InputStream in = resource(ClaimTriageDeployer.PROCESS_RESOURCE)) {
      return Bpmn.readModelFromStream(in);
    }
  }

  private static InputStream resource(String path) {
    InputStream in = ClaimTriageResourcesTest.class.getClassLoader().getResourceAsStream(path);
    assertThat(in).as(path).isNotNull();
    return in;
  }
}

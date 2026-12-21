package dev.understudy.graduation;

import java.util.List;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.understudy.dmn.DmnExporter;
import dev.understudy.domain.ConflictException;
import dev.understudy.domain.NotFoundException;
import dev.understudy.domain.ProcessContract;
import dev.understudy.domain.TaskRef;
import io.camunda.zeebe.model.bpmn.Bpmn;
import io.camunda.zeebe.model.bpmn.BpmnModelInstance;
import io.camunda.zeebe.model.bpmn.instance.BaseElement;
import io.camunda.zeebe.model.bpmn.instance.BoundaryEvent;
import io.camunda.zeebe.model.bpmn.instance.BusinessRuleTask;
import io.camunda.zeebe.model.bpmn.instance.CallActivity;
import io.camunda.zeebe.model.bpmn.instance.ExclusiveGateway;
import io.camunda.zeebe.model.bpmn.instance.FlowNode;
import io.camunda.zeebe.model.bpmn.instance.MultiInstanceLoopCharacteristics;
import io.camunda.zeebe.model.bpmn.instance.Process;
import io.camunda.zeebe.model.bpmn.instance.ScriptTask;
import io.camunda.zeebe.model.bpmn.instance.SequenceFlow;
import io.camunda.zeebe.model.bpmn.instance.ServiceTask;
import io.camunda.zeebe.model.bpmn.instance.UserTask;
import io.camunda.zeebe.model.bpmn.instance.bpmndi.BpmnShape;
import io.camunda.zeebe.model.bpmn.instance.zeebe.ZeebeAssignmentDefinition;
import io.camunda.zeebe.model.bpmn.instance.zeebe.ZeebeBindingType;
import io.camunda.zeebe.model.bpmn.instance.zeebe.ZeebeCalledDecision;
import io.camunda.zeebe.model.bpmn.instance.zeebe.ZeebeCalledElement;
import io.camunda.zeebe.model.bpmn.instance.zeebe.ZeebeFormDefinition;
import io.camunda.zeebe.model.bpmn.instance.zeebe.ZeebeHeader;
import io.camunda.zeebe.model.bpmn.instance.zeebe.ZeebeIoMapping;
import io.camunda.zeebe.model.bpmn.instance.zeebe.ZeebeScript;
import io.camunda.zeebe.model.bpmn.instance.zeebe.ZeebeTaskDefinition;
import io.camunda.zeebe.model.bpmn.instance.zeebe.ZeebeTaskHeaders;
import io.camunda.zeebe.model.bpmn.instance.zeebe.ZeebeUserTask;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Collection;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class BpmnGraduatorTest {

  private static final TaskRef TRIAGE = new TaskRef("claims", "triage");
  private static final String ROUTE_JOB_TYPE = "understudy-route";

  private final BpmnGraduator graduator = new BpmnGraduator();

  @Nested
  class Parent {

    private final GraduatedModels models = graduate("claims-triage.bpmn", TRIAGE);
    private final BpmnModelInstance parent = read(models.parentXml());

    @Test
    void replacesTheUserTaskWithACallActivityToTheChild() {
      CallActivity callActivity = parent.getModelElementById("triage");

      assertThat(callActivity.getName()).isEqualTo("Triage claim");
      assertThat(callActivity.getDocumentations()).singleElement()
          .satisfies(doc -> assertThat(doc.getTextContent()).startsWith("Decide whether the claim"));
      ZeebeCalledElement calledElement = callActivity.getSingleExtensionElement(ZeebeCalledElement.class);
      assertThat(calledElement.getProcessId()).isEqualTo("understudy_process_claims__triage");
      assertThat(calledElement.isPropagateAllChildVariablesEnabled()).isTrue();
      assertThat(callActivity.getExtensionElements().getElements()).hasSize(1);
      assertThat(parent.getModelElementsByType(UserTask.class)).isEmpty();
    }

    @Test
    void keepsFlowsBoundaryEventsAndTheDiagramPointingAtTheSameId() {
      CallActivity callActivity = parent.getModelElementById("triage");
      BoundaryEvent overdue = parent.getModelElementById("triage_overdue");
      BpmnShape shape = parent.getModelElementById("triage_di");

      assertThat(ids(callActivity.getIncoming())).isEqualTo("Flow_received");
      assertThat(ids(callActivity.getOutgoing())).isEqualTo("Flow_triaged");
      assertThat(overdue.getAttachedTo()).isSameAs(callActivity);
      assertThat(shape.getBpmnElement()).isSameAs(callActivity);
      assertThat(shape.getBounds().getX()).isEqualTo(240.0);
    }

    @Test
    void changesNothingButTheUserTaskElement() {
      String original = fixture("claims-triage.bpmn");
      String userTask = original.substring(
          original.indexOf("<bpmn:userTask"), original.indexOf("</bpmn:userTask>") + "</bpmn:userTask>".length());

      assertThat(models.parentXml()).isEqualTo(original.replace(userTask, """
          <bpmn:callActivity id="triage" name="Triage claim">
                <bpmn:documentation>Decide whether the claim is approved, rejected or investigated.</bpmn:documentation>
                <bpmn:extensionElements>
                  <zeebe:calledElement processId="understudy_process_claims__triage" propagateAllChildVariables="true" />
                </bpmn:extensionElements>
                <bpmn:incoming>Flow_received</bpmn:incoming>
                <bpmn:outgoing>Flow_triaged</bpmn:outgoing>
              </bpmn:callActivity>"""));
    }

    @Test
    void keepsWindowsLineBreaks() {
      String original = fixture("claims-triage.bpmn").replace("\n", "\r\n");

      String parentXml = graduator.rewrite(original, spec(TRIAGE)).parentXml();

      assertThat(parentXml.replace("\r\n", "")).doesNotContain("\n");
      assertThat(parentXml).contains("<bpmn:extensionElements>\r\n        <zeebe:calledElement");
    }

    @Test
    void movesLoopCharacteristicsToTheCallActivity() {
      BpmnModelInstance review = read(graduate("parallel-review.bpmn", new TaskRef("loan_review", "review")).parentXml());
      CallActivity callActivity = review.getModelElementById("review");

      assertThat(callActivity.getLoopCharacteristics()).isInstanceOf(MultiInstanceLoopCharacteristics.class);
      assertThat(callActivity.getAttributeValueNs("https://acme.example/bpmn", "owner")).isNull();
    }
  }

  @Nested
  class Child {

    private final GraduatedModels models = graduate("claims-triage.bpmn", TRIAGE);
    private final BpmnModelInstance child = read(models.childXml());

    @Test
    void isAnExecutableProcessNamedAfterTheTask() {
      Process process = child.getModelElementById(models.childProcessId());

      assertThat(models.childProcessId()).isEqualTo("understudy_process_claims__triage");
      assertThat(process.getName()).isEqualTo("Understudy: Triage claim");
      assertThat(process.isExecutable()).isTrue();
    }

    @Test
    void evaluatesTheDecisionBoundToItsDeployment() {
      ZeebeCalledDecision decision = child.<BusinessRuleTask>getModelElementById("understudy_decides")
          .getSingleExtensionElement(ZeebeCalledDecision.class);

      assertThat(decision.getDecisionId()).isEqualTo("understudy_claims__triage");
      assertThat(decision.getResultVariable()).isEqualTo(ProcessContract.VARIABLE_RESULT);
      assertThat(decision.getBindingType()).isEqualTo(ZeebeBindingType.deployment);
    }

    @Test
    void asksTheRouteWorkerWithTraceableHeaders() {
      ServiceTask route = child.getModelElementById("understudy_routes");

      ZeebeTaskDefinition definition = route.getSingleExtensionElement(ZeebeTaskDefinition.class);
      assertThat(definition.getType()).isEqualTo(ROUTE_JOB_TYPE);
      assertThat(definition.getRetries()).isEqualTo("3");
      assertThat(headers(route)).containsExactlyInAnyOrderEntriesOf(Map.of(
          ProcessContract.HEADER_TASK, "claims:triage",
          ProcessContract.HEADER_CHALLENGER_VERSION, "3"));
    }

    @Test
    void appliesTheDecisionOnlyWhenRoutedAutomatically() {
      ExclusiveGateway gateway = child.getModelElementById("understudy_confident");
      SequenceFlow auto = child.getModelElementById("understudy_flow_auto");
      ZeebeScript script = child.<ScriptTask>getModelElementById("understudy_apply")
          .getSingleExtensionElement(ZeebeScript.class);

      assertThat(auto.getConditionExpression().getTextContent())
          .isEqualTo("=" + ProcessContract.VARIABLE_ROUTE + " = \"auto\"");
      assertThat(auto.getTarget().getId()).isEqualTo("understudy_apply");
      assertThat(gateway.getDefault().getTarget().getId()).isEqualTo("triage");
      assertThat(script.getExpression())
          .isEqualTo("=" + ProcessContract.VARIABLE_RESULT + "." + DmnExporter.OUTPUT_DECISION);
      assertThat(script.getResultVariable()).isEqualTo("decision");
    }

    @Test
    void sendsEveryOtherCaseToACopyOfTheOriginalUserTask() {
      UserTask copy = child.getModelElementById("triage");

      assertThat(copy.getName()).isEqualTo("Triage claim");
      assertThat(copy.getSingleExtensionElement(ZeebeUserTask.class)).isNotNull();
      assertThat(copy.getSingleExtensionElement(ZeebeFormDefinition.class).getFormId()).isEqualTo("triage-form");
      assertThat(copy.getSingleExtensionElement(ZeebeAssignmentDefinition.class).getCandidateGroups())
          .isEqualTo("claims-handlers");
      assertThat(copy.getSingleExtensionElement(ZeebeIoMapping.class).getInputs()).hasSize(1);
      assertThat(headers(copy)).containsExactlyInAnyOrderEntriesOf(Map.of(
          "sla", "P1D",
          ProcessContract.HEADER_TASK, "claims:triage"));
      assertThat(ids(copy.getIncoming())).isEqualTo("understudy_flow_human");
      assertThat(ids(copy.getOutgoing())).isEqualTo("understudy_flow_person");
      assertThat(child.<BpmnShape>getModelElementById("understudy_human_di").getBpmnElement()).isSameAs(copy);
    }

    @Test
    void writesTheCopyWithTheChildsPrefixesAndDeclaresForeignNamespaces() {
      GraduatedModels review = graduate("parallel-review.bpmn", new TaskRef("loan_review", "review"));
      UserTask copy = read(review.childXml()).getModelElementById("review");

      assertThat(copy.getLoopCharacteristics()).isNull();
      assertThat(copy.getSingleExtensionElement(ZeebeFormDefinition.class).getExternalReference())
          .isEqualTo("https://forms.acme.example/review");
      assertThat(headers(copy)).containsExactly(Map.entry(ProcessContract.HEADER_TASK, "loan_review:review"));
      assertThat(review.childXml())
          .contains("<bpmn:userTask acme:owner=\"credit-team\" id=\"review\" name=\"Review loan\">")
          .contains("<zeebe:userTask/>")
          .contains("xmlns:acme=\"https://acme.example/bpmn\"")
          .doesNotContain("xmlns:z=")
          .doesNotContain("Placeholder");
    }

    @Test
    void readsFreeTextBeforeDecidingOnlyWhenThePolicyAsksForIt() {
      assertThat(models.childXml()).doesNotContain("understudy_reads").doesNotContain("understudy_flow_read");

      BpmnModelInstance reading = read(graduator.rewrite(fixture("claims-triage.bpmn"), new GraduationSpec(
          TRIAGE, "understudy_claims__triage", List.of("decision"), 3, ROUTE_JOB_TYPE, "understudy-read")).childXml());
      FlowNode start = reading.getModelElementById("understudy_start");
      FlowNode reads = (FlowNode) start.getSucceedingNodes().singleResult();
      assertThat(reads.getId()).isEqualTo("understudy_reads");
      assertThat(headers(reads)).containsEntry("understudy-task", "claims:triage");
      assertThat(reads.getSucceedingNodes().singleResult().getId()).isEqualTo("understudy_decides");
    }

    @Test
    void escapesValuesWrittenIntoTheTemplate() {
      GraduationSpec spec = new GraduationSpec(TRIAGE, "understudy_claims__triage", List.of("decision"), 3, "route<&>\"'", null);
      BpmnModelInstance escaped = read(graduator.rewrite(fixture("claims-triage.bpmn"), spec).childXml());

      assertThat(escaped.<ServiceTask>getModelElementById("understudy_routes")
          .getSingleExtensionElement(ZeebeTaskDefinition.class).getType()).isEqualTo("route<&>\"'");
    }
  }

  @Nested
  class Rejections {

    @Test
    void unknownElement() {
      assertThatThrownBy(() -> graduate("claims-triage.bpmn", new TaskRef("claims", "missing")))
          .isInstanceOf(NotFoundException.class)
          .hasMessageContaining("missing");
    }

    @Test
    void elementOfAnotherProcess() {
      assertThatThrownBy(() -> graduate("claims-triage.bpmn", new TaskRef("other_process", "triage")))
          .isInstanceOfSatisfying(ConflictException.class, e ->
              assertThat(e.reasons()).singleElement().asString().contains("not part of process 'other_process'"));
    }

    @Test
    void elementThatIsNotAUserTask() {
      assertThatThrownBy(() -> graduate("claims-triage.bpmn", new TaskRef("claims", "pay_out")))
          .isInstanceOfSatisfying(ConflictException.class, e ->
              assertThat(e.reasons()).singleElement().asString().contains("is a serviceTask, not a user task"));
    }

    @Test
    void jobWorkerBasedUserTask() {
      assertThatThrownBy(() -> graduate("job-worker-user-task.bpmn", new TaskRef("legacy", "approve")))
          .isInstanceOfSatisfying(ConflictException.class, e ->
              assertThat(e.reasons()).singleElement().asString().contains("job worker-based"));
    }

    @Test
    void userTaskWithAnEmbeddedForm() {
      assertThatThrownBy(() -> graduate("embedded-form-user-task.bpmn", new TaskRef("onboarding", "check")))
          .isInstanceOfSatisfying(ConflictException.class, e ->
              assertThat(e.reasons()).singleElement().asString().contains("embedded form"));
    }

    @Test
    void userTaskWithAFormBoundToItsDeployment() {
      String bpmn = fixture("claims-triage.bpmn")
          .replace("bindingType=\"versionTag\" versionTag=\"v1\"", "bindingType=\"deployment\"");
      assertThatThrownBy(() -> graduator.rewrite(bpmn, spec(TRIAGE)))
          .isInstanceOfSatisfying(ConflictException.class, e ->
              assertThat(e.reasons()).singleElement().asString().contains("bindingType=\"deployment\""));
    }

    @Test
    void otherStepsBoundToTheirDeployment() {
      String bpmn = fixture("claims-triage.bpmn").replaceFirst("(<bpmn:process [^>]*>)", """
          $1
              <bpmn:businessRuleTask id="policy">
                <bpmn:extensionElements>
                  <zeebe:calledDecision decisionId="policy" resultVariable="group" bindingType="deployment" />
                </bpmn:extensionElements>
              </bpmn:businessRuleTask>""");
      assertThatThrownBy(() -> graduator.rewrite(bpmn, spec(TRIAGE)))
          .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.reasons()).singleElement().asString()
              .contains("bindingType=\"deployment\" in policy").contains("versionTag"));
    }

    @Test
    void resultsZeebeWouldNotDeploy() {
      String compensationHandler = fixture("claims-triage.bpmn")
          .replace("<bpmn:userTask id=\"triage\"", "<bpmn:userTask isForCompensation=\"true\" id=\"triage\"");

      assertThatThrownBy(() -> graduator.rewrite(compensationHandler, spec(TRIAGE)))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("would be rejected by Zeebe")
          .hasMessageContaining("compensation handler");
    }

    @Test
    void sourcesThatAreNotValidBpmn() {
      String danglingFlow = fixture("claims-triage.bpmn").replace("targetRef=\"claim_paid\"", "targetRef=\"nowhere\"");

      assertThatThrownBy(() -> graduator.rewrite(danglingFlow, spec(TRIAGE)))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("is not valid BPMN")
          .hasMessageContaining("nowhere");
    }

    @Test
    void documentTypeDeclarations() {
      String xxe = """
          <?xml version="1.0"?>
          <!DOCTYPE definitions [<!ENTITY secret SYSTEM "file:///etc/passwd">]>
          <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL">&secret;</definitions>""";

      assertThatThrownBy(() -> graduator.rewrite(xxe, spec(TRIAGE)))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("DOCTYPE");
    }
  }

  private GraduatedModels graduate(String fixture, TaskRef task) {
    return graduator.rewrite(fixture(fixture), spec(task));
  }

  private static GraduationSpec spec(TaskRef task) {
    return new GraduationSpec(task, "understudy_" + task.slug(), List.of("decision"), 3, ROUTE_JOB_TYPE, null);
  }

  private static String fixture(String name) {
    try (InputStream in = BpmnGraduatorTest.class.getResourceAsStream("/graduation/" + name)) {
      return new String(in.readAllBytes(), UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static BpmnModelInstance read(String xml) {
    return Bpmn.readModelFromStream(new ByteArrayInputStream(xml.getBytes(UTF_8)));
  }

  private static String ids(Collection<SequenceFlow> flows) {
    return flows.stream().map(BaseElement::getId).collect(Collectors.joining(","));
  }

  private static Map<String, String> headers(FlowNode node) {
    return node.getSingleExtensionElement(ZeebeTaskHeaders.class).getHeaders().stream()
        .collect(Collectors.toMap(ZeebeHeader::getKey, ZeebeHeader::getValue));
  }

  @Test
  void writesEveryVariableOfADecisionOfSeveral() {
    GraduationSpec spec = new GraduationSpec(
        TRIAGE, "understudy_claims__triage", List.of("decision", "tier"), 3, ROUTE_JOB_TYPE, null);

    String child = graduator.rewrite(fixture("claims-triage.bpmn"), spec).childXml();

    read(child);
    assertThat(child)
        .contains("<zeebe:script expression=\"=understudyResult.decision\" resultVariable=\"understudyApplied\"/>")
        .contains("<zeebe:output source=\"=understudyApplied.decision\" target=\"decision\"/>")
        .contains("<zeebe:output source=\"=understudyApplied.tier\" target=\"tier\"/>");
  }
}

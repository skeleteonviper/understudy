package dev.understudy.bank;

import static org.assertj.core.api.Assertions.assertThat;

import io.camunda.client.annotation.JobWorker;
import io.camunda.zeebe.model.bpmn.Bpmn;
import io.camunda.zeebe.model.bpmn.BpmnModelInstance;
import io.camunda.zeebe.model.bpmn.instance.zeebe.ZeebeCalledDecision;
import io.camunda.zeebe.model.bpmn.instance.zeebe.ZeebeTaskDefinition;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class HomeLoanResourcesTest {

  private final BpmnModelInstance model =
      Bpmn.readModelFromStream(getClass().getResourceAsStream("/bpmn/home-loan.bpmn"));

  @Test
  void theProcessIsValidBpmn() {
    Bpmn.validateModel(model);
  }

  @Test
  void everyServiceTaskHasItsWorkerAndEveryWorkerItsTask() {
    Set<String> used = model.getModelElementsByType(ZeebeTaskDefinition.class).stream()
        .map(ZeebeTaskDefinition::getType).collect(Collectors.toSet());
    Set<String> offered = Arrays.stream(BankWorkers.class.getDeclaredMethods())
        .filter(method -> method.isAnnotationPresent(JobWorker.class))
        .map(method -> method.getAnnotation(JobWorker.class).type()).collect(Collectors.toSet());
    assertThat(offered).isEqualTo(used);
  }

  /** Camunda reads a tag like "1" as a number and then stops every instance with an incident. */
  @Test
  void theProcessFindsThePolicyByItsVersionTag() throws IOException {
    String tag = model.getModelElementsByType(ZeebeCalledDecision.class).iterator().next().getVersionTag();
    assertThat(tag).doesNotMatch("[0-9.]+");
    try (var policy = getClass().getResourceAsStream("/dmn/home-loan-review-group.dmn")) {
      assertThat(new String(policy.readAllBytes(), StandardCharsets.UTF_8)).contains("versionTag value=\"" + tag + "\"");
    }
  }
}

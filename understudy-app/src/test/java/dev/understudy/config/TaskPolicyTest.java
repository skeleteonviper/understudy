package dev.understudy.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.understudy.config.UnderstudyProperties.TaskPolicy;
import dev.understudy.domain.TaskRef;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** How a task's decision variables are read from the configuration. */
class TaskPolicyTest {

  @Test
  void oneVariableAsOutcomeOrAsTheOnlyOneOfOutcomes() {
    assertThat(bind(Map.of("outcome", "decision")).outcomes()).containsExactly("decision");
    assertThat(bind(Map.of("outcomes", "decision")).outcome()).isEqualTo("decision");
  }

  @Test
  void severalVariablesKeepTheirOrder() {
    TaskPolicy policy = bind(Map.of("outcomes[0]", "decision", "outcomes[1]", "tier"));

    assertThat(policy.outcomes()).containsExactly("decision", "tier");
    assertThat(policy.outcome()).isNull();
  }

  @Test
  void refusesAmbiguousOrUnusableNames() {
    assertRefused(Map.of("outcome", "decision", "outcomes", "tier"), "both outcome and outcomes");
    assertRefused(Map.of("outcomes", "decision,decision"), "must be different variables");
    assertRefused(Map.of("outcomes", "decision,risk-tier"), "plain names");
  }

  @Test
  void refusesTwoTasksThatWouldShareOneGeneratedProcess() {
    Map<String, String> settings = new HashMap<>();
    for (int i = 0; i < 2; i++) {
      String task = "understudy.tasks[" + i + "].";
      settings.putAll(Map.of(task + "process-id", i == 0 ? "claim-triage" : "claim_triage", task + "element-id", "x",
          task + "inputs", "amount", task + "outcome", "decision"));
    }
    Binder binder = new Binder(List.of(new MapConfigurationPropertySource(settings)));

    assertThatThrownBy(() -> binder.bind("understudy", UnderstudyProperties.class)).rootCause()
        .hasMessageContaining("'claim-triage:x' and 'claim_triage:x' would share the generated process");
  }

  private static void assertRefused(Map<String, String> outcomes, String problem) {
    assertThatThrownBy(() -> bind(outcomes)).rootCause().hasMessageContaining(problem);
  }

  private static TaskPolicy bind(Map<String, String> outcomes) {
    Map<String, String> settings = new HashMap<>(Map.of("t.process-id", "p", "t.element-id", "e", "t.inputs", "amount"));
    outcomes.forEach((name, value) -> settings.put("t." + name, value));
    return new Binder(List.of(new MapConfigurationPropertySource(settings))).bind("t", TaskPolicy.class).get();
  }

  @Test
  void anUnquotedNoInYamlStillReservesTheDecisionForPeople() {
    TaskPolicy policy = new TaskPolicy("loan", "decide", List.of("amount"), "decision", List.of("false"), null, null, null,
        TaskRef.DEFAULT_TENANT, null, null);

    assertThat(policy.isForPeople("\"NO\"")).isTrue();
    assertThat(policy.isForPeople("\"No\"")).isTrue();
    assertThat(policy.isForPeople("false")).isTrue();
    assertThat(policy.isForPeople("\"YES\"")).isFalse();
  }

  @Test
  void anotherOutcomeVariableIsAnotherPolicy() {
    assertThat(withOutcome("decision").fingerprint()).isNotEqualTo(withOutcome("verdict").fingerprint());
  }

  private static TaskPolicy withOutcome(String outcome) {
    return new TaskPolicy("loan", "decide", List.of("amount"), outcome, List.of(), null, null, null,
        TaskRef.DEFAULT_TENANT, null, null);
  }
}

package dev.understudy.config;

import dev.understudy.domain.TaskRef;
import dev.understudy.learning.Range;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/** All Understudy settings, bound from the {@code understudy.*} namespace and validated at startup. */
@Validated
@ConfigurationProperties(prefix = "understudy")
public record UnderstudyProperties(
    @Valid @DefaultValue Workers workers,
    @DefaultValue List<@Valid TaskPolicy> tasks,
    @Valid @DefaultValue Learning learning,
    @Valid @DefaultValue Graduation graduation) {

  /**
   * Zeebe treats an empty fetch-variables list as "fetch everything". When no task is configured,
   * Understudy fetches this name instead, which no process defines, so it receives no variables.
   */
  static final String NO_VARIABLES = "understudy_no_variables";

  /** Job types Understudy works on. They must match the cluster's global listener and the BPMN. */
  public record Workers(
      @NotBlank @DefaultValue("understudy-capture") String captureJobType,
      @NotBlank @DefaultValue("understudy-route") String routeJobType) {}

  /**
   * Opts one user task into learning. Only the listed variables are ever read or stored: Understudy
   * works on an allow-list, so personal data stays out unless you name it.
   *
   * @param inputs what the person saw when deciding (the features)
   * @param outcome the variable the person's decision is written to (the label)
   * @param peopleOnly decisions only a person may take, e.g. a rejection; never automated, however certain
   * @param limits bounds for numeric inputs; a case outside them always goes to a person
   */
  public record TaskPolicy(
      @NotBlank String processId,
      @NotBlank String elementId,
      @NotEmpty List<@NotBlank String> inputs,
      @NotBlank String outcome,
      @DefaultValue List<@NotBlank String> peopleOnly,
      Map<@NotBlank String, @NotNull Range> limits) {

    public TaskPolicy {
      limits = limits == null ? Map.of() : Map.copyOf(limits);
    }

    public TaskRef ref() {
      return new TaskRef(processId, elementId);
    }
  }

  /**
   * @param maxDepth deepest decision path; keeps learned rules readable for business reviewers
   * @param minSamplesLeaf smallest group of past decisions a rule may be based on
   * @param minTrainingDecisions decisions needed before the first challenger is trained
   * @param holdoutFraction newest share of decisions held back to backtest a challenger
   * @param autoTrainInterval how often Understudy checks for tasks ready for their first challenger
   */
  public record Learning(
      @Min(1) @DefaultValue("5") int maxDepth,
      @Min(1) @DefaultValue("5") int minSamplesLeaf,
      @Min(10) @DefaultValue("60") int minTrainingDecisions,
      @DecimalMin("0.05") @DecimalMax("0.5") @DefaultValue("0.2") double holdoutFraction,
      @NotNull @DefaultValue("PT30S") Duration autoTrainInterval) {}

  /**
   * @param minConfidence a prediction counts as "confident" (would be automated) at or above this
   * @param agreementThreshold confident shadow predictions must agree with people at least this often
   * @param provenAgreement the agreement that must be proven: the lowest true agreement the number of checked
   *     decisions still allows, with 95% certainty. This is what makes a small sample insufficient
   * @param minRuleDecisions checked decisions each single rule needs before it may decide on its own
   * @param fourEyes whether another person than the one who graduated a challenger must deploy it
   * @param minShadowDecisions confident shadow predictions needed before graduation is allowed
   * @param humanSampleRate share of confident cases still sent to people after graduation (audit)
   * @param demotionThreshold a graduated task is demoted when sampled agreement falls below this
   * @param driftWindow number of recent sampled decisions the demotion check looks at
   */
  public record Graduation(
      @DecimalMin("0.5") @DecimalMax("1.0") @DefaultValue("0.9") double minConfidence,
      @DecimalMin("0.5") @DecimalMax("1.0") @DefaultValue("0.95") double agreementThreshold,
      @Min(10) @DefaultValue("50") int minShadowDecisions,
      @DecimalMin("0.0") @DecimalMax("1.0") @DefaultValue("0.05") double humanSampleRate,
      @DecimalMin("0.5") @DecimalMax("1.0") @DefaultValue("0.9") double demotionThreshold,
      @Min(10) @DefaultValue("30") int driftWindow,
      @DecimalMin("0.5") @DecimalMax(value = "1.0", inclusive = false) @DefaultValue("0.95") double provenAgreement,
      @Min(1) @DefaultValue("20") int minRuleDecisions,
      @DefaultValue("false") boolean fourEyes) {}

  public Optional<TaskPolicy> policy(TaskRef ref) {
    return tasks.stream().filter(policy -> policy.ref().equals(ref)).findFirst();
  }

  /** Every variable any policy needs: the only variables the capture worker asks Zeebe for. */
  public List<String> capturedVariables() {
    Set<String> names = new LinkedHashSet<>();
    tasks.forEach(policy -> {
      names.addAll(policy.inputs());
      names.add(policy.outcome());
    });
    return names.isEmpty() ? List.of(NO_VARIABLES) : List.copyOf(names);
  }
}

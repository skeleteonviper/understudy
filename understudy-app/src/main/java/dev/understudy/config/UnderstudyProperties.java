package dev.understudy.config;

import dev.understudy.domain.Literal;
import dev.understudy.domain.ProcessContract;
import dev.understudy.domain.TaskRef;
import dev.understudy.learning.Range;
import dev.understudy.reader.Reading;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * All Understudy settings, bound from the {@code understudy.*} namespace and validated at startup.
 *
 * @param retention how long after a task was closed its inputs and the person who decided are kept; null keeps them
 */
@Validated
@ConfigurationProperties(prefix = "understudy")
public record UnderstudyProperties(
    @Valid @DefaultValue Workers workers,
    @DefaultValue List<@Valid TaskPolicy> tasks,
    @Valid @DefaultValue Learning learning,
    @Valid @DefaultValue Graduation graduation,
    @Valid @DefaultValue Reader reader,
    @Valid @DefaultValue Git git,
    Duration retention) {

  public UnderstudyProperties {
    if (retention != null && retention.compareTo(Duration.ofDays(1)) < 0) {
      throw new IllegalArgumentException("understudy.retention must be at least one day, e.g. P365D");
    }
    if (workers != null && tasks != null) {
      tasks.stream().map(TaskPolicy::ref).map(TaskRef::tenantId)
          .filter(tenant -> !workers.tenantIds().contains(tenant)).findFirst().ifPresent(tenant -> {
            throw new IllegalArgumentException(
                "Tenant '%s' of a task is not in understudy.workers.tenant-ids".formatted(tenant));
          });
    }
    if (tasks != null) {
      Map<String, TaskRef> generated = new HashMap<>();
      tasks.stream().map(TaskPolicy::ref).distinct().forEach(task -> {
        TaskRef other = generated.putIfAbsent(task.childProcessId() + " " + task.tenantId(), task);
        if (other != null) {
          throw new IllegalArgumentException(("Tasks '%s' and '%s' would share the generated process '%s', because their ids "
              + "differ only in special characters; rename one of them").formatted(other, task, task.childProcessId()));
        }
      });
    }
    if (reader != null && tasks != null && (reader.url().isBlank() || reader.model().isBlank())
        && tasks.stream().anyMatch(policy -> !policy.readings().isEmpty())) {
      throw new IllegalArgumentException("Tasks with readings need understudy.reader.url and understudy.reader.model");
    }
  }

  /**
   * Zeebe treats an empty fetch-variables list as "fetch everything". When no task is configured,
   * Understudy fetches this name instead, which no process defines, so it receives no variables.
   */
  static final String NO_VARIABLES = "understudy_no_variables";

  /**
   * Job types Understudy works on. They must match the cluster's global listener and the BPMN.
   *
   * @param tenantIds the tenants Understudy observes; its client must be assigned to each of them
   * @param streamJobs whether Camunda pushes jobs over gRPC at once instead of waiting to be asked. Polling goes on
   *     beside it, so a cluster without gRPC still works, only slower
   * @param jobTimeout how long Camunda waits before it hands out a job again whose answer got lost. A person's task
   *     stands still that long, so it is much shorter than the client's default of five minutes
   */
  public record Workers(
      @NotBlank @DefaultValue("understudy-capture") String captureJobType,
      @NotBlank @DefaultValue("understudy-route") String routeJobType,
      @NotBlank @DefaultValue("understudy-read") String readJobType,
      @NotEmpty @DefaultValue(TaskRef.DEFAULT_TENANT) List<@NotBlank String> tenantIds,
      @DefaultValue("true") boolean streamJobs,
      @NotNull @DefaultValue("PT30S") Duration jobTimeout) {}

  /**
   * The GitHub repository that holds the process models, for graduation proposals as pull requests.
   *
   * @param apiUrl {@code https://api.github.com}, or {@code https://<host>/api/v3} for GitHub Enterprise Server
   * @param repository {@code owner/name}; empty turns the feature off
   * @param directory where the files go; empty for the root
   * @param token needs write access to contents and pull requests of this one repository
   */
  public record Git(
      @DefaultValue("https://api.github.com") String apiUrl,
      @DefaultValue("") String repository,
      @DefaultValue("main") String baseBranch,
      @DefaultValue("") String directory,
      @DefaultValue("") String token) {

    /** Never prints the token. */
    @Override
    public String toString() {
      return "Git[apiUrl=%s, repository=%s, baseBranch=%s]".formatted(apiUrl, repository, baseBranch);
    }
  }

  /**
   * The language model that answers the policies' questions about free text, behind an OpenAI-compatible API.
   *
   * @param url base URL including the version, e.g. {@code http://localhost:11434/v1} for Ollama
   * @param apiKey sent as a bearer token; empty for none
   * @param reasoningEffort sent as {@code reasoning_effort}, e.g. {@code none} to switch a model's thinking off; empty to
   *     leave it to the model
   * @param maxTextLength longer texts are not read, and a person decides
   * @param parallel texts each replica reads at once
   */
  public record Reader(
      @DefaultValue("") String url,
      @DefaultValue("") String model,
      @DefaultValue("") String apiKey,
      @DefaultValue("") String reasoningEffort,
      @NotNull @DefaultValue("PT30S") Duration timeout,
      @Min(1) @DefaultValue("20000") int maxTextLength,
      @Min(1) @DefaultValue("4") int parallel) {

    /** Never prints the key. */
    @Override
    public String toString() {
      return "Reader[url=%s, model=%s, timeout=%s]".formatted(url, model, timeout);
    }
  }

  /**
   * Opts one user task into learning. Only the listed variables are ever read or stored: Understudy
   * works on an allow-list, so personal data stays out unless you name it.
   *
   * @param inputs what the person saw when deciding (the features)
   * @param outcome the variable the person's decision is written to (the label); null when there are several
   * @param peopleOnly decisions only a person may take, e.g. a rejection; never automated, however certain
   * @param limits bounds for numeric inputs; a case outside them always goes to a person
   * @param whenMissing what a missing input counts as, by input name; without it a case with a missing input always
   *     goes to a person
   * @param tenantId the Camunda tenant of the process; each tenant needs its own policy
   * @param readings inputs a language model reads from free text, by input name
   * @param learnFrom learn only from tasks created at or after it, because older decisions followed other rules
   * @param outcomes the variables the decision is written to, the main one first; set it instead of {@code outcome} when
   *     there are several. They are learned, checked and automated together, as one decision
   */
  public record TaskPolicy(
      @NotBlank String processId,
      @NotBlank String elementId,
      @NotEmpty List<@NotBlank String> inputs,
      String outcome,
      @DefaultValue List<@NotBlank String> peopleOnly,
      Map<@NotBlank String, @NotNull Range> limits,
      Map<@NotBlank String, @NotNull @Valid Reading> readings,
      Map<@NotBlank String, @NotNull Object> whenMissing,
      @DefaultValue(TaskRef.DEFAULT_TENANT) String tenantId,
      Instant learnFrom,
      @NotEmpty(message = "must name at least one variable, or set outcome") List<@NotBlank String> outcomes) {

    private static final Map<String, List<String>> YAML_WORDS =
        Map.of("true", List.of("YES", "ON", "TRUE"), "false", List.of("NO", "OFF", "FALSE"));
    private static final Pattern PLAIN_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    public TaskPolicy {
      learnFrom = learnFrom == null ? null : learnFrom.truncatedTo(ChronoUnit.MICROS); // as the database keeps it
      limits = limits == null ? Map.of() : Map.copyOf(limits);
      whenMissing = whenMissing == null ? Map.of() : Map.copyOf(whenMissing);
      readings = readings == null ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(readings));
      boolean several = outcomes != null && !outcomes.isEmpty();
      if (several && outcome != null) {
        throw new IllegalArgumentException("Task %s sets both outcome and outcomes; use one of them".formatted(elementId));
      }
      if (several && outcomes.size() > 1) {
        if (Set.copyOf(outcomes).size() < outcomes.size() || !outcomes.stream().allMatch(name -> PLAIN_NAME.matcher(name).matches())) {
          throw new IllegalArgumentException(
              "The outcomes of %s must be different variables with plain names (letters, digits, _)".formatted(elementId));
        }
      }
      outcomes = several ? List.copyOf(outcomes) : outcome == null || outcome.isBlank() ? List.of() : List.of(outcome);
      outcome = outcomes.size() == 1 ? outcomes.getFirst() : null;
      if (inputs != null && inputs.stream().anyMatch(readings::containsKey)) {
        throw new IllegalArgumentException("A reading of %s has the name of an input".formatted(elementId));
      }
    }

    /** Everything a challenger may learn from: the process's own variables and the answers read from text. */
    public List<String> features() {
      return Stream.concat(inputs.stream(), readings.keySet().stream()).toList();
    }

    /**
     * Whether only a person may take this decision, or a part of it. YAML reads an unquoted {@code NO} as {@code false},
     * so {@code people-only: [NO]} arrives here as "false"; it reserves every word that YAML reads that way.
     */
    public boolean isForPeople(String decision) {
      return peopleOnly.stream().anyMatch(reserved -> Literal.holds(decision, reserved)
          || YAML_WORDS.getOrDefault(reserved, List.of()).stream()
              .anyMatch(word -> Stream.of(word, word.toLowerCase(Locale.ROOT), word.charAt(0) + word.substring(1).toLowerCase(Locale.ROOT))
                  .anyMatch(spelling -> Literal.holds(decision, spelling))));
    }

    public TaskRef ref() {
      return new TaskRef(processId, elementId, tenantId);
    }

    /**
     * Identifies the settings that training builds into a challenger: its inputs, outcome, limits and when-missing values. A
     * challenger keeps it and stops deciding when it changes; otherwise a limit that was tightened later would be
     * ignored. The order of the settings does not count.
     */
    public String fingerprint() {
      Map<String, String> missing = new TreeMap<>();
      whenMissing.forEach((name, value) -> missing.put(name, Literal.of(value).orElseGet(value::toString)));
      String settings = "inputs=%s outcomes=%s limits=%s when-missing=%s".formatted(new TreeSet<>(features()), new TreeSet<>(outcomes), new TreeMap<>(limits), missing);
      try {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(settings.getBytes(StandardCharsets.UTF_8)));
      } catch (NoSuchAlgorithmException e) {
        throw new IllegalStateException("Every Java platform has SHA-256", e);
      }
    }
  }

  /**
   * @param maxDepth deepest decision path; keeps learned rules readable for business reviewers
   * @param minSamplesLeaf smallest group of past decisions a rule may be based on
   * @param minTrainingDecisions decisions needed before the first challenger is trained
   * @param maxTrainingDecisions the newest decisions a challenger learns from; older ones are left out, which bounds
   *     the memory and time a training takes
   * @param holdoutFraction newest share of decisions held back to backtest a challenger
   * @param autoTrainInterval how often Understudy checks for tasks ready for their first challenger
   */
  public record Learning(
      @Min(1) @DefaultValue("5") int maxDepth,
      @Min(1) @DefaultValue("5") int minSamplesLeaf,
      @Min(10) @DefaultValue("60") int minTrainingDecisions,
      @Min(1000) @DefaultValue("50000") int maxTrainingDecisions,
      @DecimalMin("0.05") @DecimalMax("0.5") @DefaultValue("0.2") double holdoutFraction,
      @NotNull @DefaultValue("PT30S") Duration autoTrainInterval) {}

  /**
   * @param minConfidence a prediction counts as "confident" (would be automated) at or above this
   * @param agreementThreshold confident shadow predictions must agree with people at least this often
   * @param provenAgreement the agreement that must be proven: the lowest true agreement the number of checked
   *     decisions still allows, with 95% certainty. This is what makes a small sample insufficient
   * @param minRuleDecisions checked decisions each single rule needs before it may decide on its own
   * @param processCheckInterval how often Understudy checks whether another version of a graduated process was deployed
   * @param processCheckTimeout how long that check may keep failing before a graduated challenger is paused
   * @param fourEyes whether critical steps need two people: whoever graduates a challenger may not deploy it or confirm
   *     a changed process, and whoever demoted it or reviewed its evidence since may not graduate it again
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
      @DefaultValue("false") boolean fourEyes,
      @NotNull @DefaultValue("PT30S") Duration processCheckInterval,
      @NotNull @DefaultValue("PT1H") Duration processCheckTimeout) {}

  public Optional<TaskPolicy> policy(TaskRef ref) {
    return tasks.stream().filter(policy -> policy.ref().equals(ref)).findFirst();
  }

  /**
   * Identifies the model and questions behind a task's readings. Evidence is only valid for the reader it was gathered
   * with, so a challenger keeps this value and stops deciding when it changes. Null when the task reads no text.
   */
  public String readerOf(TaskRef task) {
    return policy(task).filter(policy -> !policy.readings().isEmpty())
        .map(policy -> reader.model() + "#" + Integer.toHexString(policy.readings().toString().hashCode()))
        .orElse(null);
  }

  /** The variables that hold text to read: all the read worker asks Zeebe for. */
  public List<String> textVariables() {
    List<String> names = tasks.stream()
        .flatMap(policy -> policy.readings().values().stream()).map(Reading::from).distinct().toList();
    return names.isEmpty() ? List.of(NO_VARIABLES) : names;
  }

  /** What the route worker asks Zeebe for: the decision table's result, and the inputs to check it with. */
  public List<String> routedVariables() {
    return Stream.concat(
        Stream.of(ProcessContract.VARIABLE_RESULT), tasks.stream().flatMap(policy -> policy.features().stream())).distinct().toList();
  }

  /** Every variable any policy needs: the only variables the capture worker asks Zeebe for. */
  public List<String> capturedVariables() {
    Set<String> names = new LinkedHashSet<>();
    tasks.forEach(policy -> {
      names.addAll(policy.features());
      policy.readings().values().forEach(reading -> names.add(reading.from()));
      names.addAll(policy.outcomes());
    });
    return names.isEmpty() ? List.of(NO_VARIABLES) : List.copyOf(names);
  }
}

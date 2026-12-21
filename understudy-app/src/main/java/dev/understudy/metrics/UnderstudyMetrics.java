package dev.understudy.metrics;

import dev.understudy.capture.TaskEvent.Lifecycle;
import dev.understudy.challenger.ScoredPrediction;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.TaskPolicy;
import dev.understudy.domain.TaskRef;
import dev.understudy.learning.DecisionTree.Verdict;
import dev.understudy.routing.RouteDecision;
import io.camunda.client.api.search.enums.ListenerEventType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.util.Locale;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Every counter Understudy publishes, in one place, so names, tags and their meaning stay
 * consistent and documented together (see {@code docs/09-operations.md}).
 *
 * <p>Tags are kept low-cardinality on purpose: a task is tagged with its process and element id only
 * when it has a policy (an explicit allow-list), and nothing is ever tagged by instance, task key or
 * person. Events of tasks without a policy share the {@value #UNCONFIGURED} tag value.
 */
@Component
public class UnderstudyMetrics {

  /** Process and element tag value of user tasks without a policy. */
  public static final String UNCONFIGURED = "unconfigured";

  static final String PROCESS = "process";
  static final String ELEMENT = "element";
  private static final String TENANT = "tenant";

  static final String CAPTURE_EVENTS = "understudy.capture.events";
  static final String CAPTURE_FAILURES = "understudy.capture.failures";
  static final String PREDICTIONS = "understudy.shadow.predictions";
  static final String SCORED = "understudy.shadow.scored";
  static final String ROUTES = "understudy.routes";
  static final String TRAINED = "understudy.challengers.trained";
  static final String READINGS = "understudy.readings";
  static final String GRADUATIONS = "understudy.graduations";
  static final String DEPLOYMENTS = "understudy.deployments";
  static final String DEMOTIONS = "understudy.demotions";
  static final String PROCESS_CHECK_FAILURES = "understudy.process.check.failures";
  static final String FOREIGN_JOBS = "understudy.foreign.jobs";

  /** The kind of a job that names a task whose generated process it does not come from. */
  public enum ForeignJob { CAPTURE, ROUTE, READ }

  /** Who pulled a graduated challenger back. */
  public enum Demotion {
    /** A person used the kill switch. */
    MANUAL,
    /** Agreement over the drift window fell below the demotion threshold. */
    DRIFT
  }

  private final MeterRegistry registry;
  private final UnderstudyProperties properties;

  /**
   * Registers the counters that alert rules watch at zero, so the first failure or demotion is an
   * increase Prometheus can see rather than the appearance of a new series.
   */
  public UnderstudyMetrics(MeterRegistry registry, UnderstudyProperties properties) {
    this.registry = registry;
    this.properties = properties;
    for (Lifecycle event : Lifecycle.values()) {
      captureFailures(name(event));
    }
    for (ForeignJob kind : ForeignJob.values()) {
      foreignJobs(kind);
    }
    for (TaskPolicy policy : properties.tasks()) {
      processCheckFailures(policy.ref());
      for (Demotion trigger : Demotion.values()) {
        demotions(policy.ref(), trigger);
      }
    }
  }

  /** A listener event was recorded. */
  public void captured(TaskRef task, Lifecycle event) {
    count(CAPTURE_EVENTS, "User task listener events recorded", task(task).and("event", name(event)));
  }

  /**
   * Recording a listener event failed and the task went on unobserved (fail-open). The task is not
   * tagged: the failure may be that the job names no valid task.
   */
  public void captureFailed(ListenerEventType event) {
    captureFailures(name(event)).increment();
  }

  /** The current challenger predicted a newly created task in shadow. */
  public void predicted(TaskRef task, Optional<Verdict> verdict) {
    String result = verdict.map(v -> confident(v.confidence()) ? "confident" : "low_confidence").orElse("abstained");
    count(PREDICTIONS, "Shadow predictions made for new tasks", task(task).and("result", result));
  }

  /** A shadow prediction was compared with the person's decision. */
  public void scored(TaskRef task, ScoredPrediction prediction) {
    String result = prediction.abstained() ? "abstained" : prediction.agreed() ? "agreed" : "disagreed";
    boolean confident = !prediction.abstained() && confident(prediction.confidence());
    count(SCORED, "Shadow predictions compared with the person's decision",
        task(task).and("result", result).and("confident", String.valueOf(confident)));
  }

  /** The route worker sent a case of a graduated task to the DMN or to a person. */
  public void routed(TaskRef task, RouteDecision decision) {
    count(ROUTES, "Cases of graduated tasks routed",
        task(task).and("route", name(decision.route())).and("cause", name(decision.cause())));
  }

  /** The language model was asked about a case's free text. */
  public void read(TaskRef task, boolean answered) {
    count(READINGS, "Free texts read by the language model", task(task).and("result", answered ? "answered" : "failed"));
  }

  public void trained(TaskRef task) {
    count(TRAINED, "Challengers trained", task(task));
  }

  /** A challenger was graduated, for the first time or again after a demotion. */
  public void graduated(TaskRef task) {
    count(GRADUATIONS, "Challengers graduated", task(task));
  }

  /** A graduation proposal was deployed to the cluster. */
  public void deployed(TaskRef task) {
    count(DEPLOYMENTS, "Graduation proposals deployed", task(task));
  }

  public void demoted(TaskRef task, Demotion trigger) {
    demotions(task, trigger).increment();
  }

  /** A process that was not generated for it claimed to be a task: a copy, or an attempt to feed its evidence. */
  public void foreignJob(ForeignJob kind) {
    foreignJobs(kind).increment();
  }

  /** The cluster could not be asked whether the process of a graduated task changed. */
  public void processCheckFailed(TaskRef task) {
    processCheckFailures(task).increment();
  }

  private Counter processCheckFailures(TaskRef task) {
    return counter(PROCESS_CHECK_FAILURES, "Failed checks whether the process of a graduated task changed", task(task));
  }

  private Counter foreignJobs(ForeignJob kind) {
    return counter(FOREIGN_JOBS, "Jobs naming a task whose generated process they do not come from", Tags.of("job", name(kind)));
  }

  private Counter captureFailures(String event) {
    return counter(CAPTURE_FAILURES, "User task listener events that could not be recorded (fail-open)",
        Tags.of("event", event));
  }

  private Counter demotions(TaskRef task, Demotion trigger) {
    return counter(DEMOTIONS, "Graduated challengers demoted", task(task).and("trigger", name(trigger)));
  }

  private void count(String name, String description, Tags tags) {
    counter(name, description, tags).increment();
  }

  private Counter counter(String name, String description, Tags tags) {
    return Counter.builder(name).description(description).tags(tags).register(registry);
  }

  private boolean confident(double confidence) {
    return confidence >= properties.graduation().minConfidence();
  }

  /** The task's own tags when it has a policy; a shared value otherwise, so unknown tasks add no series. */
  private Tags task(TaskRef task) {
    return properties.policy(task).isPresent() ? tags(task) : tags(UNCONFIGURED, UNCONFIGURED, UNCONFIGURED);
  }

  static Tags tags(TaskRef task) {
    return tags(task.processId(), task.elementId(), task.tenantId());
  }

  private static Tags tags(String process, String element, String tenant) {
    return Tags.of(PROCESS, process, ELEMENT, element, TENANT, tenant);
  }

  private static String name(Enum<?> value) {
    return value == null ? "none" : value.name().toLowerCase(Locale.ROOT);
  }
}

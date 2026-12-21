package dev.understudy.domain;

/**
 * Names shared between Understudy's Java code and the BPMN/DMN it generates. Changing any value
 * breaks already graduated processes, so treat them as a public, versioned contract.
 */
public final class ProcessContract {

  /** Task header carrying the {@link TaskRef} on generated elements, e.g. {@code claims:triage}. */
  public static final String HEADER_TASK = "understudy-task";

  /** Task header carrying the challenger version a generated process was built from. */
  public static final String HEADER_CHALLENGER_VERSION = "understudy-challenger";

  /** Process variable holding the DMN result: {@code {decision, confidence, rule}}. */
  public static final String VARIABLE_RESULT = "understudyResult";

  /** Process variable set by the route worker: {@link #ROUTE_AUTO} or {@link #ROUTE_HUMAN}. */
  public static final String VARIABLE_ROUTE = "understudyRoute";

  /** Local to the step that applies a decision of several variables; it never reaches the process. */
  public static final String VARIABLE_APPLIED = "understudyApplied";

  /** Route value: the learned decision stands. The generated gateway branches on it. */
  public static final String ROUTE_AUTO = "auto";

  /** Route value: a person decides. */
  public static final String ROUTE_HUMAN = "human";

  private ProcessContract() {}
}

package dev.understudy.demo;

import java.util.List;
import java.util.Map;

/** The brain of the AI credit analyst: looks at what is known and decides what to do next. */
interface CreditAnalyst {

  /** The ids of the tools in the process's ad-hoc sub-process. */
  List<String> TOOLS = List.of("credit-bureau", "sanctions-screening", "bank-statements", "loan-history");

  /**
   * @param application the process variables of the application
   * @param findings what each tool used so far returned, by tool id
   */
  Step next(Map<String, Object> application, Map<String, Map<String, Object>> findings);

  /** Either more tools to use, or the final assessment. */
  record Step(List<String> tools, Assessment assessment) {

    static Step use(String... tools) {
      return new Step(List.of(tools), null);
    }

    static Step finish(Assessment assessment) {
      return new Step(List.of(), assessment);
    }
  }

  /**
   * @param recommendation APPROVE, REFER or REJECT
   * @param risk LOW, MEDIUM or HIGH
   * @param confidence 0 to 100
   */
  record Assessment(String recommendation, String risk, int confidence, String reason, boolean sanctionsHit) {

    /** Used when the analyst cannot do its work: a person then decides without it. */
    static final Assessment UNAVAILABLE =
        new Assessment("REFER", "HIGH", 0, "The AI analyst was not available.", false);
  }
}

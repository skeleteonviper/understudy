package dev.understudy.demo;

/**
 * The outcome a claims handler picks in the "Triage claim" task.
 *
 * <p>The constant names are the exact values written to the {@code triageDecision} variable and
 * tested by the gateway conditions in {@code claim-triage.bpmn}.
 */
enum TriageDecision {
  FAST_TRACK,
  STANDARD,
  INVESTIGATE
}

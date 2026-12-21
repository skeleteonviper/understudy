package dev.understudy.evidence;

import static dev.understudy.evidence.EvidenceService.BACKTEST;
import static dev.understudy.evidence.EvidenceService.DISAGREEMENTS;
import static dev.understudy.evidence.EvidenceService.PREDICTIONS;
import static dev.understudy.evidence.EvidenceService.ROUTING;
import static dev.understudy.evidence.EvidenceService.STATUS_HISTORY;

import dev.understudy.challenger.Challenger;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.domain.Markdown;
import dev.understudy.graduation.GraduationProposal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Component;

/**
 * Renders the {@code README.md} of an evidence pack: what the challenger is, and what each file
 * and field means, so an auditor can use the pack without knowing Understudy.
 */
@Component
public class EvidenceReadme {

  public String render(
      Challenger challenger,
      String decisionFile,
      boolean graduated,
      UnderstudyProperties.Graduation thresholds,
      Instant exportedAt) {
    StringBuilder md = new StringBuilder();
    md.append("# Evidence pack: `").append(challenger.task()).append("` challenger v").append(challenger.version())
        .append("\n\n")
        .append("Exported by Understudy on ").append(exportedAt.truncatedTo(ChronoUnit.SECONDS))
        .append(". Everything Understudy recorded about this challenger version, read from one consistent ")
        .append("database snapshot.\n\n")
        .append("| | |\n|---|---|\n")
        .append("| User task | `").append(challenger.task()).append("` (process `").append(challenger.task().processId())
        .append("`, element `").append(challenger.task().elementId()).append("`) |\n")
        .append("| Challenger version | ").append(challenger.version()).append(" |\n")
        .append("| Status at export | ").append(challenger.status())
        .append(challenger.statusReason() == null ? "" : ": " + Markdown.text(challenger.statusReason())).append(" |\n")
        .append("| Trained | ").append(challenger.createdAt().truncatedTo(ChronoUnit.SECONDS)).append(", on ")
        .append(challenger.tree().trainedOn()).append(" past decisions |\n")
        .append("| DMN decision id | `").append(challenger.decisionId()).append("` |\n\n")
        .append("Thresholds configured at export (they may have differed when earlier decisions were made): ")
        .append("min-confidence ").append(thresholds.minConfidence())
        .append(", agreement-threshold ").append(thresholds.agreementThreshold())
        .append(", proven-agreement ").append(thresholds.provenAgreement())
        .append(", min-rule-decisions ").append(thresholds.minRuleDecisions())
        .append(", four-eyes ").append(thresholds.fourEyes())
        .append(", min-shadow-decisions ").append(thresholds.minShadowDecisions())
        .append(", human-sample-rate ").append(thresholds.humanSampleRate())
        .append(", demotion-threshold ").append(thresholds.demotionThreshold())
        .append(", drift-window ").append(thresholds.driftWindow()).append(".\n\n");
    files(md, decisionFile, graduated);
    fields(md);
    md.append("""
        ## Conventions

        - JSON Lines: one JSON object per line, UTF-8. An empty file means there are no rows.
        - Times are ISO-8601 in UTC.
        - Decisions (`predicted`, `humanDecision`) are JSON values with their type: `"APPROVE"`, `2500`, `true`.
        - Inputs are the allow-listed variables of the task's policy, as the person saw them. Understudy never
          stores any other variable.
        - `inputs` and `decidedBy` are `null` for old decisions of a replaced version when a retention period is set.
        - `decidedBy`, `reviewedBy` and `changedBy` are user ids: personal data. Handle the pack accordingly.
        - A prediction is confident when its `confidence` is at least min-confidence. Only confident predictions
          are ever automated, and graduation is judged on them.
        """);
    return md.toString();
  }

  private static void files(StringBuilder md, String decisionFile, boolean graduated) {
    md.append("## Files\n\n| File | Format | Content |\n|---|---|---|\n");
    if (graduated) {
      md.append("| `").append(GraduationProposal.REPORT_FILE)
          .append("` | Markdown | The graduation report as it was generated for the process owner's sign-off. |\n");
    }
    md.append("| `earlier-proposals/` | | Proposals of this version that a later one took the place of, if there were any. |\n");
    md.append("| `").append(decisionFile).append("` | DMN 1.3 XML | The rules: one rule per path of the learned decision tree, ")
        .append(graduated
            ? "exactly as generated for graduation and deployment."
            : "exported from the learned tree (this version was never graduated, so there is no `"
                + GraduationProposal.REPORT_FILE + "`).")
        .append(" |\n")
        .append("| `").append(BACKTEST).append("` | JSON | Backtest on the newest decisions it was not trained on. |\n")
        .append("| `").append(PREDICTIONS).append("` | JSON Lines | Every prediction it made in shadow mode or after ")
        .append("graduation, with the person's decision. Oldest first. |\n")
        .append("| `").append(DISAGREEMENTS).append("` | JSON Lines | The predictions a person decided otherwise. ")
        .append("Same fields. |\n")
        .append("| `").append(ROUTING).append("` | JSON Lines | The routing audit trail: every case of a process ")
        .append("built from this version, decided automatically (`AUTO`) or sent to a person (`HUMAN`). Oldest first. |\n")
        .append("| `").append(STATUS_HISTORY).append("` | JSON Lines | Every status change with its reason. Oldest first. |\n\n");
  }

  private static void fields(StringBuilder md) {
    md.append("""
        ## Fields

        `backtest.json`: `trainSize` older decisions trained on; `testSize` newest decisions scored; `agreement` on
        the test decisions it did not abstain on; `confidentCoverage` share of test decisions it was confident about;
        `confidentAgreement` agreement on exactly those. Ratios are between 0 and 1.

        `predictions.jsonl` and `disagreements.jsonl`:

        | Field | Meaning |
        |---|---|
        | `userTaskKey` | Camunda user task key |
        | `processInstanceKey` | Camunda process instance key |
        | `predictedAt` | When the task was created and the challenger predicted |
        | `inputs` | The allow-listed inputs the challenger saw |
        | `predicted` | Its decision; `null` when it abstained (an input was missing, had another type or a value never seen in training) |
        | `confidence` | 0 to 1; 0 for abstentions |
        | `ruleId` | The rule (`R1`, `R2`, ...) in the DMN that decided; `null` for abstentions |
        | `taskStatus` | `OPEN` (not decided yet), `DECIDED` or `CANCELED` |
        | `humanDecision` | What the person decided; `null` unless decided |
        | `decidedBy` | Who decided |
        | `decidedAt` | When they decided |
        | `agreed` | Whether the prediction matched the person; `null` for abstentions and undecided tasks |
        | `review` | Who was right about a confident disagreement, `PERSON` or `CHALLENGER`; `null` unless reviewed |
        | `reviewNote`, `reviewedBy`, `reviewedAt` | The reviewer's note, who they are and when they reviewed |

        `routing.jsonl`:

        | Field | Meaning |
        |---|---|
        | `processInstanceKey` | The process instance of the generated child process |
        | `route` | `AUTO`: the DMN decision stood; `HUMAN`: a person decided |
        | `reason` | Why, for example `confident, rule R3`, `audit sample` or `confidence below 0.9` |
        | `confidence` | The DMN decision's confidence; `null` when there was none |
        | `routedAt` | When the case was routed |

        A routing job that Camunda retried can appear twice for the same process instance.

        `status-history.jsonl`:

        | Field | Meaning |
        |---|---|
        | `fromStatus` | The previous status; `null` for the training that created the challenger |
        | `status` | `SHADOW`, `GRADUATED`, `DEMOTED` or `RETIRED` |
        | `reason` | Why it changed, for example the measured agreement at graduation or the reason given for a demotion |
        | `changedAt` | When it changed |
        | `changedBy` | Who changed it; `system:understudy` when Understudy did so itself |

        Status changes made before Understudy began recording them (schema version 2) are not in the history; the
        status at export above is always current.

        """);
  }
}

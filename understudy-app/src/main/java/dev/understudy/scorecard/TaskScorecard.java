package dev.understudy.scorecard;

import dev.understudy.challenger.AgreementStats;
import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.Challenger.Pause;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.challenger.Readiness;
import dev.understudy.domain.TaskRef;
import dev.understudy.learning.Backtest;
import dev.understudy.routing.Route;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Everything a process owner needs to judge one user task at a glance: how much work it is, how far
 * its challenger has come and what happens next. It is a read model for the API and dashboard; the
 * rules behind every number live in the services that produce it.
 *
 * @param task the user task
 * @param configured whether a policy lets Understudy learn from the task
 * @param stage where the task is on its way to graduation
 * @param volume how many tasks people have handled and how long they take
 * @param challenger the current challenger, or null before the first one is trained
 * @param live agreement over every shadow and audit decision of the challenger, or null without one
 * @param recent agreement over the drift window, only once the challenger has been graduated
 * @param routing how graduated cases were routed
 * @param readiness what still blocks graduation, or null without a challenger
 * @param nextStep one line telling people what happens next
 */
public record TaskScorecard(
    TaskRef task,
    boolean configured,
    Stage stage,
    Volume volume,
    ChallengerView challenger,
    Agreement live,
    Agreement recent,
    Routing routing,
    Readiness readiness,
    String nextStep) {

  /** The steps from a person deciding every case to a graduated decision. */
  public enum Stage {
    /** Observed, but no policy: Understudy counts it and learns nothing. */
    NOT_CONFIGURED,
    /** Recording decisions until there are enough to train the first challenger. */
    COLLECTING,
    /** A challenger predicts silently next to people. */
    SHADOW,
    /** The shadow challenger has met every graduation threshold. */
    READY,
    /** Confident cases are decided by the learned decision. */
    GRADUATED,
    /** Graduated, but the process changed: people decide until an operator confirms the new version. */
    PAUSED,
    /** Pulled back: people decide every case again. */
    DEMOTED
  }

  /**
   * @param medianHandlingSeconds median time people took on their recent decisions, or null before any
   */
  public record Volume(long open, long decided, long canceled, Long medianHandlingSeconds) {}

  /**
   * One challenger version as people see it.
   *
   * @param trainedOn past decisions it was learned from
   * @param rules how many readable rules it consists of
   * @param features the inputs it actually uses
   * @param backtest how it did on the newest decisions it never saw
   * @param learnFrom the date its training data starts at, or null when it learned from every decision
   * @param pause why it may not decide although it is graduated, or null
   */
  public record ChallengerView(
      int version,
      ChallengerStatus status,
      String statusReason,
      int trainedOn,
      int rules,
      List<String> features,
      Backtest backtest,
      Instant createdAt,
      Instant statusChangedAt,
      Instant learnFrom,
      Pause pause) {

    public static ChallengerView of(Challenger challenger) {
      return new ChallengerView(
          challenger.version(),
          challenger.status(),
          challenger.statusReason(),
          challenger.tree().trainedOn(),
          challenger.tree().leaves().size(),
          List.copyOf(challenger.tree().features().keySet()),
          challenger.backtest(),
          challenger.createdAt(),
          challenger.statusChangedAt(),
          challenger.learnFrom(),
          challenger.pause());
    }
  }

  /**
   * {@link AgreementStats} with its ratios spelled out, since the API serialises data, not methods.
   *
   * @param coverage share of decided cases the challenger was confident about: the expected automation rate
   */
  public record Agreement(
      long scored,
      long abstained,
      long agreed,
      long confident,
      long confidentAgreed,
      double agreement,
      double confidentAgreement,
      double provenAgreement,
      double coverage) {

    public static Agreement of(AgreementStats stats) {
      return new Agreement(
          stats.scored(),
          stats.abstained(),
          stats.agreed(),
          stats.confident(),
          stats.confidentAgreed(),
          stats.agreement(),
          stats.confidentAgreement(),
          stats.provenAgreement(),
          stats.coverage());
    }
  }

  /**
   * @param automationRate share of routed cases the learned decision decided
   */
  public record Routing(long auto, long human, double automationRate) {

    public static Routing of(Map<Route, Long> counts) {
      long auto = counts.getOrDefault(Route.AUTO, 0L);
      long human = counts.getOrDefault(Route.HUMAN, 0L);
      long total = auto + human;
      return new Routing(auto, human, total == 0 ? 0 : (double) auto / total);
    }

    public long total() {
      return auto + human;
    }
  }
}

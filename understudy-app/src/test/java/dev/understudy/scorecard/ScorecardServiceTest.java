package dev.understudy.scorecard;

import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.understudy.capture.ObservationRepository;
import dev.understudy.capture.ObservationRepository.Volume;
import dev.understudy.challenger.AgreementStats;
import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.challenger.Disagreement;
import dev.understudy.challenger.Readiness;
import dev.understudy.domain.NotFoundException;
import dev.understudy.domain.TaskRef;
import dev.understudy.routing.Route;
import dev.understudy.routing.RoutingService;
import dev.understudy.scorecard.TaskScorecard.Stage;
import dev.understudy.support.Fixtures;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Which stage a task is in and what the dashboard tells people to do next. */
class ScorecardServiceTest {

  private static final TaskRef UNCONFIGURED = new TaskRef("onboarding", "review-documents");
  private static final String BLOCKER = "needs 4 more confident shadow decisions (6 of 10)";

  private final ObservationRepository observations = mock(ObservationRepository.class);
  private final ChallengerService challengers = mock(ChallengerService.class);
  private final RoutingService routing = mock(RoutingService.class);
  private final ScorecardService service =
      new ScorecardService(observations, challengers, routing, Fixtures.properties());

  @BeforeEach
  void noRoutingYet() {
    when(routing.counts(any())).thenReturn(Map.of(Route.AUTO, 0L, Route.HUMAN, 0L));
    when(challengers.current(any())).thenReturn(Optional.empty());
  }

  @Test
  void collectingCountsTowardsTheFirstChallenger() {
    when(observations.volumes()).thenReturn(Map.of(TASK, new Volume(2, 7, 1)));
    when(observations.countDecided(TASK, null)).thenReturn(7L);
    when(observations.recentHandlingTimes(TASK, ScorecardService.HANDLING_TIME_SAMPLE))
        .thenReturn(List.of(Duration.ofMinutes(1), Duration.ofMinutes(3), Duration.ofMinutes(2)));

    TaskScorecard scorecard = service.all().getFirst();

    assertThat(scorecard.stage()).isEqualTo(Stage.COLLECTING);
    assertThat(scorecard.configured()).isTrue();
    assertThat(scorecard.volume()).isEqualTo(new TaskScorecard.Volume(2, 7, 1, 120L));
    assertThat(scorecard.challenger()).isNull();
    assertThat(scorecard.readiness()).isNull();
    assertThat(scorecard.nextStep()).isEqualTo("Collecting decisions: 7 of 10 needed to train");
  }

  @Test
  void enoughDecisionsMeanTheFirstChallengerIsAboutToBeTrained() {
    when(observations.volumes()).thenReturn(Map.of(TASK, new Volume(0, 12, 0)));
    when(observations.countDecided(TASK, null)).thenReturn(12L);

    assertThat(service.all().getFirst().nextStep()).isEqualTo("Training the first challenger: 12 decisions collected");
  }

  @Test
  void medianOfAnEvenSampleIsTheMeanOfTheMiddleTwo() {
    when(observations.volumes()).thenReturn(Map.of(TASK, new Volume(0, 4, 0)));
    when(observations.recentHandlingTimes(TASK, ScorecardService.HANDLING_TIME_SAMPLE)).thenReturn(List.of(
        Duration.ofSeconds(40), Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofSeconds(20)));

    assertThat(service.all().getFirst().volume().medianHandlingSeconds()).isEqualTo(25L);
  }

  @Test
  void tasksWithoutDecisionsHaveNoHandlingTime() {
    when(observations.volumes()).thenReturn(Map.of());

    assertThat(service.all().getFirst().volume()).isEqualTo(new TaskScorecard.Volume(0, 0, 0, null));
    verify(observations, never()).recentHandlingTimes(any(), anyInt());
  }

  @Test
  void configuredTasksComeFirstThenTheBusiestOnes() {
    TaskRef busy = new TaskRef("claims", "approve-payout");
    when(observations.volumes()).thenReturn(Map.of(
        TASK, new Volume(0, 3, 0), UNCONFIGURED, new Volume(0, 500, 0), busy, new Volume(0, 900, 0)));

    List<TaskScorecard> all = service.all();

    assertThat(all).extracting(TaskScorecard::task).containsExactly(TASK, busy, UNCONFIGURED);
    assertThat(all.get(1).stage()).isEqualTo(Stage.NOT_CONFIGURED);
    assertThat(all.get(1).nextStep()).isEqualTo("Not configured: add a policy for this task to start learning");
  }

  @Test
  void shadowNamesWhatStillBlocksGraduation() {
    Challenger challenger = withChallenger(ChallengerStatus.SHADOW, Readiness.of(List.of(BLOCKER)));
    when(challengers.liveStats(challenger)).thenReturn(new AgreementStats(8, 1, 6, 6, 6));

    TaskScorecard scorecard = service.all().getFirst();

    assertThat(scorecard.stage()).isEqualTo(Stage.SHADOW);
    assertThat(scorecard.nextStep()).isEqualTo("In shadow: " + BLOCKER);
    assertThat(scorecard.live().confidentAgreement()).isEqualTo(1.0);
    assertThat(scorecard.live().coverage()).isEqualTo(0.75);
    assertThat(scorecard.recent()).isNull();
    assertThat(scorecard.challenger().rules()).isEqualTo(2);
    verify(challengers, never()).recentStats(any());
  }

  @Test
  void aShadowChallengerWithoutBlockersIsReady() {
    withChallenger(ChallengerStatus.SHADOW, Readiness.of(List.of()));

    TaskScorecard scorecard = service.all().getFirst();

    assertThat(scorecard.stage()).isEqualTo(Stage.READY);
    assertThat(scorecard.nextStep()).isEqualTo("Ready to graduate");
  }

  @Test
  void graduatedReportsTheMeasuredAutomationRateAndTheDriftWindow() {
    Challenger challenger = withChallenger(ChallengerStatus.GRADUATED, Readiness.of(List.of("challenger is GRADUATED")));
    when(challengers.recentStats(challenger)).thenReturn(new AgreementStats(10, 0, 9, 10, 9));
    when(routing.counts(TASK)).thenReturn(Map.of(Route.AUTO, 81L, Route.HUMAN, 19L));

    TaskScorecard scorecard = service.all().getFirst();

    assertThat(scorecard.stage()).isEqualTo(Stage.GRADUATED);
    assertThat(scorecard.nextStep()).isEqualTo("Graduated: 81% automated");
    assertThat(scorecard.routing().automationRate()).isEqualTo(0.81);
    assertThat(scorecard.recent().confidentAgreement()).isEqualTo(0.9);
  }

  @Test
  void graduatedWithoutRoutedCasesAsksForDeployment() {
    withChallenger(ChallengerStatus.GRADUATED, Readiness.of(List.of("challenger is GRADUATED")));

    assertThat(service.all().getFirst().nextStep()).isEqualTo("Graduated: deploy the generated models to start automating");
  }

  @Test
  void demotedShowsWhy() {
    Instant now = Instant.now();
    Challenger demoted = new Challenger(1, TASK, 1, ChallengerStatus.DEMOTED, "drift: agreement fell to 80.0%",
        Fixtures.tree(), Fixtures.challenger(1, ChallengerStatus.DEMOTED).backtest(), null, now, now, null, null, null);
    when(challengers.current(TASK)).thenReturn(Optional.of(demoted));
    when(challengers.readiness(demoted)).thenReturn(Readiness.of(List.of()));
    when(challengers.liveStats(demoted)).thenReturn(AgreementStats.NONE);
    when(challengers.recentStats(demoted)).thenReturn(AgreementStats.NONE);

    TaskScorecard scorecard = service.all().getFirst();

    assertThat(scorecard.stage()).isEqualTo(Stage.DEMOTED);
    assertThat(scorecard.nextStep()).isEqualTo("Demoted: drift: agreement fell to 80.0%");
  }

  @Test
  void detailAddsRulesThresholdsAndDisagreements() {
    Challenger challenger = withChallenger(ChallengerStatus.SHADOW, Readiness.of(List.of(BLOCKER)));
    Disagreement disagreement = new Disagreement(
        5, Map.of("claimAmount", 900), Fixtures.REVIEW, "anna", Fixtures.APPROVE, 0.95, "R1", Instant.now(), null, null);
    when(challengers.disagreements(challenger, ScorecardService.DISAGREEMENT_LIMIT)).thenReturn(List.of(disagreement));

    TaskDetail detail = service.detail(TASK);

    assertThat(detail.scorecard().stage()).isEqualTo(Stage.SHADOW);
    assertThat(detail.policy().outcome()).isEqualTo(Fixtures.OUTCOME);
    assertThat(detail.thresholds()).isEqualTo(Fixtures.GRADUATION);
    assertThat(detail.minTrainingDecisions()).isEqualTo(10);
    assertThat(detail.rules().rules()).extracting(rule -> rule.id()).containsExactly("R1", "R2");
    assertThat(detail.disagreements()).containsExactly(disagreement);
  }

  @Test
  void detailOfAnUnknownTaskIsNotFound() {
    when(observations.volumes()).thenReturn(Map.of());

    assertThatThrownBy(() -> service.detail(UNCONFIGURED)).isInstanceOf(NotFoundException.class);
  }

  @Test
  void detailOfAnObservedTaskWithoutPolicyHasNoChallengerData() {
    when(observations.volumes()).thenReturn(Map.of(UNCONFIGURED, new Volume(3, 0, 0)));

    TaskDetail detail = service.detail(UNCONFIGURED);

    assertThat(detail.scorecard().stage()).isEqualTo(Stage.NOT_CONFIGURED);
    assertThat(detail.policy()).isNull();
    assertThat(detail.rules()).isNull();
    assertThat(detail.disagreements()).isEmpty();
  }

  private Challenger withChallenger(ChallengerStatus status, Readiness readiness) {
    Challenger challenger = Fixtures.challenger(1, status);
    when(challengers.current(TASK)).thenReturn(Optional.of(challenger));
    when(challengers.readiness(challenger)).thenReturn(readiness);
    when(challengers.liveStats(challenger)).thenReturn(new AgreementStats(10, 0, 9, 8, 8));
    when(challengers.recentStats(challenger)).thenReturn(AgreementStats.NONE);
    when(observations.volumes()).thenReturn(Map.of(TASK, new Volume(0, 30, 0)));
    return challenger;
  }
}

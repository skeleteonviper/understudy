package dev.understudy.challenger;

import static dev.understudy.support.Fixtures.APPROVE;
import static dev.understudy.support.Fixtures.REVIEW;
import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.understudy.learning.DecisionTree.Verdict;
import dev.understudy.support.Fixtures;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ShadowServiceTest {

  private static final long KEY = 42L;
  private static final ScoredPrediction AGREED = new ScoredPrediction(APPROVE, 0.95, APPROVE);

  private final ChallengerService challengers = mock(ChallengerService.class);
  private final PredictionRepository predictions = mock(PredictionRepository.class);
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final ShadowService shadow =
      new ShadowService(challengers, predictions, Fixtures.properties(), Fixtures.metrics(registry));

  @Test
  void storesTheCurrentChallengersPrediction() {
    Challenger challenger = Fixtures.challenger(1, ChallengerStatus.SHADOW);
    when(challengers.current(TASK)).thenReturn(Optional.of(challenger));

    shadow.predict(TASK, KEY, Map.of("claimAmount", 500));

    verify(predictions).save(KEY, challenger.id(), Optional.of(new Verdict(APPROVE, 0.95, "R1")));
  }

  @Test
  void countsEachPredictionOnceByConfidence() {
    Challenger challenger = Fixtures.challenger(1, ChallengerStatus.SHADOW);
    when(challengers.current(TASK)).thenReturn(Optional.of(challenger));
    when(predictions.save(eq(KEY), eq(challenger.id()), any())).thenReturn(true, true, true, false);

    shadow.predict(TASK, KEY, Map.of("claimAmount", 500));
    shadow.predict(TASK, KEY, Map.of("claimAmount", 5000));
    shadow.predict(TASK, KEY, Map.of());
    shadow.predict(TASK, KEY, Map.of("claimAmount", 500)); // redelivered

    assertThat(count("understudy.shadow.predictions", "result", "confident")).isEqualTo(1);
    assertThat(count("understudy.shadow.predictions", "result", "low_confidence")).isEqualTo(1);
    assertThat(count("understudy.shadow.predictions", "result", "abstained")).isEqualTo(1);
  }

  @Test
  void countsAgreementsDisagreementsAndAbstentions() {
    when(predictions.score(KEY, APPROVE)).thenReturn(List.of(
        AGREED, new ScoredPrediction(REVIEW, 0.6, APPROVE), new ScoredPrediction(null, 0, APPROVE)));

    shadow.score(TASK, KEY, APPROVE);

    assertThat(count("understudy.shadow.scored", "result", "agreed", "confident", "true")).isEqualTo(1);
    assertThat(count("understudy.shadow.scored", "result", "disagreed", "confident", "false")).isEqualTo(1);
    assertThat(count("understudy.shadow.scored", "result", "abstained", "confident", "false")).isEqualTo(1);
  }

  @Test
  void storesAnAbstentionWhenAnInputIsMissing() {
    Challenger challenger = Fixtures.challenger(1, ChallengerStatus.SHADOW);
    when(challengers.current(TASK)).thenReturn(Optional.of(challenger));

    shadow.predict(TASK, KEY, Map.of());

    verify(predictions).save(KEY, challenger.id(), Optional.empty());
  }

  @Test
  void demotesAGraduatedChallengerWhoseFullDriftWindowFallsBelowTheThreshold() {
    graduatedWithRecent(new AgreementStats(10, 0, 8, 10, 8));

    shadow.score(TASK, KEY, APPROVE);

    verify(challengers).demote(eq(TASK), eq("drift: agreement on the last 10 audited decisions was 80.0%,"
        + " below the 90.0% demotion threshold"));
    assertThat(count("understudy.demotions", "trigger", "drift")).isEqualTo(1);
  }

  @Test
  void keepsAGraduatedChallengerWhileTheDriftWindowIsNotFull() {
    graduatedWithRecent(new AgreementStats(9, 0, 0, 9, 0));

    shadow.score(TASK, KEY, APPROVE);

    verify(challengers, never()).demote(any(), anyString());
  }

  @Test
  void keepsAGraduatedChallengerAtTheThreshold() {
    graduatedWithRecent(new AgreementStats(10, 0, 9, 10, 9));

    shadow.score(TASK, KEY, APPROVE);

    verify(challengers, never()).demote(any(), anyString());
  }

  @Test
  void neverJudgesDriftOfAChallengerThatIsNotGraduated() {
    when(predictions.score(KEY, APPROVE)).thenReturn(List.of(AGREED));
    when(challengers.current(TASK)).thenReturn(Optional.of(Fixtures.challenger(1, ChallengerStatus.SHADOW)));

    shadow.score(TASK, KEY, APPROVE);

    verify(challengers, never()).recentStats(any());
  }

  @Test
  void doesNothingMoreWhenNoPredictionWasScored() {
    when(predictions.score(KEY, APPROVE)).thenReturn(List.of());

    shadow.score(TASK, KEY, APPROVE);

    verify(challengers, never()).current(any());
    assertThat(registry.find("understudy.shadow.scored").counters()).isEmpty();
  }

  private void graduatedWithRecent(AgreementStats recent) {
    Challenger graduated = Fixtures.challenger(1, ChallengerStatus.GRADUATED);
    when(predictions.score(KEY, APPROVE)).thenReturn(List.of(AGREED));
    when(challengers.current(TASK)).thenReturn(Optional.of(graduated));
    when(challengers.recentStats(graduated)).thenReturn(recent);
  }

  private double count(String name, String... tags) {
    return registry.get(name).tags(tags).counter().count();
  }
}

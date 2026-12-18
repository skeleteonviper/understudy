package dev.understudy.challenger;

import static dev.understudy.support.Fixtures.APPROVE;
import static dev.understudy.support.Fixtures.TASK;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.understudy.learning.DecisionTree.Verdict;
import dev.understudy.support.Fixtures;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ShadowServiceTest {

  private static final long KEY = 42L;

  private final ChallengerService challengers = mock(ChallengerService.class);
  private final PredictionRepository predictions = mock(PredictionRepository.class);
  private final ShadowService shadow = new ShadowService(challengers, predictions, Fixtures.properties());

  @Test
  void storesTheCurrentChallengersPrediction() {
    Challenger challenger = Fixtures.challenger(1, ChallengerStatus.SHADOW);
    when(challengers.current(TASK)).thenReturn(Optional.of(challenger));

    shadow.predict(TASK, KEY, Map.of("claimAmount", 500));

    verify(predictions).save(KEY, challenger.id(), Optional.of(new Verdict(APPROVE, 0.95, "R1")));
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
    when(predictions.score(KEY, APPROVE)).thenReturn(1);
    when(challengers.current(TASK)).thenReturn(Optional.of(Fixtures.challenger(1, ChallengerStatus.SHADOW)));

    shadow.score(TASK, KEY, APPROVE);

    verify(challengers, never()).recentStats(any());
  }

  @Test
  void doesNothingMoreWhenNoPredictionWasScored() {
    when(predictions.score(KEY, APPROVE)).thenReturn(0);

    shadow.score(TASK, KEY, APPROVE);

    verify(challengers, never()).current(any());
  }

  private void graduatedWithRecent(AgreementStats recent) {
    Challenger graduated = Fixtures.challenger(1, ChallengerStatus.GRADUATED);
    when(predictions.score(KEY, APPROVE)).thenReturn(1);
    when(challengers.current(TASK)).thenReturn(Optional.of(graduated));
    when(challengers.recentStats(graduated)).thenReturn(recent);
  }
}

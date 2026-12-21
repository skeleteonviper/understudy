package dev.understudy.capture;

import static dev.understudy.support.Fixtures.APPROVE;
import static dev.understudy.support.Fixtures.OUTCOME;
import static dev.understudy.support.Fixtures.TASK;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.understudy.capture.TaskEvent.Lifecycle;
import dev.understudy.challenger.ShadowService;
import dev.understudy.domain.TaskRef;
import dev.understudy.support.Fixtures;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CaptureServiceTest {

  private static final long KEY = 42L;
  private static final Map<String, Object> VARIABLES =
      Map.of("claimAmount", 500, "claimType", "GLASS", "customerName", "Jane Doe", OUTCOME, "APPROVE");

  private final ObservationRepository observations = mock(ObservationRepository.class);
  private final ShadowService shadow = mock(ShadowService.class);
  private final CaptureService capture = new CaptureService(
      observations, mock(PendingTextRepository.class), shadow, Fixtures.properties());

  @Test
  void aCreatedTaskIsOpenedWithOnlyItsAllowListedInputsAndPredictedInShadow() {
    TaskEvent event = event(Lifecycle.CREATING, TASK, VARIABLES);
    Map<String, Object> inputs = Map.of("claimAmount", 500, "claimType", "GLASS");
    when(observations.open(event, inputs)).thenReturn(true);

    capture.record(event);

    verify(shadow).predict(TASK, KEY, inputs);
  }

  @Test
  void aRedeliveredCreationIsNotPredictedTwice() {
    when(observations.open(any(), anyMap())).thenReturn(false);

    capture.record(event(Lifecycle.CREATING, TASK, VARIABLES));

    verifyNoInteractions(shadow);
  }

  @Test
  void aTaskWithoutPolicyIsRecordedWithoutAnyVariables() {
    TaskEvent event = event(Lifecycle.CREATING, new TaskRef("onboarding", "review-documents"), VARIABLES);
    when(observations.open(event, Map.of())).thenReturn(true);

    capture.record(event);

    verify(observations).open(event, Map.of());
    verifyNoInteractions(shadow);
  }

  @Test
  void aCompletedTaskWithoutPolicyDoesNotSayWhoDecided() {
    TaskRef other = new TaskRef("onboarding", "review-documents");
    capture.record(new TaskEvent(Lifecycle.COMPLETING, other, KEY, 7L, "dana", VARIABLES, Instant.EPOCH));

    verify(observations).decide(
        new TaskEvent(Lifecycle.COMPLETING, other, KEY, 7L, null, VARIABLES, Instant.EPOCH), Map.of(), null);
  }

  @Test
  void aCompletedTaskRecordsTheDecisionAsLiteralAndScoresTheShadowPrediction() {
    TaskEvent event = event(Lifecycle.COMPLETING, TASK, VARIABLES);

    capture.record(event);

    verify(observations).decide(event, Map.of("claimAmount", 500, "claimType", "GLASS"), APPROVE);
    verify(shadow).score(TASK, KEY, APPROVE);
  }

  @Test
  void aCompletionWithoutAScalarDecisionIsRecordedButNotScored() {
    TaskEvent event = event(Lifecycle.COMPLETING, TASK, Map.of("claimAmount", 500, OUTCOME, List.of("APPROVE")));

    capture.record(event);

    verify(observations).decide(eq(event), eq(Map.of("claimAmount", 500)), isNull());
    verify(shadow, never()).score(any(), eq(KEY), any());
  }

  @Test
  void aCanceledTaskIsClosed() {
    TaskEvent event = event(Lifecycle.CANCELING, TASK, Map.of());

    capture.record(event);

    verify(observations).cancel(event);
    verifyNoInteractions(shadow);
  }

  private static TaskEvent event(Lifecycle lifecycle, TaskRef task, Map<String, Object> variables) {
    return new TaskEvent(lifecycle, task, KEY, 7L, "dana", variables, Instant.now());
  }
}

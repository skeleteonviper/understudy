package dev.understudy.jobs;

import io.camunda.client.api.command.ClientException;
import io.camunda.client.api.command.FinalCommandStep;
import io.camunda.client.api.command.ProblemException;
import io.camunda.client.api.response.ActivatedJob;
import io.camunda.client.api.worker.JobClient;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gives Camunda the answer to a job a person or a case is waiting for.
 *
 * <p>An overloaded cluster may refuse it. It is then tried again shortly without using up a retry: running out of them
 * would turn a busy minute into incidents. If that is refused as well, the job comes back after its timeout. Every
 * handler can therefore see the same job twice. An answer the cluster rejects for good uses up the retries as usual and
 * ends in an incident that says why; one for a job that is gone is dropped.
 */
public final class JobAnswer {

  private static final Logger log = LoggerFactory.getLogger(JobAnswer.class);
  private static final Duration TRY_AGAIN = Duration.ofSeconds(1);

  private static final int NOT_FOUND = 404;
  private static final int REQUEST_TIMEOUT = 408;
  private static final int CONFLICT = 409;
  private static final int TOO_MANY_REQUESTS = 429;

  private JobAnswer() {}

  public static void send(JobClient client, ActivatedJob job, FinalCommandStep<?> answer) {
    try {
      answer.send().join();
    } catch (ClientException e) {
      if (e instanceof ProblemException problem && (problem.code() == NOT_FOUND || problem.code() == CONFLICT)) {
        log.info("{} job {} no longer waits for an answer: {}", job.getType(), job.getKey(), e.getMessage());
        return;
      }
      if (e instanceof ProblemException problem && problem.code() / 100 == 4 && problem.code() != TOO_MANY_REQUESTS
          && problem.code() != REQUEST_TIMEOUT) {
        throw e;
      }
      log.warn("Camunda did not take the answer to {} job {}; trying again: {}", job.getType(), job.getKey(), e.getMessage());
      client.newFailCommand(job)
          .retries(job.getRetries())
          .retryBackoff(TRY_AGAIN)
          .errorMessage("Camunda did not take Understudy's answer")
          .send();
    }
  }
}

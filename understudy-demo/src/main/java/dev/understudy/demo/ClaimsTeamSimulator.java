package dev.understudy.demo;

import static java.util.Objects.requireNonNull;

import io.camunda.client.api.command.ClientException;
import io.camunda.client.api.search.response.UserTask;
import java.time.Duration;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/**
 * Plays the claims team: starts a batch of claims, then works the "Triage claim" tasks the way
 * people do in Tasklist (pick up, decide, complete) until every claim has been triaged or no work
 * has appeared for {@link DemoProperties#idleTimeout()}.
 *
 * <p>Decisions are made from the task's own variables, read back from Camunda, rather than from
 * the claims this run generated. That is what a person sees on the form, and it is the only
 * option that also works for tasks this run did not start: the human fallback copy of a task
 * after Understudy graduates it lives in another process instance, and tasks may be left over
 * from an earlier run.
 *
 * <p>Tasks assigned to someone outside the simulated team are left alone, so a presenter can pick
 * up a claim in Tasklist and decide it live while the simulation runs.
 */
final class ClaimsTeamSimulator implements ApplicationRunner {

  private static final Logger LOG = LoggerFactory.getLogger(ClaimsTeamSimulator.class);

  private final DemoProperties properties;
  private final ClaimGenerator claims;
  private final ClaimsTeam team;
  private final TriageTaskGateway gateway;

  ClaimsTeamSimulator(
      DemoProperties properties,
      ClaimGenerator claims,
      ClaimsTeam team,
      TriageTaskGateway gateway) {
    this.properties = requireNonNull(properties, "properties");
    this.claims = requireNonNull(claims, "claims");
    this.team = requireNonNull(team, "team");
    this.gateway = requireNonNull(gateway, "gateway");
  }

  @Override
  public void run(ApplicationArguments args) {
    LOG.info(
        "Claims team {} starts with {} claims (noise {}, drift {}, seed {})",
        properties.handlers(),
        properties.claims(),
        properties.noise(),
        properties.drift(),
        properties.seed());
    long startedAt = System.nanoTime();
    Set<String> pending = startClaims();
    Tally tally = workUntilDone(pending);
    LOG.info(
        "Claims team finished in {} s: {}/{} claims triaged, decisions {}, "
            + "{} deviated from policy, {} tasks not started by this run, {} tasks failed",
        Duration.ofNanos(System.nanoTime() - startedAt).toSeconds(),
        properties.claims() - pending.size(),
        properties.claims(),
        tally.decisions,
        tally.deviated,
        tally.foreign,
        tally.failed);
    if (!pending.isEmpty()) {
      LOG.warn(
          "{} claims never reached the team within {}. Graduated claims are decided by "
              + "Understudy and skip the team; if no task appeared at all, check that Understudy "
              + "is running, because the global listener 'understudy-capture' keeps each new "
              + "task in CREATING until it is observed.",
          pending.size(),
          properties.idleTimeout());
    }
  }

  private Set<String> startClaims() {
    Set<String> pending = new HashSet<>();
    for (int i = 0; i < properties.claims(); i++) {
      Claim claim = claims.next();
      long processInstanceKey = gateway.startClaim(claim);
      pending.add(claim.claimId());
      LOG.debug("Started claim {} as process instance {}", claim.claimId(), processInstanceKey);
    }
    LOG.info("Started {} claims", pending.size());
    return pending;
  }

  /**
   * Polls for open triage tasks and works them. Removes each triaged claim from {@code pending}.
   */
  private Tally workUntilDone(Set<String> pending) {
    Tally tally = new Tally();
    Set<Long> settled = new HashSet<>();
    long idleSince = System.nanoTime();
    while (!pending.isEmpty()) {
      boolean progressed = false;
      for (UserTask task : gateway.openTriageTasks()) {
        if (settled.contains(task.getUserTaskKey())) {
          continue; // the search index has not caught up with our completion yet
        }
        progressed |= work(task, pending, settled, tally);
      }
      if (progressed) {
        idleSince = System.nanoTime();
      } else if (Duration.ofNanos(System.nanoTime() - idleSince).compareTo(properties.idleTimeout())
          >= 0) {
        LOG.warn("No triage task appeared for {}; stopping", properties.idleTimeout());
        break;
      } else if (!pause(properties.pollInterval())) {
        LOG.warn("Interrupted; stopping");
        break;
      }
    }
    return tally;
  }

  /**
   * Works one task. Returns {@code true} if the task was completed. Tasks that cannot be worked
   * are settled (skipped for the rest of the run) so one bad task cannot stall the team.
   */
  private boolean work(UserTask task, Set<String> pending, Set<Long> settled, Tally tally) {
    long key = task.getUserTaskKey();
    String assignee = task.getAssignee();
    if (assignee != null && !team.isMember(assignee)) {
      LOG.info("Leaving task {} to {}, who picked it up outside the simulation", key, assignee);
      settled.add(key);
      return false;
    }
    try {
      Optional<Claim> claim = gateway.readClaim(key);
      if (claim.isEmpty()) {
        LOG.debug("Variables of task {} are not searchable yet; retrying on the next poll", key);
        return false;
      }
      ClaimsTeam.Verdict verdict = team.triage(claim.get());
      if (!verdict.handler().equals(assignee)) {
        gateway.assign(key, verdict.handler());
      }
      gateway.complete(key, verdict.decision());
      settled.add(key);
      tally.record(verdict, pending.remove(claim.get().claimId()));
      LOG.info(
          "{} triaged {} ({} {}, {} customer, {} prior claims, policy {} months) as {}{}",
          verdict.handler(),
          claim.get().claimId(),
          claim.get().claimType().variableValue(),
          claim.get().claimAmount(),
          claim.get().customerTier().variableValue(),
          claim.get().priorClaims(),
          claim.get().policyAgeMonths(),
          verdict.decision(),
          verdict.deviated() ? " (deviates from policy)" : "");
      return true;
    } catch (ClientException | IllegalArgumentException e) {
      settled.add(key);
      tally.failed++;
      LOG.warn("Giving up on task {}: {}", key, e.getMessage());
      return false;
    }
  }

  /** Sleeps for {@code duration}; returns {@code false} if the thread was interrupted. */
  private static boolean pause(Duration duration) {
    try {
      Thread.sleep(duration);
      return true;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  /** Running totals for the end-of-run summary. Confined to the runner thread. */
  private static final class Tally {
    private final Map<TriageDecision, Integer> decisions = new EnumMap<>(TriageDecision.class);
    private int deviated;
    private int foreign;
    private int failed;

    void record(ClaimsTeam.Verdict verdict, boolean ownClaim) {
      decisions.merge(verdict.decision(), 1, Integer::sum);
      if (verdict.deviated()) {
        deviated++;
      }
      if (!ownClaim) {
        foreign++;
      }
    }
  }
}

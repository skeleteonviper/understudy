package dev.understudy.demo;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the claims team simulation, bound from {@code demo.*}.
 *
 * <p>Every value can be overridden on the command line, e.g. {@code --demo.claims=50
 * --demo.drift=true}, so one build serves the whole demo storyline (learn, graduate, drift).
 *
 * @param story which demo to play: {@code claims}, {@code loans} with an AI agent in the process, or {@code issues}
 *     with live GitHub issues
 * @param claims number of claims or loan applications (process instances) to start
 * @param noise probability (0-1) that a handler deviates from the team policy
 * @param drift whether the team follows the newer policy (young policies are investigated)
 * @param seed seed for claim generation and team behaviour, for reproducible runs
 * @param handlers user ids of the simulated claims handlers
 * @param pollInterval pause between task searches when there is no work
 * @param idleTimeout stop when no triage task has appeared for this long
 * @param maxAttempts attempts per Camunda API call when the cluster is temporarily unavailable
 */
@ConfigurationProperties("demo")
public record DemoProperties(
    @DefaultValue("300") int claims,
    @DefaultValue("0.03") double noise,
    @DefaultValue("false") boolean drift,
    @DefaultValue("42") long seed,
    @DefaultValue({"alice", "bob", "chandra", "dmitri"}) List<String> handlers,
    @DefaultValue("500ms") Duration pollInterval,
    @DefaultValue("60s") Duration idleTimeout,
    @DefaultValue("5") int maxAttempts,
    @DefaultValue("claims") String story,
    @DefaultValue Ai ai,
    @DefaultValue Issues issues) {

  /**
   * A language model with an OpenAI-compatible API for the AI analyst of the loans story; without a URL a scripted
   * stand-in plays it.
   */
  public record Ai(@DefaultValue("") String url, @DefaultValue("") String model, @DefaultValue("") String apiKey,
      @DefaultValue("") String reasoningEffort) {

    /** Never prints the key. */
    @Override
    public String toString() {
      return "Ai[url=%s, model=%s]".formatted(url, model);
    }
  }

  /**
   * The public GitHub project of the issues story.
   *
   * @param repository owner and name of the project; its labels must follow the scheme of the Spring projects
   * @param since go through issues opened since then
   * @param parallel past issues in the process at the same time
   * @param live whether to follow the project for new issues and decisions until stopped
   * @param lookEvery how often to look; GitHub allows 60 anonymous requests an hour
   */
  public record Issues(@DefaultValue("spring-projects/spring-boot") String repository,
      @DefaultValue("2026-07-01T00:00:00Z") Instant since, @DefaultValue("3") int parallel,
      @DefaultValue("true") boolean live, @DefaultValue("3m") Duration lookEvery) {

    public Issues {
      if (parallel < 1) {
        throw new IllegalArgumentException("demo.issues.parallel must be at least 1: " + parallel);
      }
      if (lookEvery.compareTo(Duration.ofMinutes(1)) < 0) {
        throw new IllegalArgumentException("demo.issues.look-every must be at least a minute: " + lookEvery);
      }
    }
  }

  /**
   * Rejects settings that would make the simulation meaningless, at startup. Noise and handlers
   * are validated by {@link ClaimsTeam}, which owns those rules.
   */
  public DemoProperties {
    if (claims < 0) {
      throw new IllegalArgumentException("demo.claims must not be negative: " + claims);
    }
    if (pollInterval.isNegative() || pollInterval.isZero()) {
      throw new IllegalArgumentException("demo.poll-interval must be positive: " + pollInterval);
    }
    if (idleTimeout.isNegative() || idleTimeout.isZero()) {
      throw new IllegalArgumentException("demo.idle-timeout must be positive: " + idleTimeout);
    }
    if (maxAttempts < 1) {
      throw new IllegalArgumentException("demo.max-attempts must be at least 1: " + maxAttempts);
    }
    handlers = List.copyOf(handlers);
  }
}

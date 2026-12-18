package dev.understudy.demo;

import static dev.understudy.demo.ClaimsTeamPolicyTest.claim;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.SplittableRandom;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ClaimsTeamTest {

  private static final List<String> HANDLERS = List.of("alice", "bob");
  private static final ClaimsTeamPolicy POLICY = new ClaimsTeamPolicy(false);
  private static final Claim GLASS_CLAIM =
      claim(400, ClaimType.GLASS, CustomerTier.STANDARD, 0, 24);

  @Test
  void followsThePolicyExactlyWithoutNoise() {
    ClaimsTeam team = new ClaimsTeam(HANDLERS, POLICY, 0, new SplittableRandom(1));

    assertThat(IntStream.range(0, 1_000).mapToObj(i -> team.triage(GLASS_CLAIM)))
        .allSatisfy(
            verdict -> {
              assertThat(verdict.decision()).isEqualTo(TriageDecision.FAST_TRACK);
              assertThat(verdict.deviated()).isFalse();
            });
  }

  @Test
  void deviatesAtTheConfiguredRate() {
    int decisions = 50_000;
    ClaimsTeam team = new ClaimsTeam(HANDLERS, POLICY, 0.03, new SplittableRandom(7));

    long deviations =
        IntStream.range(0, decisions)
            .mapToObj(i -> team.triage(GLASS_CLAIM))
            .filter(ClaimsTeam.Verdict::deviated)
            .count();

    // Binomial standard deviation is ~0.00076; allow about four of them.
    assertThat((double) deviations / decisions).isCloseTo(0.03, within(0.003));
  }

  @Test
  void aDeviationIsAlwaysADifferentDecision() {
    ClaimsTeam team = new ClaimsTeam(HANDLERS, POLICY, 1, new SplittableRandom(3));

    assertThat(IntStream.range(0, 1_000).mapToObj(i -> team.triage(GLASS_CLAIM)))
        .allSatisfy(
            verdict -> {
              assertThat(verdict.deviated()).isTrue();
              assertThat(verdict.decision()).isNotEqualTo(TriageDecision.FAST_TRACK);
            })
        .extracting(ClaimsTeam.Verdict::decision)
        .contains(TriageDecision.STANDARD, TriageDecision.INVESTIGATE);
  }

  @Test
  void spreadsWorkAcrossAllHandlers() {
    ClaimsTeam team = new ClaimsTeam(HANDLERS, POLICY, 0, new SplittableRandom(5));

    assertThat(IntStream.range(0, 200).mapToObj(i -> team.triage(GLASS_CLAIM).handler()))
        .containsOnly("alice", "bob")
        .contains("alice", "bob");
  }

  @Test
  void knowsItsMembers() {
    ClaimsTeam team = new ClaimsTeam(HANDLERS, POLICY, 0, new SplittableRandom(5));

    assertThat(team.isMember("bob")).isTrue();
    assertThat(team.isMember("demo")).isFalse();
  }

  @Test
  void rejectsInvalidSettings() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new ClaimsTeam(List.of(), POLICY, 0, new SplittableRandom(1)));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new ClaimsTeam(HANDLERS, POLICY, 1.5, new SplittableRandom(1)));
  }
}

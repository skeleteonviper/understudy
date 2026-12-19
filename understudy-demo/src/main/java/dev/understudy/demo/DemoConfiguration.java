package dev.understudy.demo;

import io.camunda.client.CamundaClient;
import java.time.Instant;
import java.util.Locale;
import java.util.SplittableRandom;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the simulation together from {@link DemoProperties}.
 *
 * <p>Claim generation and team behaviour get independent random streams split from one seed: the
 * same seed always yields the same claims, even though the order in which Camunda hands out tasks
 * (and therefore the team's random draws) can vary between runs.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DemoProperties.class)
class DemoConfiguration {

  @Bean
  @ConditionalOnProperty(name = "demo.story", havingValue = "claims", matchIfMissing = true)
  ClaimsTeamSimulator claimsTeamSimulator(CamundaClient client, DemoProperties properties) {
    SplittableRandom root = new SplittableRandom(properties.seed());
    ClaimGenerator claims = new ClaimGenerator(root.split(), claimIdPrefix());
    ClaimsTeam team =
        new ClaimsTeam(
            properties.handlers(),
            new ClaimsTeamPolicy(properties.drift()),
            properties.noise(),
            root.split());
    TriageTaskGateway gateway =
        new TriageTaskGateway(client, new Retrier(properties.maxAttempts()));
    return new ClaimsTeamSimulator(properties, claims, team, gateway);
  }

  /**
   * A short run identifier, so claims from different runs never share an id and the simulator can
   * tell its own claims from leftovers of earlier runs.
   */
  private static String claimIdPrefix() {
    return "CLM-" + Long.toString(Instant.now().getEpochSecond(), 36).toUpperCase(Locale.ROOT);
  }
}

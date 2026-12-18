package dev.understudy.demo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Demo for Understudy: deploys the claim-triage process (see {@link ClaimTriageDeployer}) and
 * simulates the claims team that works its user tasks, so Understudy has realistic human decisions
 * to observe and learn from.
 *
 * <p>The application exits once the simulation is over; it is a one-shot job, not a service.
 */
@SpringBootApplication
public class DemoApplication {

  public static void main(String[] args) {
    System.exit(SpringApplication.exit(SpringApplication.run(DemoApplication.class, args)));
  }
}

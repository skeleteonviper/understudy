package dev.understudy.demo;

import io.camunda.client.CamundaClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Deploys the claim-triage process and its form, but only when the process is not deployed yet.
 *
 * <p>Once Understudy graduates the triage task, the latest version of the process is the generated
 * one. Redeploying the original files would make the original the latest version again and quietly
 * undo the graduation, so an existing deployment is always left as it is. Runs before the
 * simulation starts claims.
 */
@Component
@ConditionalOnProperty(name = "demo.story", havingValue = "claims", matchIfMissing = true)
@Order(Ordered.HIGHEST_PRECEDENCE)
final class ClaimTriageDeployer implements ApplicationRunner {

  private static final Logger LOG = LoggerFactory.getLogger(ClaimTriageDeployer.class);

  static final String PROCESS_RESOURCE = "bpmn/claim-triage.bpmn";
  static final String FORM_RESOURCE = "forms/claim-triage.form";

  private final CamundaClient client;

  ClaimTriageDeployer(CamundaClient client) {
    this.client = client;
  }

  @Override
  public void run(ApplicationArguments args) {
    boolean deployed = !client.newProcessDefinitionSearchRequest()
        .filter(filter -> filter.processDefinitionId(TriageTaskGateway.PROCESS_ID))
        .send()
        .join()
        .items()
        .isEmpty();
    if (deployed) {
      LOG.info("Process '{}' is already deployed; keeping its latest version", TriageTaskGateway.PROCESS_ID);
      return;
    }
    client.newDeployResourceCommand()
        .addResourceFromClasspath(PROCESS_RESOURCE)
        .addResourceFromClasspath(FORM_RESOURCE)
        .send()
        .join();
    LOG.info("Deployed process '{}' and its form", TriageTaskGateway.PROCESS_ID);
  }
}

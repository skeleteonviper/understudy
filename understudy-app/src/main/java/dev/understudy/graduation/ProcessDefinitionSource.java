package dev.understudy.graduation;

import dev.understudy.domain.ConflictException;
import dev.understudy.domain.NotFoundException;
import io.camunda.client.CamundaClient;
import io.camunda.client.api.search.response.ProcessDefinition;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Reads deployed BPMN from the cluster through the Orchestration Cluster API.
 *
 * <p>Graduation always starts from what is actually deployed, never from a copy on disk: the
 * rewritten parent must be the very model people use today, so the only difference a reviewer sees
 * is the user task becoming a call activity.
 */
@Component
public class ProcessDefinitionSource {

  private final CamundaClient client;

  public ProcessDefinitionSource(CamundaClient client) {
    this.client = client;
  }

  /**
   * The BPMN XML of the latest deployed version of a process.
   *
   * @throws NotFoundException when no version of the process is deployed
   * @throws ConflictException when the process is deployed to several tenants, so "latest" is ambiguous
   */
  public String latestXml(String processId) {
    List<ProcessDefinition> latest = client.newProcessDefinitionSearchRequest()
        .filter(filter -> filter.processDefinitionId(processId).isLatestVersion(true))
        .send()
        .join()
        .items();
    if (latest.isEmpty()) {
      throw new NotFoundException("Process '" + processId + "' is not deployed to the Camunda cluster");
    }
    if (latest.size() > 1) {
      throw new ConflictException("Process '" + processId + "' is deployed to several tenants",
          List.of("graduation works on one deployed process; found it in tenants "
              + latest.stream().map(ProcessDefinition::getTenantId).toList()));
    }
    return client.newProcessDefinitionGetXmlRequest(latest.getFirst().getProcessDefinitionKey()).send().join();
  }
}

package dev.understudy.graduation;

import dev.understudy.domain.NotFoundException;
import dev.understudy.domain.TaskRef;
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
   * The BPMN XML of the latest version of the task's process deployed to its tenant.
   *
   * @throws NotFoundException when no version of the process is deployed to that tenant
   */
  public String latestXml(TaskRef task) {
    List<ProcessDefinition> latest = client.newProcessDefinitionSearchRequest()
        .filter(filter -> filter.processDefinitionId(task.processId()).tenantId(task.tenantId()).isLatestVersion(true))
        .send()
        .join()
        .items();
    if (latest.isEmpty()) {
      throw new NotFoundException("Process '%s' is not deployed to the Camunda cluster for tenant %s"
          .formatted(task.processId(), task.tenantId()));
    }
    return client.newProcessDefinitionGetXmlRequest(latest.getFirst().getProcessDefinitionKey()).send().join();
  }
}

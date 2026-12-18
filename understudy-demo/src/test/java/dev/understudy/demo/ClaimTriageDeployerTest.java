package dev.understudy.demo;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.camunda.client.CamundaClient;
import io.camunda.client.api.search.response.ProcessDefinition;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

class ClaimTriageDeployerTest {

  private final CamundaClient client = mock(CamundaClient.class, RETURNS_DEEP_STUBS);
  private final ClaimTriageDeployer deployer = new ClaimTriageDeployer(client);

  @Test
  void deploysProcessAndFormWhenTheProcessIsNotDeployed() {
    when(client.newProcessDefinitionSearchRequest().filter(any(java.util.function.Consumer.class)).send().join().items())
        .thenReturn(List.of());

    deployer.run(new DefaultApplicationArguments());

    verify(client.newDeployResourceCommand()).addResourceFromClasspath(ClaimTriageDeployer.PROCESS_RESOURCE);
  }

  @Test
  void keepsAnExistingDeploymentSoAGraduationIsNeverUndone() {
    when(client.newProcessDefinitionSearchRequest().filter(any(java.util.function.Consumer.class)).send().join().items())
        .thenReturn(List.of(mock(ProcessDefinition.class)));

    deployer.run(new DefaultApplicationArguments());

    verify(client, never()).newDeployResourceCommand();
  }
}

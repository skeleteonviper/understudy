package dev.understudy.graduation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import dev.understudy.domain.ConflictException;
import dev.understudy.domain.NotFoundException;
import io.camunda.client.CamundaClient;
import io.camunda.client.api.CamundaFuture;
import io.camunda.client.api.fetch.ProcessDefinitionGetXmlRequest;
import io.camunda.client.api.search.filter.ProcessDefinitionFilter;
import io.camunda.client.api.search.request.ProcessDefinitionSearchRequest;
import io.camunda.client.api.search.response.ProcessDefinition;
import io.camunda.client.api.search.response.SearchResponse;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ProcessDefinitionSourceTest {

  private final CamundaClient client = mock(CamundaClient.class);
  private final ProcessDefinitionSource source = new ProcessDefinitionSource(client);

  @Test
  @SuppressWarnings("unchecked")
  void readsTheXmlOfTheLatestVersion() {
    ProcessDefinitionSearchRequest search = searchReturns(definition(42, "<default>"));
    ProcessDefinitionGetXmlRequest xml = mock(ProcessDefinitionGetXmlRequest.class);
    when(client.newProcessDefinitionGetXmlRequest(42)).thenReturn(xml);
    CamundaFuture<String> answer = future("<definitions/>");
    when(xml.send()).thenReturn(answer);

    assertThat(source.latestXml("claims")).isEqualTo("<definitions/>");

    ArgumentCaptor<Consumer<ProcessDefinitionFilter>> filter = ArgumentCaptor.forClass(Consumer.class);
    verify(search).filter(filter.capture());
    ProcessDefinitionFilter applied = mock(ProcessDefinitionFilter.class);
    when(applied.processDefinitionId("claims")).thenReturn(applied);
    filter.getValue().accept(applied);
    verify(applied).processDefinitionId("claims");
    verify(applied).isLatestVersion(true);
    verifyNoMoreInteractions(applied);
  }

  @Test
  void aProcessThatIsNotDeployedIsNotFound() {
    searchReturns();

    assertThatThrownBy(() -> source.latestXml("claims"))
        .isInstanceOf(NotFoundException.class)
        .hasMessage("Process 'claims' is not deployed to the Camunda cluster");
  }

  @Test
  void refusesToChooseBetweenTenants() {
    searchReturns(definition(1, "emea"), definition(2, "apac"));

    assertThatThrownBy(() -> source.latestXml("claims"))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).reasons().getFirst())
        .asString()
        .contains("[emea, apac]");
  }

  @SuppressWarnings("unchecked")
  private ProcessDefinitionSearchRequest searchReturns(ProcessDefinition... definitions) {
    ProcessDefinitionSearchRequest search = mock(ProcessDefinitionSearchRequest.class);
    SearchResponse<ProcessDefinition> response = mock(SearchResponse.class);
    when(client.newProcessDefinitionSearchRequest()).thenReturn(search);
    when(search.filter(any(Consumer.class))).thenReturn(search);
    CamundaFuture<SearchResponse<ProcessDefinition>> answer = future(response);
    when(search.send()).thenReturn(answer);
    when(response.items()).thenReturn(List.of(definitions));
    return search;
  }

  private static ProcessDefinition definition(long key, String tenant) {
    ProcessDefinition definition = mock(ProcessDefinition.class);
    when(definition.getProcessDefinitionKey()).thenReturn(key);
    when(definition.getTenantId()).thenReturn(tenant);
    return definition;
  }

  @SuppressWarnings("unchecked")
  private static <T> CamundaFuture<T> future(T value) {
    CamundaFuture<T> future = mock(CamundaFuture.class);
    when(future.join()).thenReturn(value);
    return future;
  }
}

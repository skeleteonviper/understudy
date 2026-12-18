package dev.understudy.graduation;

import static dev.understudy.support.Fixtures.TASK;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.list;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.understudy.challenger.AgreementStats;
import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.challenger.Readiness;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.dmn.DmnExporter;
import dev.understudy.domain.ConflictException;
import dev.understudy.domain.NotFoundException;
import dev.understudy.domain.TaskRef;
import dev.understudy.graduation.GraduationService.DeployedResource;
import dev.understudy.graduation.GraduationService.Deployment;
import dev.understudy.graduation.GraduationService.Download;
import dev.understudy.support.Fixtures;
import io.camunda.client.CamundaClient;
import io.camunda.client.api.CamundaFuture;
import io.camunda.client.api.command.DeployResourceCommandStep1;
import io.camunda.client.api.command.DeployResourceCommandStep1.DeployResourceCommandStep2;
import io.camunda.client.api.response.Decision;
import io.camunda.client.api.response.DeploymentEvent;
import io.camunda.client.api.response.Process;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

/** Graduation's order of work: evidence first, then files, then the status change; deployment as one unit. */
class GraduationServiceTest {

  private static final String ORIGINAL_XML = "<definitions id=\"original\"/>";
  private static final String PARENT_XML = "<definitions id=\"parent\"/>";
  private static final String CHILD_XML = "<definitions id=\"child\"/>";

  @TempDir private Path outputDir;

  private final ChallengerService challengers = mock(ChallengerService.class);
  private final ProcessDefinitionSource definitions = mock(ProcessDefinitionSource.class);
  private final BpmnGraduator graduator = mock(BpmnGraduator.class);
  private final CamundaClient client = mock(CamundaClient.class);
  private GraduationService service;

  private final Challenger shadow = Fixtures.challenger(3, ChallengerStatus.SHADOW);
  private final GraduationProposal layout = GraduationProposal.of(shadow);

  @BeforeEach
  void service() {
    UnderstudyProperties defaults = Fixtures.properties();
    UnderstudyProperties properties = new UnderstudyProperties(
        defaults.workers(), defaults.tasks(), defaults.learning(), defaults.graduation(), outputDir);
    service = new GraduationService(
        challengers, definitions, graduator, new DmnExporter(), new GraduationReport(), client, properties);
    when(challengers.current(TASK)).thenReturn(Optional.of(shadow));
    when(challengers.liveStats(shadow)).thenReturn(new AgreementStats(20, 0, 20, 12, 12));
    when(definitions.latestXml(TASK.processId())).thenReturn(ORIGINAL_XML);
    when(graduator.rewrite(eq(ORIGINAL_XML), any()))
        .thenReturn(new GraduatedModels(PARENT_XML, GraduationSpec.childProcessId(TASK), CHILD_XML));
  }

  // ---- propose ---------------------------------------------------------------------------------

  @Test
  void checksTheEvidenceBeforeCallingTheClusterOrWritingAnything() throws IOException {
    when(challengers.readiness(shadow)).thenReturn(Readiness.of(List.of("needs 3 more confident shadow decisions")));

    assertThatThrownBy(() -> service.propose(TASK))
        .isInstanceOf(ConflictException.class)
        .hasMessage("Challenger v3 of %s is not ready to graduate", TASK)
        .extracting(e -> ((ConflictException) e).reasons())
        .isEqualTo(List.of("needs 3 more confident shadow decisions"));
    verifyNoInteractions(definitions, graduator, client);
    verify(challengers, never()).markGraduated(any());
    assertThat(contentsOf(outputDir)).isEmpty();
  }

  @Test
  void needsAPolicyAndAChallenger() {
    assertThatThrownBy(() -> service.propose(new TaskRef("onboarding", "review-documents")))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("No Understudy policy");

    when(challengers.current(TASK)).thenReturn(Optional.empty());
    assertThatThrownBy(() -> service.propose(TASK))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("No challenger has been trained");
  }

  @Test
  void writesEveryFileBeforeMarkingTheChallengerGraduated() throws IOException {
    when(challengers.readiness(shadow)).thenReturn(Readiness.of(List.of()));
    Path directory = outputDir.resolve(TASK.slug()).resolve("v3");
    doAnswer(invocation -> {
      assertThat(directory.resolve(layout.processFile())).hasContent(PARENT_XML);
      return Fixtures.challenger(3, ChallengerStatus.GRADUATED);
    }).when(challengers).markGraduated(shadow);

    GraduationProposal proposal = service.propose(TASK);

    assertThat(proposal).isEqualTo(layout);
    assertThat(directory.resolve(proposal.processFile())).hasContent(PARENT_XML);
    assertThat(directory.resolve(proposal.childProcessFile())).hasContent(CHILD_XML);
    assertThat(Files.readString(directory.resolve(proposal.decisionFile())))
        .contains("id=\"" + shadow.decisionId() + "\"", "name=\"Understudy: " + TASK + " v3\"");
    assertThat(Files.readString(directory.resolve(GraduationProposal.REPORT_FILE)))
        .startsWith("# Graduation of `" + TASK + "`");
    assertThat(contentsOf(outputDir.resolve(TASK.slug()))).containsExactly("v3");

    ArgumentCaptor<GraduationSpec> spec = ArgumentCaptor.forClass(GraduationSpec.class);
    InOrder order = inOrder(challengers, definitions, graduator);
    order.verify(challengers).readiness(shadow);
    order.verify(definitions).latestXml(TASK.processId());
    order.verify(graduator).rewrite(eq(ORIGINAL_XML), spec.capture());
    order.verify(challengers).markGraduated(shadow);
    assertThat(spec.getValue()).isEqualTo(new GraduationSpec(
        TASK, shadow.decisionId(), Fixtures.OUTCOME, 3, Fixtures.properties().workers().routeJobType()));
  }

  @Test
  void aLostStatusRacePutsThePreviousProposalBack() throws IOException {
    when(challengers.readiness(shadow)).thenReturn(Readiness.of(List.of()));
    Path directory = Files.createDirectories(outputDir.resolve(TASK.slug()).resolve("v3"));
    Files.writeString(directory.resolve(layout.processFile()), "previous");
    when(challengers.markGraduated(shadow)).thenThrow(new ConflictException("Challenger v3 is no longer SHADOW"));

    assertThatThrownBy(() -> service.propose(TASK)).isInstanceOf(ConflictException.class);

    assertThat(contentsOf(directory)).containsExactly(layout.processFile());
    assertThat(directory.resolve(layout.processFile())).hasContent("previous");
    assertThat(contentsOf(outputDir.resolve(TASK.slug()))).containsExactly("v3");
  }

  // ---- archive and DMN download ----------------------------------------------------------------

  @Test
  void archivesTheCurrentChallengersProposal() throws IOException {
    writeProposal(layout);

    Download archive = service.archive(TASK);

    assertThat(archive.fileName()).isEqualTo("understudy-" + TASK.slug() + "-v3.zip");
    List<String> entries = new ArrayList<>();
    try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive.content()))) {
      for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        entries.add(entry.getName());
        assertThat(new String(zip.readAllBytes(), UTF_8)).isEqualTo("content of " + Path.of(entry.getName()).getFileName());
      }
    }
    assertThat(entries).containsExactlyElementsOf(
        layout.files().stream().map(file -> TASK.slug() + "-v3/" + file).toList());
  }

  @Test
  void archiveNeedsAProposal() {
    assertThatThrownBy(() -> service.archive(TASK))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("No graduation has been proposed for challenger v3");
  }

  @Test
  void decisionDownloadIsTheCurrentChallengersDmn() {
    Download decision = service.decision(TASK);

    assertThat(decision.fileName()).isEqualTo(shadow.decisionId() + "-v3.dmn");
    assertThat(new String(decision.content(), UTF_8)).contains("<decision id=\"" + shadow.decisionId() + "\"");
  }

  // ---- deploy ----------------------------------------------------------------------------------

  @Test
  @SuppressWarnings("unchecked")
  void deploysDecisionChildAndParentInOneDeployment() throws IOException {
    Challenger graduated = graduated();
    GraduationProposal proposal = GraduationProposal.of(graduated);
    writeProposal(proposal);
    DeployResourceCommandStep1 command = mock(DeployResourceCommandStep1.class);
    DeployResourceCommandStep2 resources = mock(DeployResourceCommandStep2.class);
    CamundaFuture<DeploymentEvent> future = mock(CamundaFuture.class);
    DeploymentEvent event = deploymentEvent();
    when(client.newDeployResourceCommand()).thenReturn(command);
    when(command.addResourceBytes(any(), any())).thenReturn(resources);
    when(resources.addResourceBytes(any(), any())).thenReturn(resources);
    when(resources.send()).thenReturn(future);
    when(future.join()).thenReturn(event);

    Deployment deployment = service.deploy(TASK);

    InOrder order = inOrder(client, command, resources);
    order.verify(client).newDeployResourceCommand();
    order.verify(command).addResourceBytes(content(proposal.decisionFile()), eq(proposal.decisionFile()));
    order.verify(resources).addResourceBytes(content(proposal.childProcessFile()), eq(proposal.childProcessFile()));
    order.verify(resources).addResourceBytes(content(proposal.processFile()), eq(proposal.processFile()));
    order.verify(resources).send();
    order.verifyNoMoreInteractions();
    assertThat(deployment).isEqualTo(new Deployment(77, List.of(
        new DeployedResource("decision", proposal.decisionId(), 3, 11),
        new DeployedResource("process", proposal.childProcessId(), 1, 12),
        new DeployedResource("process", TASK.processId(), 4, 13))));
  }

  @Test
  void deploysOnlyAGraduatedChallenger() {
    assertThatThrownBy(() -> service.deploy(TASK))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("is SHADOW; only a graduated challenger can be deployed");
    verifyNoInteractions(client);
  }

  @Test
  void refusesToDeployAnIncompleteProposal() {
    graduated();

    assertThatThrownBy(() -> service.deploy(TASK))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).reasons())
        .asInstanceOf(list(String.class))
        .containsExactly(
            "missing file " + layout.directory() + "/" + layout.decisionFile(),
            "missing file " + layout.directory() + "/" + layout.childProcessFile(),
            "missing file " + layout.directory() + "/" + layout.processFile());
    verifyNoInteractions(client);
  }

  private Challenger graduated() {
    Challenger graduated = Fixtures.challenger(3, ChallengerStatus.GRADUATED);
    when(challengers.current(TASK)).thenReturn(Optional.of(graduated));
    return graduated;
  }

  private void writeProposal(GraduationProposal proposal) throws IOException {
    Path directory = Files.createDirectories(proposal.directoryIn(outputDir));
    for (String file : proposal.files()) {
      Files.writeString(directory.resolve(file), "content of " + file);
    }
  }

  private static byte[] content(String file) {
    return aryEq(("content of " + file).getBytes(UTF_8));
  }

  private DeploymentEvent deploymentEvent() {
    Decision decision = mock(Decision.class);
    when(decision.getDmnDecisionId()).thenReturn(layout.decisionId());
    when(decision.getVersion()).thenReturn(3);
    when(decision.getDecisionKey()).thenReturn(11L);
    Process child = process(layout.childProcessId(), 1, 12);
    Process parent = process(TASK.processId(), 4, 13);
    DeploymentEvent event = mock(DeploymentEvent.class);
    when(event.getKey()).thenReturn(77L);
    when(event.getDecisions()).thenReturn(List.of(decision));
    when(event.getProcesses()).thenReturn(List.of(child, parent));
    return event;
  }

  private static Process process(String id, int version, long key) {
    Process process = mock(Process.class);
    when(process.getBpmnProcessId()).thenReturn(id);
    when(process.getVersion()).thenReturn(version);
    when(process.getProcessDefinitionKey()).thenReturn(key);
    return process;
  }

  private static List<String> contentsOf(Path directory) throws IOException {
    try (Stream<Path> files = Files.list(directory)) {
      return files.map(file -> file.getFileName().toString()).sorted().toList();
    }
  }
}

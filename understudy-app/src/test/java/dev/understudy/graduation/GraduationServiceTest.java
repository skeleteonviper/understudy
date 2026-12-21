package dev.understudy.graduation;

import static dev.understudy.support.Fixtures.TASK;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import dev.understudy.challenger.ChallengerRepository;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.challenger.Readiness;
import dev.understudy.config.UnderstudyProperties.Graduation;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.dmn.DmnExporter;
import dev.understudy.domain.ConflictException;
import dev.understudy.domain.NotFoundException;
import dev.understudy.domain.TaskRef;
import dev.understudy.graduation.GraduationService.DeployedResource;
import dev.understudy.graduation.GraduationService.Deployment;
import dev.understudy.graduation.GraduationService.Download;
import dev.understudy.support.Fixtures;
import dev.understudy.support.TestDatabase;
import io.camunda.client.CamundaClient;
import io.camunda.client.api.CamundaFuture;
import io.camunda.client.api.command.DeployResourceCommandStep1;
import io.camunda.client.api.command.DeployResourceCommandStep1.DeployResourceCommandStep2;
import io.camunda.client.api.response.Decision;
import io.camunda.client.api.response.DeploymentEvent;
import io.camunda.client.api.response.Process;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Graduation's order of work: evidence first, then the status change and the stored files in one
 * transaction; deployment as one unit. The proposal store is the real database.
 */
class GraduationServiceTest {

  private static final String ORIGINAL_XML = "<definitions id=\"original\"/>";
  private static final String PARENT_XML = "<definitions id=\"parent\"/>";
  private static final String CHILD_XML = "<definitions id=\"child\"/>";

  private final TestDatabase database = new TestDatabase();
  private final GraduationFileRepository proposals = new GraduationFileRepository(database.jdbc());
  private final ChallengerService challengers = mock(ChallengerService.class);
  private final ProcessDefinitionSource definitions = mock(ProcessDefinitionSource.class);
  private final BpmnGraduator graduator = mock(BpmnGraduator.class);
  private final CamundaClient client = mock(CamundaClient.class);
  private final GraduationService service = new GraduationService(
      challengers, proposals, definitions, graduator, new DmnExporter(), new GraduationReport(), client,
      new TransactionTemplate(database.transactions()), Fixtures.properties());

  private final Challenger shadow = Fixtures.challenger(3, ChallengerStatus.SHADOW);
  private final GraduationProposal layout = GraduationProposal.of(shadow);

  @BeforeEach
  void challenger() {
    // graduation files belong to a stored challenger version
    ChallengerRepository stored = new ChallengerRepository(database.jdbc(), database.json());
    for (int version = 1; version <= 3; version++) {
      stored.insert(TASK, version, Fixtures.tree(), shadow.backtest(), null, null, null, "trained");
    }
    when(challengers.current(TASK)).thenReturn(Optional.of(shadow));
    when(challengers.liveStats(shadow)).thenReturn(new AgreementStats(20, 0, 20, 12, 12));
    when(definitions.latestXml(TASK)).thenReturn(ORIGINAL_XML);
    when(definitions.latest(eq(TASK), any())).thenReturn(new ProcessDefinitionSource.Deployed(9, 3, ORIGINAL_XML));
    when(graduator.rewrite(eq(ORIGINAL_XML), any()))
        .thenReturn(new GraduatedModels(PARENT_XML, GraduationSpec.childProcessId(TASK), CHILD_XML));
  }

  @AfterEach
  void close() {
    database.close();
  }

  // ---- propose ---------------------------------------------------------------------------------

  @Test
  void checksTheEvidenceBeforeCallingTheClusterOrStoringAnything() {
    when(challengers.readiness(shadow)).thenReturn(Readiness.of(List.of("needs 3 more confident shadow decisions")));

    assertThatThrownBy(() -> service.propose(TASK))
        .isInstanceOf(ConflictException.class)
        .hasMessage("Challenger v3 of %s is not ready to graduate", TASK)
        .extracting(e -> ((ConflictException) e).reasons())
        .isEqualTo(List.of("needs 3 more confident shadow decisions"));
    verifyNoInteractions(definitions, graduator, client);
    verify(challengers, never()).markGraduated(any());
    assertThat(proposals.exists(TASK, 3)).isFalse();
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
  void storesEveryFileInTheTransactionThatMarksTheChallengerGraduated() {
    when(challengers.readiness(shadow)).thenReturn(Readiness.of(List.of()));
    doAnswer(invocation -> {
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
      return Fixtures.challenger(3, ChallengerStatus.GRADUATED);
    }).when(challengers).markGraduated(shadow);

    GraduationProposal proposal = service.propose(TASK);

    assertThat(proposal).isEqualTo(layout);
    Map<String, String> stored = proposals.load(TASK, 3);
    assertThat(stored).containsOnlyKeys(layout.files());
    assertThat(stored.get(proposal.processFile())).isEqualTo(PARENT_XML);
    assertThat(stored.get(proposal.childProcessFile())).isEqualTo(CHILD_XML);
    assertThat(stored.get(proposal.decisionFile()))
        .contains("id=\"" + shadow.decisionId() + "\"", "name=\"Understudy: " + TASK + " v3\"");
    assertThat(stored.get(GraduationProposal.REPORT_FILE)).startsWith("# Graduation of `" + TASK + "`");
    assertThat(proposals.exists(TASK, 2)).isFalse();

    ArgumentCaptor<GraduationSpec> spec = ArgumentCaptor.forClass(GraduationSpec.class);
    InOrder order = inOrder(challengers, definitions, graduator);
    order.verify(challengers).readiness(shadow);
    order.verify(definitions).latestXml(TASK);
    order.verify(graduator).rewrite(eq(ORIGINAL_XML), spec.capture());
    order.verify(challengers).markGraduated(shadow);
    assertThat(spec.getValue()).isEqualTo(new GraduationSpec(
        TASK, shadow.decisionId(), List.of(Fixtures.OUTCOME), 3, Fixtures.properties().workers().routeJobType(), null));
  }

  @Test
  void aLostStatusRaceStoresNothing() {
    when(challengers.readiness(shadow)).thenReturn(Readiness.of(List.of()));
    when(challengers.markGraduated(shadow)).thenThrow(new ConflictException("Challenger v3 is no longer SHADOW"));

    assertThatThrownBy(() -> service.propose(TASK)).isInstanceOf(ConflictException.class);

    assertThat(proposals.exists(TASK, 3)).isFalse();
  }

  @Test
  void aDemotedChallengerThatIsDeployedIsGraduatedAgainAsItIs() {
    Challenger demoted = demoted();
    store(layout);

    assertThat(service.propose(TASK)).isEqualTo(layout);

    verify(challengers).markGraduated(demoted);
    verify(graduator, never()).rewrite(any(), any());
    verifyNoInteractions(client);
    assertThat(proposals.load(TASK, 3).get(layout.processFile())).isEqualTo(stored(layout.processFile()));
  }

  @Test
  void aProposalThatIsNotDeployedIsReplacedByOneForTheProcessOfToday() {
    demoted();
    store(layout);
    when(graduator.hasUserTask(ORIGINAL_XML, TASK)).thenReturn(true);

    service.propose(TASK);

    verify(graduator).rewrite(eq(ORIGINAL_XML), any());
    assertThat(proposals.load(TASK, 3)).containsOnlyKeys(layout.files());
    assertThat(proposals.load(TASK, 3).get(layout.processFile())).isEqualTo(PARENT_XML);
  }

  @Test
  void aDemotedChallengerWithoutAProposalIsGraduatedFromTheDeployedProcess() {
    demoted();

    service.propose(TASK);

    verify(graduator).rewrite(eq(ORIGINAL_XML), any());
    assertThat(proposals.load(TASK, 3)).containsOnlyKeys(layout.files());
  }

  // ---- archive and DMN download ----------------------------------------------------------------

  @Test
  void archivesTheCurrentChallengersStoredProposal() throws IOException {
    store(layout);

    Download archive = service.archive(TASK);

    assertThat(archive.fileName()).isEqualTo("understudy-" + TASK.slug() + "-v3.zip");
    Map<String, String> entries = new LinkedHashMap<>();
    try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive.content()))) {
      for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        entries.put(entry.getName(), new String(zip.readAllBytes(), UTF_8));
      }
    }
    Map<String, String> expected = new LinkedHashMap<>();
    layout.files().forEach(file -> expected.put(TASK.slug() + "-v3/" + file, stored(file)));
    assertThat(entries).containsExactlyInAnyOrderEntriesOf(expected);
  }

  @Test
  void archiveNeedsAProposal() {
    assertThatThrownBy(() -> service.archive(TASK))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("No graduation has been proposed for challenger v3");
  }

  @Test
  void decisionDownloadIsExportedFromTheTreeBeforeGraduation() {
    Download decision = service.decision(TASK);

    assertThat(decision.fileName()).isEqualTo(shadow.decisionId() + "-v3.dmn");
    assertThat(new String(decision.content(), UTF_8)).contains("<decision id=\"" + shadow.decisionId() + "\"");
  }

  @Test
  void decisionDownloadIsTheStoredFileAfterGraduation() {
    store(layout);

    assertThat(new String(service.decision(TASK).content(), UTF_8)).isEqualTo("content of " + layout.decisionFile());
  }

  // ---- deploy ----------------------------------------------------------------------------------

  @Test
  @SuppressWarnings("unchecked")
  void deploysDecisionChildAndParentInOneDeployment() {
    graduated();
    store(layout);
    DeployResourceCommandStep1 command = mock(DeployResourceCommandStep1.class);
    DeployResourceCommandStep2 resources = mock(DeployResourceCommandStep2.class);
    CamundaFuture<DeploymentEvent> future = mock(CamundaFuture.class);
    DeploymentEvent event = deploymentEvent();
    when(client.newDeployResourceCommand()).thenReturn(command);
    when(command.addResourceBytes(any(), any())).thenReturn(resources);
    when(resources.addResourceBytes(any(), any())).thenReturn(resources);
    when(resources.tenantId(any())).thenReturn(resources);
    when(resources.send()).thenReturn(future);
    when(future.join()).thenReturn(event);

    Deployment deployment = service.deploy(TASK);

    InOrder order = inOrder(client, command, resources);
    order.verify(client).newDeployResourceCommand();
    order.verify(command).addResourceBytes(content(layout.decisionFile()), eq(layout.decisionFile()));
    order.verify(resources).addResourceBytes(content(layout.childProcessFile()), eq(layout.childProcessFile()));
    order.verify(resources).addResourceBytes(content(layout.processFile()), eq(layout.processFile()));
    order.verify(resources).tenantId(TaskRef.DEFAULT_TENANT);
    order.verify(resources).send();
    order.verifyNoMoreInteractions();
    verify(challengers).recordEvent(any(), eq("deployed as deployment 77"));
    assertThat(deployment).isEqualTo(new Deployment(77, List.of(
        new DeployedResource("decision", layout.decisionId(), 3, 11),
        new DeployedResource("process", layout.childProcessId(), 1, 12),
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
  void fourEyesKeepsThePersonWhoGraduatedFromDeploying() {
    graduated();
    store(layout);
    when(challengers.statusChangedByCurrentUser(any())).thenReturn(true);

    assertThatThrownBy(() -> fourEyes().deploy(TASK))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("another person must deploy it");
    verifyNoInteractions(client);
  }

  @Test
  void fourEyesKeepsWhoeverDemotedOrReviewedFromGraduatingAgain() {
    Challenger demoted = demoted();
    store(layout);

    when(challengers.reviewedByCurrentUser(demoted)).thenReturn(true);
    assertThatThrownBy(() -> fourEyes().propose(TASK))
        .isInstanceOf(ConflictException.class).hasMessageContaining("another person must graduate it again");

    when(challengers.reviewedByCurrentUser(demoted)).thenReturn(false);
    when(challengers.statusChangedByCurrentUser(demoted)).thenReturn(true);
    assertThatThrownBy(() -> fourEyes().propose(TASK)).isInstanceOf(ConflictException.class);
    verify(challengers, never()).markGraduated(any());

    when(challengers.statusChangedByCurrentUser(demoted)).thenReturn(false);
    fourEyes().propose(TASK);
    verify(challengers).markGraduated(demoted);
  }

  @Test
  void fourEyesKeepsThePersonWhoGraduatedFromConfirmingAChangedProcess() {
    Challenger graduated = Fixtures.challenger(3, ChallengerStatus.GRADUATED);
    when(challengers.current(TASK)).thenReturn(Optional.of(new Challenger(3, TASK, 3, graduated.status(), null,
        graduated.tree(), graduated.backtest(), null, graduated.createdAt(), graduated.statusChangedAt(), null,
        new Challenger.Pause(3, "process version 3 differs"), null)));
    when(challengers.statusChangedByCurrentUser(any())).thenReturn(true);

    assertThatThrownBy(() -> fourEyes().confirmProcess(TASK, 3))
        .isInstanceOf(ConflictException.class).hasMessageContaining("another person must confirm");
    verify(challengers, never()).approveProcess(any(), any());
  }

  private GraduationService fourEyes() {
    UnderstudyProperties defaults = Fixtures.properties();
    return new GraduationService(
        challengers, proposals, definitions, graduator, new DmnExporter(), new GraduationReport(), client,
        new TransactionTemplate(database.transactions()),
        new UnderstudyProperties(defaults.workers(), defaults.tasks(), defaults.learning(),
            new Graduation(0.9, 0.95, 10, 0.05, 0.9, 10, 0.7, 1, true, Duration.ofSeconds(30), Duration.ofHours(1)), defaults.reader(), defaults.git(), null));
  }

  @Test
  void refusesToDeployWithoutACompleteProposal() {
    graduated();
    assertThatThrownBy(() -> service.deploy(TASK))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("No graduation has been proposed for challenger v3");

    proposals.save(TASK, 3, Map.of(GraduationProposal.REPORT_FILE, "report"));
    assertThatThrownBy(() -> service.deploy(TASK))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).reasons())
        .isEqualTo(List.of(
            "missing file " + layout.decisionFile(),
            "missing file " + layout.childProcessFile(),
            "missing file " + layout.processFile()));
    verifyNoInteractions(client);
  }

  private void graduated() {
    when(challengers.current(TASK)).thenReturn(Optional.of(Fixtures.challenger(3, ChallengerStatus.GRADUATED)));
  }

  private Challenger demoted() {
    Challenger demoted = Fixtures.challenger(3, ChallengerStatus.DEMOTED);
    when(challengers.current(TASK)).thenReturn(Optional.of(demoted));
    when(challengers.readiness(demoted)).thenReturn(Readiness.of(List.of()));
    when(challengers.liveStats(demoted)).thenReturn(new AgreementStats(20, 0, 20, 12, 12));
    return demoted;
  }

  private void store(GraduationProposal proposal) {
    Map<String, String> files = new LinkedHashMap<>();
    proposal.files().forEach(file -> files.put(file, stored(file)));
    proposals.save(proposal.task(), proposal.challengerVersion(), files);
  }

  /** The process has to be a model, because it is compared with the deployed one. */
  private String stored(String file) {
    return file.equals(layout.processFile()) ? PARENT_XML : "content of " + file;
  }

  private byte[] content(String file) {
    return aryEq(stored(file).getBytes(UTF_8));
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
}

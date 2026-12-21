package dev.understudy.graduation;

import static dev.understudy.support.Fixtures.APPROVE;
import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.understudy.capture.ObservationRepository;
import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerRepository;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.challenger.PredictionRepository;
import dev.understudy.dmn.DmnExporter;
import dev.understudy.domain.ConflictException;
import dev.understudy.graduation.ProcessDefinitionSource.Deployed;
import dev.understudy.learning.Backtest;
import dev.understudy.learning.DecisionTree.Verdict;
import dev.understudy.routing.RouteCause;
import dev.understudy.routing.RoutingRepository;
import dev.understudy.routing.RoutingService;
import dev.understudy.support.Fixtures;
import dev.understudy.support.TestDatabase;
import io.camunda.client.CamundaClient;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

/** A process that changes under a graduated decision, with the real services, generator and database; only Camunda is mocked. */
class ProcessWatcherTest {

  private static final Map<String, Object> CONFIDENT = Map.of("decision", "APPROVE", "confidence", 0.95, "rule", "R1");

  private final TestDatabase database = new TestDatabase();
  private final ChallengerRepository rows = new ChallengerRepository(database.jdbc(), database.json());
  private final PredictionRepository predictions = new PredictionRepository(database.jdbc(), database.json());
  private final ChallengerService challengers = new ChallengerService(
      rows, predictions, new ObservationRepository(database.jdbc(), database.json()), Fixtures.properties(), Fixtures.metrics());
  private final RoutingService routing = new RoutingService(
      challengers, new RoutingRepository(database.jdbc()), Fixtures.properties(), Fixtures.metrics());
  private final ProcessDefinitionSource definitions = mock(ProcessDefinitionSource.class);
  private final CamundaClient client = mock(CamundaClient.class);
  private final GraduationService graduation = new GraduationService(
      challengers, new GraduationFileRepository(database.jdbc()), definitions, new BpmnGraduator(), new DmnExporter(),
      new GraduationReport(), client, new TransactionTemplate(database.transactions()), Fixtures.properties());
  private final ProcessWatcher watcher =
      new ProcessWatcher(challengers, graduation, definitions, routing, Fixtures.properties());

  private final String original = process();
  private String graduated;

  @BeforeEach
  void graduate() {
    provenChallenger(1);
    deployed(1, original);
    GraduationProposal proposal = graduation.propose(TASK);
    graduated = file(proposal.processFile());
  }

  @AfterEach
  void close() {
    database.close();
  }

  @Test
  void waitsForTheDeploymentAndAcceptsTheApprovedProcessEvenWhenItWasRedrawn() {
    watcher.checkProcesses();
    assertThat(pause()).isNull();

    deployed(2, graduated);
    watcher.checkProcesses();
    assertThat(pause()).isNull();

    deployed(3, graduated.replace("x=\"240\"", "x=\"999\"").replace("name=\"Triage claim\"", "name=\"Look at the claim\"")
        .replace("\n", "\r\n"));
    watcher.checkProcesses();
    assertThat(pause()).isNull();
  }

  @Test
  void aChangedProcessSendsEveryCaseToPeopleUntilAnOperatorConfirmsIt() {
    deployed(2, graduated);
    deployed(3, slowerTimer());
    watcher.checkProcesses();
    watcher.checkProcesses(); // the same pause is recorded once

    assertThat(pause().processVersion()).isEqualTo(3);
    assertThat(pause().reason()).isEqualTo("process version 3 differs from the approved one: changed triage_overdue");
    assertThat(routing.route(TASK, 1, 7L, CONFIDENT).cause()).isEqualTo(RouteCause.PROCESS_CHANGED);
    assertThat(history()).containsExactly("- > SHADOW", "SHADOW > GRADUATED", "GRADUATED > GRADUATED");

    assertThatThrownBy(() -> graduation.confirmProcess(TASK, 2))
        .isInstanceOf(ConflictException.class).hasMessageContaining("is 3, not 2");
    graduation.confirmProcess(TASK, 3);
    watcher.checkProcesses();

    assertThat(pause()).isNull();
    assertThat(routing.route(TASK, 1, 8L, CONFIDENT).cause()).isIn(RouteCause.CONFIDENT, RouteCause.AUDIT_SAMPLE);
    assertThatThrownBy(() -> graduation.confirmProcess(TASK, 3))
        .isInstanceOf(ConflictException.class).hasMessageContaining("is not paused");
  }

  @Test
  void deployingTheApprovedProcessAgainEndsThePause() {
    deployed(3, slowerTimer());
    watcher.checkProcesses();
    assertThat(pause()).isNotNull();

    deployed(4, graduated);
    watcher.checkProcesses();
    assertThat(pause()).isNull();
  }

  @Test
  void anOldCopyWithoutTheDecisionIsNoticedAndCannotBeConfirmed() {
    deployed(2, graduated);
    routing.route(TASK, 1, 7L, CONFIDENT);
    deployed(3, original);
    watcher.checkProcesses();

    assertThat(pause().reason()).contains("version 3 does not use the graduated decision");
    assertThatThrownBy(() -> graduation.confirmProcess(TASK, 3))
        .isInstanceOf(ConflictException.class).hasMessageContaining("does not use the graduated decision");
  }

  @Test
  void aProposalNeverOverwritesAChangeMadeAfterIt() {
    deployed(2, original.replace("PT4H", "PT8H"));

    assertThatThrownBy(() -> graduation.deploy(TASK))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("has changes that this proposal would undo")
        .extracting(e -> ((ConflictException) e).reasons().toString()).asString().contains("triage_overdue");
    verifyNoInteractions(client);
  }

  @Test
  void aDemotionEndsThePause() {
    deployed(3, slowerTimer());
    watcher.checkProcesses();

    assertThat(challengers.demote(TASK, "new process").pause()).isNull();
    assertThat(pause()).isNull();
  }

  @Test
  void anotherChallengerGraduatesInTheChangedProcessWithoutTheOriginalOne() {
    String child = file(GraduationProposal.of(challengers.current(TASK).orElseThrow()).childProcessFile());
    Challenger demoted = challengers.demote(TASK, "new process");
    rows.updateStatus(demoted, ChallengerStatus.RETIRED, "replaced by v2");
    provenChallenger(2);
    deployed(3, slowerTimer());
    when(definitions.latestXml(TASK.inProcess(GraduationSpec.childProcessId(TASK)))).thenReturn(child);

    GraduationProposal proposal = graduation.propose(TASK);
    watcher.checkProcesses();

    assertThat(proposal.challengerVersion()).isEqualTo(2);
    assertThat(file(proposal.processFile())).isEqualTo(slowerTimer());
    assertThat(file(proposal.childProcessFile()))
        .contains("from challenger version 2").contains("<bpmn:userTask id=\"" + TASK.elementId() + "\"")
        .doesNotContain("from challenger version 1");
    assertThat(file(proposal.childProcessFile()).replace("version 2", "version 1").replace("value=\"2\"", "value=\"1\""))
        .isEqualToIgnoringWhitespace(child);
    assertThat(pause()).isNull();
  }

  private Challenger.Pause pause() {
    return challengers.current(TASK).orElseThrow().pause();
  }

  private void deployed(int version, String xml) {
    when(definitions.latest(eq(TASK), any())).thenReturn(new Deployed(version, version, xml));
    when(definitions.latestXml(TASK)).thenReturn(xml);
  }

  private String slowerTimer() {
    String changed = graduated.replace("PT4H", "PT8H");
    assertThat(changed).isNotEqualTo(graduated);
    return changed;
  }

  private String file(String name) {
    Challenger current = challengers.current(TASK).orElseThrow();
    return new GraduationFileRepository(database.jdbc()).file(TASK, current.version(), name).orElseThrow();
  }

  private List<String> history() {
    return database.jdbc().sql("SELECT COALESCE(from_status, '-') || ' > ' || status FROM challenger_status_change ORDER BY id")
        .query(String.class).list();
  }

  /** A shadow challenger with enough confident shadow predictions people agreed with: ready to graduate. */
  private void provenChallenger(int version) {
    Challenger shadow = rows.insert(
        TASK, version, Fixtures.tree(), new Backtest(40, 10, 1, 1, 1), null, null, null, "trained").orElseThrow();
    for (long key = 1; key <= Fixtures.GRADUATION.minShadowDecisions(); key++) {
      predictions.save(version * 100L + key, shadow.id(), Optional.of(new Verdict(APPROVE, 0.95, "R1")));
      predictions.score(version * 100L + key, APPROVE);
    }
  }

  /** The claims process under the ids of the fixtures' task. */
  private static String process() {
    try (InputStream file = ProcessWatcherTest.class.getResourceAsStream("/graduation/claims-triage.bpmn")) {
      return new String(file.readAllBytes(), StandardCharsets.UTF_8)
          .replace("\"claims\"", "\"" + TASK.processId() + "\"").replace("\"triage\"", "\"" + TASK.elementId() + "\"");
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}

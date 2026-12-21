package dev.understudy.graduation;

import static dev.understudy.support.Fixtures.APPROVE;
import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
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
import dev.understudy.domain.TaskRef;
import dev.understudy.graduation.ProcessDefinitionSource.Deployed;
import dev.understudy.learning.Backtest;
import dev.understudy.learning.DecisionTree.Verdict;
import dev.understudy.routing.RouteCause;
import dev.understudy.routing.RoutingRepository;
import dev.understudy.routing.RoutingService;
import dev.understudy.support.Fixtures;
import dev.understudy.support.TestDatabase;
import io.camunda.client.CamundaClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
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
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final ProcessWatcher watcher =
      new ProcessWatcher(challengers, graduation, definitions, routing, Fixtures.properties(), Fixtures.metrics(registry));

  private final String original = process();
  private String graduated;
  private String child;

  @BeforeEach
  void graduate() {
    provenChallenger(1);
    deployed(1, original);
    GraduationProposal proposal = graduation.propose(TASK);
    graduated = file(proposal.processFile());
    child = file(proposal.childProcessFile());
    deployedChild(1, child);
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
    assertThat(routing.route(TASK, 1, 7L, 7L, CONFIDENT, Map.of("claimAmount", 240)).cause()).isEqualTo(RouteCause.PROCESS_CHANGED);
    assertThat(history()).containsExactly("- > SHADOW", "SHADOW > GRADUATED", "GRADUATED > GRADUATED");

    assertThatThrownBy(() -> graduation.confirmProcess(TASK, 2))
        .isInstanceOf(ConflictException.class).hasMessageContaining("is 3, not 2");
    graduation.confirmProcess(TASK, 3);
    watcher.checkProcesses();

    assertThat(pause()).isNull();
    assertThat(routing.route(TASK, 1, 8L, 8L, CONFIDENT, Map.of("claimAmount", 240)).cause()).isIn(RouteCause.CONFIDENT, RouteCause.AUDIT_SAMPLE);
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
    routing.route(TASK, 1, 7L, 7L, CONFIDENT, Map.of("claimAmount", 240));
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
    Challenger demoted = challengers.demote(TASK, "new process");
    rows.updateStatus(demoted, ChallengerStatus.RETIRED, "replaced by v2");
    provenChallenger(2);
    deployed(3, slowerTimer());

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

  @Test
  void anEditedChildProcessSendsEveryCaseToPeopleUntilAnOperatorConfirmsThatVersion() {
    deployed(2, graduated);
    deployedChild(2, unrouted("5"));
    watcher.checkProcesses();

    assertThat(pause().reason()).isEqualTo("version 2 of the generated process understudy_process_claim_triage__triage_claim"
        + " differs from the approved one: changed understudy_routes");
    assertThat(routing.route(TASK, 1, 7L, 7L, CONFIDENT, Map.of("claimAmount", 240)).cause()).isEqualTo(RouteCause.PROCESS_CHANGED);

    deployedChild(3, unrouted("7"));
    assertThatThrownBy(() -> graduation.confirmProcess(TASK, 2))
        .as("version 3 is not the one the operator was told about")
        .isInstanceOf(ConflictException.class).hasMessageContaining("changed again");
    watcher.checkProcesses();
    graduation.confirmProcess(TASK, 2);
    watcher.checkProcesses();
    assertThat(pause()).isNull();

    deployedChild(4, unrouted("9"));
    watcher.checkProcesses();
    assertThat(pause()).isNotNull();
    deployedChild(5, child);
    watcher.checkProcesses();
    assertThat(pause()).as("the generated process is deployed again").isNull();
  }

  @Test
  void aConfirmationNeverEndsAPauseForANewerChange() {
    deployed(2, slowerTimer());
    watcher.checkProcesses();
    Challenger asRead = challengers.current(TASK).orElseThrow();
    challengers.pause(asRead, 3, "process version 3 differs from the approved one: removed triage");

    assertThat(challengers.resume(asRead, "process version 2 confirmed")).isFalse();
    assertThat(pause().processVersion()).isEqualTo(3);
  }

  @Test
  void aProcessThatCannotBeCheckedForTooLongPausesTheChallenger() {
    deployed(2, graduated);
    watcher.checkProcesses();
    when(definitions.latest(eq(TASK), any())).thenThrow(new IllegalStateException("search is down"));

    watcher.checkProcesses();
    assertThat(pause()).as("not yet").isNull();
    assertThat(registry.get("understudy.process.check.failures").tag("process", TASK.processId()).counter().count()).isEqualTo(1);

    database.jdbc().sql("UPDATE challenger SET status_changed_at = :at, process_checked_at = :at")
        .param("at", Timestamp.from(Instant.parse("2026-12-01T10:00:00Z"))).update();
    watcher.checkProcesses();
    assertThat(pause().reason()).isEqualTo("the process could not be checked for changes since 2026-12-01T10:00:00Z");

    doReturn(new Deployed(2, 2, graduated)).when(definitions).latest(eq(TASK), any());
    watcher.checkProcesses();
    assertThat(pause()).isNull();
  }

  /** A child that no longer retries its route step as often: any edit will do. */
  private String unrouted(String retries) {
    String changed = child.replace("type=\"understudy-route\" retries=\"3\"", "type=\"understudy-route\" retries=\"" + retries + "\"")
        .replace("retries=\"3\" type=\"understudy-route\"", "retries=\"" + retries + "\" type=\"understudy-route\"");
    assertThat(changed).isNotEqualTo(child);
    return changed;
  }

  private void deployedChild(int version, String xml) {
    TaskRef childProcess = TASK.inProcess(TASK.childProcessId());
    when(definitions.latest(eq(childProcess), any())).thenReturn(new Deployed(100 + version, version, xml));
    when(definitions.latestXml(childProcess)).thenReturn(xml);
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

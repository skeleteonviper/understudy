package dev.understudy.evidence;

import static dev.understudy.support.Fixtures.APPROVE;
import static dev.understudy.support.Fixtures.REVIEW;
import static dev.understudy.support.Fixtures.TASK;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import dev.understudy.capture.ObservationRepository;
import dev.understudy.capture.TaskEvent;
import dev.understudy.capture.TaskEvent.Lifecycle;
import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerRepository;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.challenger.PredictionRepository;
import dev.understudy.dmn.DmnExporter;
import dev.understudy.domain.BusyException;
import dev.understudy.domain.NotFoundException;
import dev.understudy.domain.TaskRef;
import dev.understudy.graduation.BpmnGraduator;
import dev.understudy.graduation.GraduationFileRepository;
import dev.understudy.graduation.GraduationReport;
import dev.understudy.graduation.GraduationService;
import dev.understudy.graduation.ProcessDefinitionSource;
import dev.understudy.learning.Backtest;
import dev.understudy.learning.DecisionTree.Verdict;
import dev.understudy.routing.RouteCause;
import dev.understudy.routing.RouteDecision;
import dev.understudy.routing.RoutingRepository;
import dev.understudy.support.Fixtures;
import dev.understudy.support.TestDatabase;
import io.camunda.client.CamundaClient;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/** What an auditor finds in an evidence pack, read back from a real database. */
class EvidenceServiceTest {

  private static final Instant T0 = Instant.parse("2026-12-01T09:00:00Z");
  private static final String REPORT = "# Graduation of `claim-triage:triage-claim`\n";
  private static final String STORED_DMN = "<definitions id=\"as-deployed\"/>";

  private final TestDatabase database = new TestDatabase();
  private final ChallengerRepository challengerRows = new ChallengerRepository(database.jdbc(), database.json());
  private final PredictionRepository predictions = new PredictionRepository(database.jdbc(), database.json());
  private final ObservationRepository observations = new ObservationRepository(database.jdbc(), database.json());
  private final GraduationFileRepository proposals = new GraduationFileRepository(database.jdbc());
  private final ChallengerService challengers =
      new ChallengerService(challengerRows, predictions, observations, Fixtures.properties(), Fixtures.metrics());
  private final EvidenceService evidence = new EvidenceService(
      challengers,
      new GraduationService(challengers, proposals, mock(ProcessDefinitionSource.class), mock(BpmnGraduator.class),
          new DmnExporter(), new GraduationReport(), mock(CamundaClient.class),
          new TransactionTemplate(database.transactions()), Fixtures.properties()),
      new EvidenceRepository(database.dataSource(), database.json()),
      new EvidenceReadme(),
      database.json(),
      Fixtures.properties(),
      database.transactions());

  private Challenger first;

  /**
   * Challenger v1 predicted four tasks: one agreed, one disagreed, one abstention and one still
   * open. It was graduated, routed three cases and demoted; v2 replaced it and routed one case.
   */
  @BeforeEach
  void history() {
    first = challengerRows.insert(TASK, 1, Fixtures.tree(), new Backtest(40, 10, 0.9, 0.8, 1), null, null, null, "trained on 50 decisions")
        .orElseThrow();
    predict(101, Map.of("claimAmount", 300, "claimType", "GLASS"), Optional.of(new Verdict(APPROVE, 0.95, "R1")));
    decide(101, Map.of("claimAmount", 300, "claimType", "GLASS"), APPROVE);
    predict(102, Map.of("claimAmount", 400, "claimType", "THEFT"), Optional.of(new Verdict(APPROVE, 0.95, "R1")));
    decide(102, Map.of("claimAmount", 400, "claimType", "THEFT"), REVIEW);
    predict(103, Map.of("claimType", "GLASS"), Optional.empty());
    decide(103, Map.of("claimType", "GLASS"), REVIEW);
    predict(104, Map.of("claimAmount", 5000, "claimType", "THEFT"), Optional.of(new Verdict(REVIEW, 0.6, "R2")));

    Challenger graduated = challengerRows.updateStatus(first, ChallengerStatus.GRADUATED, "confident agreement 100.0%");
    proposals.save(TASK, 1, Map.of(first.decisionId() + ".dmn", STORED_DMN, "GRADUATION.md", REPORT));
    RoutingRepository routings = new RoutingRepository(database.jdbc());
    routings.insert(TASK, 1, 7001L, 7001L, new RouteDecision(RouteCause.CONFIDENT, "confident, rule R1", 0.95));
    routings.insert(TASK, 1, 7002L, 7002L, new RouteDecision(RouteCause.AUDIT_SAMPLE, "audit sample", 0.95));
    routings.insert(TASK, 1, 7003L, 7003L, new RouteDecision(RouteCause.NO_RESULT, "no challenger result", null));
    Challenger demoted = challengerRows.updateStatus(graduated, ChallengerStatus.DEMOTED, "manual: new regulation");
    challengerRows.updateStatus(demoted, ChallengerStatus.RETIRED, "replaced by v2");
    challengerRows.insert(TASK, 2, Fixtures.tree(), new Backtest(60, 15, 0.8, 0.7, 0.9), null, null, null, "trained on 75 decisions");
    routings.insert(TASK, 2, 7004L, 7004L, new RouteDecision(RouteCause.NOT_GRADUATED, "challenger v2 is SHADOW", null));
  }

  @AfterEach
  void close() {
    database.close();
  }

  @Test
  void aGraduatedVersionsPackHoldsTheReportTheDeployedRulesAndItsWholeRecord() throws IOException {
    EvidencePack pack = evidence.pack(TASK, 1);
    Map<String, String> files = unzip(pack);

    String folder = "understudy-evidence-" + TASK.slug() + "-v1/";
    assertThat(pack.fileName()).isEqualTo("understudy-evidence-" + TASK.slug() + "-v1.zip");
    assertThat(files.keySet()).containsExactly(
        folder + "README.md",
        folder + "GRADUATION.md",
        folder + first.decisionId() + "-v1.dmn",
        folder + "backtest.json",
        folder + "predictions.jsonl",
        folder + "disagreements.jsonl",
        folder + "routing.jsonl",
        folder + "status-history.jsonl");
    assertThat(files.get(folder + "GRADUATION.md")).isEqualTo(REPORT);
    assertThat(files.get(folder + first.decisionId() + "-v1.dmn")).isEqualTo(STORED_DMN);
    assertThat(files.get(folder + "README.md"))
        .startsWith("# Evidence pack: `" + TASK + "` challenger v1")
        .contains("| Status at export | RETIRED: replaced by v2 |", "on 50 past decisions", "min-confidence 0.9",
            "`predictions.jsonl`", "`status-history.jsonl`");

    JsonNode backtest = json(files.get(folder + "backtest.json"));
    assertThat(backtest.get("trainSize").asInt()).isEqualTo(40);
    assertThat(backtest.get("confidentCoverage").asDouble()).isEqualTo(0.8);
  }

  @Test
  void everyPredictionComesWithThePersonsDecisionAndOnlyTheAllowListedInputs() throws IOException {
    Map<String, String> files = unzip(evidence.pack(TASK, 1));
    String folder = "understudy-evidence-" + TASK.slug() + "-v1/";

    List<JsonNode> rows = jsonLines(files.get(folder + "predictions.jsonl"));
    assertThat(rows).extracting(row -> row.get("userTaskKey").asLong()).containsExactly(101L, 102L, 103L, 104L);

    JsonNode agreed = rows.get(0);
    assertThat(agreed.get("processInstanceKey").asLong()).isEqualTo(9101L);
    assertThat(agreed.get("inputs").propertyNames()).containsExactlyInAnyOrder("claimAmount", "claimType");
    assertThat(agreed.get("inputs").get("claimAmount").asInt()).isEqualTo(300);
    assertThat(agreed.get("predicted").asString()).isEqualTo("APPROVE");
    assertThat(agreed.get("confidence").asDouble()).isEqualTo(0.95);
    assertThat(agreed.get("ruleId").asString()).isEqualTo("R1");
    assertThat(agreed.get("taskStatus").asString()).isEqualTo("DECIDED");
    assertThat(agreed.get("humanDecision").asString()).isEqualTo("APPROVE");
    assertThat(agreed.get("decidedBy").asString()).isEqualTo("dana");
    assertThat(Instant.parse(agreed.get("decidedAt").asString())).isEqualTo(T0.plusSeconds(3600 + 101));
    assertThat(agreed.get("agreed").asBoolean()).isTrue();

    JsonNode abstained = rows.get(2);
    assertThat(abstained.get("predicted").isNull()).isTrue();
    assertThat(abstained.get("agreed").isNull()).isTrue();
    assertThat(abstained.get("humanDecision").asString()).isEqualTo("REVIEW");

    JsonNode open = rows.get(3);
    assertThat(open.get("taskStatus").asString()).isEqualTo("OPEN");
    assertThat(open.get("humanDecision").isNull()).isTrue();
    assertThat(open.get("decidedAt").isNull()).isTrue();

    List<JsonNode> disagreements = jsonLines(files.get(folder + "disagreements.jsonl"));
    assertThat(disagreements).singleElement().satisfies(row -> {
      assertThat(row.get("userTaskKey").asLong()).isEqualTo(102L);
      assertThat(row.get("predicted").asString()).isEqualTo("APPROVE");
      assertThat(row.get("humanDecision").asString()).isEqualTo("REVIEW");
    });
  }

  @Test
  void theRoutingTrailAndStatusHistoryAreThoseOfTheVersion() throws IOException {
    Map<String, String> files = unzip(evidence.pack(TASK, 1));
    String folder = "understudy-evidence-" + TASK.slug() + "-v1/";

    List<JsonNode> routing = jsonLines(files.get(folder + "routing.jsonl"));
    assertThat(routing).extracting(row -> row.get("processInstanceKey").asLong()).containsExactly(7001L, 7002L, 7003L);
    assertThat(routing.get(0).get("route").asString()).isEqualTo("AUTO");
    assertThat(routing.get(0).get("reason").asString()).isEqualTo("confident, rule R1");
    assertThat(routing.get(2).get("confidence").isNull()).isTrue();
    assertThat(routing.get(2).get("routedAt").asString()).isNotBlank();

    List<JsonNode> history = jsonLines(files.get(folder + "status-history.jsonl"));
    assertThat(history).extracting(row -> row.get("fromStatus").isNull() ? "-" : row.get("fromStatus").asString())
        .containsExactly("-", "SHADOW", "GRADUATED", "DEMOTED");
    assertThat(history).extracting(row -> row.get("status").asString() + ": " + row.get("reason").asString())
        .containsExactly(
            "SHADOW: trained on 50 decisions",
            "GRADUATED: confident agreement 100.0%",
            "DEMOTED: manual: new regulation",
            "RETIRED: replaced by v2");
    assertThat(history).allSatisfy(row -> assertThat(Instant.parse(row.get("changedAt").asString())).isNotNull());
  }

  @Test
  void theCurrentChallengersPackHasGeneratedRulesAndNoReportBeforeGraduation() throws IOException {
    EvidencePack pack = evidence.pack(TASK);
    Map<String, String> files = unzip(pack);
    String folder = "understudy-evidence-" + TASK.slug() + "-v2/";

    assertThat(pack.challengerVersion()).isEqualTo(2);
    assertThat(files).doesNotContainKey(folder + "GRADUATION.md");
    assertThat(files.get(folder + first.decisionId() + "-v2.dmn")).contains("<decision id=\"" + first.decisionId() + "\"");
    assertThat(files.get(folder + "README.md")).contains("never graduated");
    assertThat(files.get(folder + "predictions.jsonl")).isEmpty();
    assertThat(jsonLines(files.get(folder + "routing.jsonl")))
        .singleElement().satisfies(row -> assertThat(row.get("processInstanceKey").asLong()).isEqualTo(7004L));
    assertThat(jsonLines(files.get(folder + "status-history.jsonl"))).hasSize(1);
  }

  @Test
  void aDownloadHoldsNoTransactionAndOnlyAFewRunAtOnce() throws IOException {
    EvidencePack pack = evidence.pack(TASK, 1);
    EvidenceService.Export slow = evidence.export(pack);
    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
    EvidenceService.Export slower = evidence.export(pack);

    assertThatThrownBy(() -> evidence.export(pack)).isInstanceOf(BusyException.class);

    slow.close();
    evidence.export(pack).close();
    slower.close();
  }

  @Test
  void anEarlierProposalOfTheSameVersionIsKept() throws IOException {
    proposals.save(TASK, 1, Map.of(first.decisionId() + ".dmn", STORED_DMN, "GRADUATION.md", "the second report"));

    Map<String, String> files = unzip(evidence.pack(TASK, 1));

    String folder = "understudy-evidence-" + TASK.slug() + "-v1/";
    assertThat(files.get(folder + "GRADUATION.md")).isEqualTo("the second report");
    assertThat(files.get(folder + "earlier-proposals/1/GRADUATION.md")).isEqualTo(REPORT);
    assertThat(proposals.load(TASK, 1)).hasSize(2).containsEntry("GRADUATION.md", "the second report");
  }

  @Test
  void aMissingChallengerOrVersionIsNotFound() {
    assertThatThrownBy(() -> evidence.pack(TASK, 3))
        .isInstanceOf(NotFoundException.class)
        .hasMessage("Challenger v3 of %s does not exist", TASK);
    assertThatThrownBy(() -> evidence.pack(new TaskRef("onboarding", "review-documents")))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("No challenger has been trained");
  }

  private void predict(long key, Map<String, Object> inputs, Optional<Verdict> verdict) {
    observations.open(new TaskEvent(Lifecycle.CREATING, TASK, key, 9000 + key, null, inputs, T0.plusSeconds(key)), inputs);
    predictions.save(key, first.id(), verdict);
  }

  private void decide(long key, Map<String, Object> inputs, String outcome) {
    observations.decide(
        new TaskEvent(Lifecycle.COMPLETING, TASK, key, 9000 + key, "dana", inputs, T0.plusSeconds(3600 + key)),
        inputs, outcome);
    predictions.score(key, outcome);
  }

  private Map<String, String> unzip(EvidencePack pack) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (EvidenceService.Export export = evidence.export(pack)) {
      export.sendTo(out);
      assertThat(export.size()).isEqualTo(out.size());
    }
    Map<String, String> files = new LinkedHashMap<>();
    try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(out.toByteArray()), UTF_8)) {
      for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        files.put(entry.getName(), new String(zip.readAllBytes(), UTF_8));
      }
    }
    return files;
  }

  private JsonNode json(String text) {
    return database.json().readTree(text);
  }

  private List<JsonNode> jsonLines(String text) {
    return text.lines().map(this::json).toList();
  }
}

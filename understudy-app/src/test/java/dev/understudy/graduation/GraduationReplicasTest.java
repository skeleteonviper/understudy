package dev.understudy.graduation;

import static dev.understudy.support.Fixtures.APPROVE;
import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.understudy.capture.ObservationRepository;
import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerRepository;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.PredictionRepository;
import dev.understudy.dmn.DmnExporter;
import dev.understudy.domain.ConflictException;
import dev.understudy.learning.Backtest;
import dev.understudy.learning.DecisionTree.Verdict;
import dev.understudy.support.Fixtures;
import dev.understudy.support.Replicas;
import dev.understudy.support.Replicas.Outcome;
import dev.understudy.support.TestDatabase;
import io.camunda.client.CamundaClient;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Two replicas behind a load balancer graduate the same task at the same moment, against the real
 * database: exactly one graduation wins, and every replica then serves the same stored proposal.
 */
class GraduationReplicasTest {

  private final TestDatabase database = new TestDatabase();
  private final Replicas replicas = new Replicas(database);

  @AfterEach
  void close() {
    database.close();
  }

  @Test
  void twoReplicasGraduatingAtOnceGraduateOnceAndStoreOneProposal() {
    Challenger shadow = provenChallenger();
    GraduationService replica = graduationService();

    List<Outcome<GraduationProposal>> outcomes = replicas.run(() -> replica.propose(TASK));

    assertThat(outcomes).filteredOn(Outcome::succeeded).hasSize(1);
    assertThat(outcomes).filteredOn(outcome -> !outcome.succeeded())
        .singleElement()
        .satisfies(lost -> assertThat(lost.failure())
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("is no longer SHADOW"));
    assertThat(database.jdbc().sql("SELECT status FROM challenger WHERE id = :id").param("id", shadow.id())
        .query(String.class).single()).isEqualTo("GRADUATED");
    assertThat(database.jdbc().sql("SELECT COUNT(*) FROM graduation_file").query(Long.class).single()).isEqualTo(4);
    assertThat(database.jdbc().sql("""
            SELECT COUNT(*) FROM challenger_status_change WHERE challenger_id = :id AND status = 'GRADUATED'""")
        .param("id", shadow.id()).query(Long.class).single()).isEqualTo(1);

    // Any replica, not only the one that graduated, serves the proposal.
    assertThat(graduationService().archive(TASK).fileName()).isEqualTo("understudy-" + TASK.slug() + "-v1.zip");
  }

  /** A shadow challenger with ten confident shadow predictions people agreed with: ready to graduate. */
  private Challenger provenChallenger() {
    Challenger shadow = new ChallengerRepository(database.jdbc(), database.json())
        .insert(TASK, 1, Fixtures.tree(), new Backtest(40, 10, 1, 1, 1), null, null, null, "trained")
        .orElseThrow();
    PredictionRepository predictions = new PredictionRepository(database.jdbc(), database.json());
    for (long key = 1; key <= Fixtures.GRADUATION.minShadowDecisions(); key++) {
      predictions.save(key, shadow.id(), Optional.of(new Verdict(APPROVE, 0.95, "R1")));
      predictions.score(key, APPROVE);
    }
    return shadow;
  }

  /** One replica's graduation service; both replicas meet after reading the cluster, before graduating. */
  private GraduationService graduationService() {
    ChallengerService challengers = new ChallengerService(
        new ChallengerRepository(replicas.jdbc(), database.json()),
        new PredictionRepository(replicas.jdbc(), database.json()),
        new ObservationRepository(replicas.jdbc(), database.json()),
        Fixtures.properties(),
        Fixtures.metrics());
    ProcessDefinitionSource definitions = mock(ProcessDefinitionSource.class);
    when(definitions.latestXml(TASK)).thenReturn("<definitions id=\"original\"/>");
    BpmnGraduator graduator = mock(BpmnGraduator.class);
    when(graduator.rewrite(eq("<definitions id=\"original\"/>"), any())).thenAnswer(invocation -> {
      replicas.meet();
      return new GraduatedModels("<definitions id=\"parent\"/>", GraduationSpec.childProcessId(TASK), "<child/>");
    });
    return new GraduationService(
        challengers, new GraduationFileRepository(replicas.jdbc()), definitions, graduator, new DmnExporter(),
        new GraduationReport(), mock(CamundaClient.class), replicas.transactions(), Fixtures.properties());
  }
}

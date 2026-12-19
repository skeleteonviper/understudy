package dev.understudy.evidence;

import static java.nio.charset.StandardCharsets.UTF_8;

import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.domain.NotFoundException;
import dev.understudy.domain.TaskRef;
import dev.understudy.graduation.GraduationProposal;
import dev.understudy.graduation.GraduationService;
import dev.understudy.graduation.GraduationService.Download;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Exports everything Understudy knows about one challenger version as a zip a risk or compliance
 * team can file: the report it was graduated with, its rules, its backtest, every prediction with
 * the person's decision, every disagreement, the routing audit trail and its status history.
 *
 * <p>Rows are machine-readable JSON Lines, written straight to the response while they are read, in
 * one read-only, repeatable-read transaction: the files describe a single moment, even while
 * people keep deciding tasks, and a large pack never has to fit in memory.
 */
@Service
public class EvidenceService {

  static final String README = "README.md";
  static final String BACKTEST = "backtest.json";
  static final String PREDICTIONS = "predictions.jsonl";
  static final String DISAGREEMENTS = "disagreements.jsonl";
  static final String ROUTING = "routing.jsonl";
  static final String STATUS_HISTORY = "status-history.jsonl";

  private final ChallengerService challengers;
  private final GraduationService graduation;
  private final EvidenceRepository evidence;
  private final EvidenceReadme readme;
  private final JsonMapper json;
  private final UnderstudyProperties properties;
  private final TransactionTemplate snapshot;

  public EvidenceService(
      ChallengerService challengers,
      GraduationService graduation,
      EvidenceRepository evidence,
      EvidenceReadme readme,
      JsonMapper json,
      UnderstudyProperties properties,
      PlatformTransactionManager transactionManager) {
    this.challengers = challengers;
    this.graduation = graduation;
    this.evidence = evidence;
    this.readme = readme;
    this.json = json;
    this.properties = properties;
    this.snapshot = new TransactionTemplate(transactionManager);
    snapshot.setReadOnly(true);
    snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
  }

  /**
   * The pack of the task's current challenger.
   *
   * @throws NotFoundException when no challenger has been trained for the task
   */
  public EvidencePack pack(TaskRef task) {
    Challenger current = challengers.current(task)
        .orElseThrow(() -> new NotFoundException("No challenger has been trained for " + task));
    return new EvidencePack(task, current.version());
  }

  /**
   * The pack of one challenger version, retired or not.
   *
   * @throws NotFoundException when the task has no such version
   */
  public EvidencePack pack(TaskRef task, int version) {
    challengers.challenger(task, version)
        .orElseThrow(() -> new NotFoundException("Challenger v%d of %s does not exist".formatted(version, task)));
    return new EvidencePack(task, version);
  }

  /** Writes the pack as a zip archive. The stream is finished, not closed. */
  public void write(EvidencePack pack, OutputStream out) throws IOException {
    ZipOutputStream zip = new ZipOutputStream(out, UTF_8);
    try {
      snapshot.executeWithoutResult(status -> writeEntries(pack, zip));
    } catch (UncheckedIOException e) {
      throw e.getCause();
    }
    zip.finish();
  }

  private void writeEntries(EvidencePack pack, ZipOutputStream zip) {
    Challenger challenger = challengers.challenger(pack.task(), pack.challengerVersion()).orElseThrow();
    Optional<String> report = graduation.report(challenger);
    Download decision = graduation.decision(challenger);
    String folder = pack.name() + "/";
    entry(zip, folder + README, readme.render(
        challenger, decision.fileName(), report.isPresent(), properties.graduation(), Instant.now()).getBytes(UTF_8));
    report.ifPresent(markdown -> entry(zip, folder + GraduationProposal.REPORT_FILE, markdown.getBytes(UTF_8)));
    entry(zip, folder + decision.fileName(), decision.content());
    entry(zip, folder + BACKTEST, json.writeValueAsBytes(challenger.backtest()));
    lines(zip, folder + PREDICTIONS, sink -> evidence.predictions(challenger.id(), false, sink));
    lines(zip, folder + DISAGREEMENTS, sink -> evidence.predictions(challenger.id(), true, sink));
    lines(zip, folder + ROUTING, sink -> evidence.routings(pack.task(), pack.challengerVersion(), sink));
    lines(zip, folder + STATUS_HISTORY, sink -> evidence.statusChanges(challenger.id(), sink));
  }

  private static void entry(ZipOutputStream zip, String name, byte[] content) {
    try {
      zip.putNextEntry(new ZipEntry(name));
      zip.write(content);
      zip.closeEntry();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** One JSON object per row and line. */
  private void lines(ZipOutputStream zip, String name, Consumer<Consumer<Object>> rows) {
    try {
      zip.putNextEntry(new ZipEntry(name));
      rows.accept(row -> {
        try {
          zip.write(json.writeValueAsBytes(row));
          zip.write('\n');
        } catch (IOException e) {
          throw new UncheckedIOException(e);
        }
      });
      zip.closeEntry();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}

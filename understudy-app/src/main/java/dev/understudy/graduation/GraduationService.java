package dev.understudy.graduation;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;

import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.challenger.Readiness;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.TaskPolicy;
import dev.understudy.dmn.DecisionRules;
import dev.understudy.dmn.DmnExporter;
import dev.understudy.domain.ConflictException;
import dev.understudy.domain.NotFoundException;
import dev.understudy.domain.TaskRef;
import io.camunda.client.CamundaClient;
import io.camunda.client.api.response.DeploymentEvent;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Turns a challenger that has proven itself into deployable Camunda 8 artifacts, and deploys them.
 *
 * <p>Graduating is deliberately a two-step act. {@link #propose} writes the rewritten parent
 * process, the generated child process, the DMN decision and the evidence report to disk and marks
 * the challenger graduated; a person reviews them; {@link #deploy} then ships the three models in a
 * single deployment. Until the new process version is deployed nothing changes in production, and
 * after it is, the kill switch (demotion) still sends every case back to people instantly.
 *
 * <p>A proposal is written to a staging folder and moved into place in one rename, and the challenger
 * is marked graduated only after that, so the folder of a version is never half-written and a
 * graduated challenger always has its files. If the status change loses a race, the previous files
 * are put back.
 */
@Service
public class GraduationService {

  private static final Logger log = LoggerFactory.getLogger(GraduationService.class);

  private static final String STAGING_PREFIX = ".staging-";
  private static final String REPLACED_PREFIX = ".replaced-";

  private final ChallengerService challengers;
  private final ProcessDefinitionSource definitions;
  private final BpmnGraduator graduator;
  private final DmnExporter dmnExporter;
  private final GraduationReport report;
  private final CamundaClient client;
  private final UnderstudyProperties properties;

  /** Serialises graduations of the same task on this node; other nodes are fenced by the status change. */
  private final Map<TaskRef, Lock> locks = new ConcurrentHashMap<>();

  public GraduationService(
      ChallengerService challengers,
      ProcessDefinitionSource definitions,
      BpmnGraduator graduator,
      DmnExporter dmnExporter,
      GraduationReport report,
      CamundaClient client,
      UnderstudyProperties properties) {
    this.challengers = challengers;
    this.definitions = definitions;
    this.graduator = graduator;
    this.dmnExporter = dmnExporter;
    this.report = report;
    this.client = client;
    this.properties = properties;
  }

  /** A file for download. */
  public record Download(String fileName, byte[] content) {}

  /** What one deployment of a proposal created in the cluster. */
  public record Deployment(long deploymentKey, List<DeployedResource> resources) {}

  /**
   * @param type {@code process} or {@code decision}
   * @param id the BPMN process id or DMN decision id
   * @param version the version the cluster assigned
   * @param key the process definition key or decision key
   */
  public record DeployedResource(String type, String id, int version, long key) {}

  /**
   * Generates the graduation files from the latest deployed version of the task's process and marks
   * the challenger graduated.
   *
   * @throws NotFoundException when the task has no policy or no challenger, or its process is not deployed
   * @throws ConflictException listing the blockers when the challenger has not earned graduation; this
   *     is checked before the cluster is called or anything is written
   */
  public GraduationProposal propose(TaskRef task) {
    TaskPolicy policy = properties.policy(task)
        .orElseThrow(() -> new NotFoundException("No Understudy policy is configured for " + task));
    Challenger challenger = current(task);
    Readiness readiness = challengers.readiness(challenger);
    if (!readiness.ready()) {
      throw new ConflictException(
          "Challenger v%d of %s is not ready to graduate".formatted(challenger.version(), task), readiness.blockers());
    }
    Lock lock = locks.computeIfAbsent(task, ignored -> new ReentrantLock());
    lock.lock();
    try {
      return challenger.status() == ChallengerStatus.DEMOTED
          ? regraduate(challenger, policy)
          : graduate(challenger, policy);
    } finally {
      lock.unlock();
    }
  }

  /**
   * The current challenger's proposal as a zip archive.
   *
   * @throws NotFoundException when the task has no challenger or no proposal was generated for it
   * @throws ConflictException when files of the proposal are missing
   */
  public Download archive(TaskRef task) {
    GraduationProposal proposal = GraduationProposal.of(current(task));
    Path directory = proposal.directoryIn(properties.outputDir());
    if (!Files.isDirectory(directory)) {
      throw new NotFoundException("No graduation has been proposed for challenger v%d of %s"
          .formatted(proposal.challengerVersion(), task));
    }
    requireFiles(proposal, proposal.files());
    String folder = task.slug() + "-v" + proposal.challengerVersion();
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
      for (String file : proposal.files()) {
        zip.putNextEntry(new ZipEntry(folder + "/" + file));
        Files.copy(directory.resolve(file), zip);
        zip.closeEntry();
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Could not archive the graduation proposal of " + task, e);
    }
    return new Download("understudy-" + folder + ".zip", bytes.toByteArray());
  }

  /**
   * Deploys the graduated challenger's decision, child process and rewritten parent process in one
   * deployment. They must travel together: the child process binds the decision with binding type
   * {@code deployment}, which resolves only within the deployment the process came with.
   *
   * @throws NotFoundException when the task has no challenger
   * @throws ConflictException when the challenger is not graduated or files of its proposal are missing
   */
  public Deployment deploy(TaskRef task) {
    Challenger challenger = current(task);
    if (challenger.status() != ChallengerStatus.GRADUATED) {
      throw new ConflictException("Challenger v%d of %s is %s; only a graduated challenger can be deployed"
          .formatted(challenger.version(), task, challenger.status()));
    }
    GraduationProposal proposal = GraduationProposal.of(challenger);
    Path directory = requireFiles(proposal, proposal.deploymentResources());
    DeploymentEvent event = client.newDeployResourceCommand()
        .addResourceBytes(read(directory.resolve(proposal.decisionFile())), proposal.decisionFile())
        .addResourceBytes(read(directory.resolve(proposal.childProcessFile())), proposal.childProcessFile())
        .addResourceBytes(read(directory.resolve(proposal.processFile())), proposal.processFile())
        .send()
        .join();
    List<DeployedResource> resources = Stream.concat(
            event.getDecisions().stream()
                .map(decision -> new DeployedResource(
                    "decision", decision.getDmnDecisionId(), decision.getVersion(), decision.getDecisionKey())),
            event.getProcesses().stream()
                .map(process -> new DeployedResource(
                    "process", process.getBpmnProcessId(), process.getVersion(), process.getProcessDefinitionKey())))
        .toList();
    log.info("Deployed graduation of {} (challenger v{}) as deployment {}: {}",
        task, challenger.version(), event.getKey(), resources);
    return new Deployment(event.getKey(), resources);
  }

  /**
   * The current challenger as a DMN decision table, for review before graduation.
   *
   * @throws NotFoundException when the task has no challenger
   */
  public Download decision(TaskRef task) {
    Challenger challenger = current(task);
    String xml = decisionXml(challenger, DecisionRules.from(challenger.tree()));
    return new Download(challenger.decisionId() + "-v" + challenger.version() + ".dmn", xml.getBytes(UTF_8));
  }

  private GraduationProposal graduate(Challenger challenger, TaskPolicy policy) {
    TaskRef task = challenger.task();
    GraduationSpec spec = new GraduationSpec(
        task, challenger.decisionId(), policy.outcome(), challenger.version(), properties.workers().routeJobType());
    GraduatedModels models = graduator.rewrite(definitions.latestXml(task.processId()), spec);
    DecisionRules rules = DecisionRules.from(challenger.tree());

    GraduationProposal proposal = GraduationProposal.of(challenger);
    Map<String, String> files = new LinkedHashMap<>();
    files.put(proposal.decisionFile(), decisionXml(challenger, rules));
    files.put(proposal.childProcessFile(), models.childXml());
    files.put(proposal.processFile(), models.parentXml());
    files.put(proposal.reportFile(), report.render(
        challenger, rules, challengers.liveStats(challenger), properties.graduation(), policy.outcome(), Instant.now()));

    Path directory = proposal.directoryIn(properties.outputDir());
    Optional<Path> replaced = publish(directory, files);
    try {
      challengers.markGraduated(challenger);
    } catch (RuntimeException statusChangeFailed) {
      restore(directory, replaced);
      throw statusChangeFailed;
    }
    replaced.ifPresent(GraduationService::deleteRecursively);
    log.info("Graduated challenger v{} of {}; review and deploy the files in {}", challenger.version(), task, directory);
    return proposal;
  }

  /**
   * A demoted challenger that has earned graduation again is already deployed: its child process
   * still routes by its version, so lifting the demotion is enough. The deployed parent now holds a
   * call activity instead of the user task, so it could not be rewritten a second time anyway.
   */
  private GraduationProposal regraduate(Challenger challenger, TaskPolicy policy) {
    GraduationProposal proposal = GraduationProposal.of(challenger);
    if (!Files.isDirectory(proposal.directoryIn(properties.outputDir()))) {
      return graduate(challenger, policy);
    }
    challengers.markGraduated(challenger);
    log.info("Graduated challenger v{} of {} again; its deployed processes route to it from the next case",
        challenger.version(), challenger.task());
    return proposal;
  }

  /** A tree the DMN cannot express exactly (see {@link DmnExporter#export}) is a conflict, not a bad request. */
  private String decisionXml(Challenger challenger, DecisionRules rules) {
    String name = "Understudy: %s v%d".formatted(challenger.task(), challenger.version());
    try {
      return dmnExporter.export(rules, challenger.decisionId(), name);
    } catch (IllegalArgumentException inexpressible) {
      throw new ConflictException(
          "Challenger v%d of %s cannot be exported as DMN".formatted(challenger.version(), challenger.task()),
          List.of(inexpressible.getMessage()));
    }
  }

  private Challenger current(TaskRef task) {
    return challengers.current(task)
        .orElseThrow(() -> new NotFoundException("No challenger has been trained for " + task));
  }

  /** The proposal's folder, once every named file is known to be in it. */
  private Path requireFiles(GraduationProposal proposal, List<String> names) {
    Path directory = proposal.directoryIn(properties.outputDir());
    List<String> missing = names.stream()
        .filter(name -> !Files.isRegularFile(directory.resolve(name)))
        .map(name -> "missing file " + proposal.directory() + "/" + name)
        .toList();
    if (!missing.isEmpty()) {
      throw new ConflictException("The graduation proposal of challenger v%d of %s is incomplete; demote and graduate again"
          .formatted(proposal.challengerVersion(), proposal.task()), missing);
    }
    return directory;
  }

  /**
   * Writes the files to a staging folder next to the target and renames it into place. Returns the
   * folder it replaced, kept aside until the caller knows whether to restore or delete it.
   */
  private static Optional<Path> publish(Path directory, Map<String, String> files) {
    try {
      Path parent = Files.createDirectories(directory.getParent());
      Path staging = Files.createTempDirectory(parent, STAGING_PREFIX);
      try {
        for (Map.Entry<String, String> file : files.entrySet()) {
          Files.writeString(staging.resolve(file.getKey()), file.getValue(), UTF_8);
        }
        Optional<Path> replaced = Files.exists(directory)
            ? Optional.of(Files.move(directory, parent.resolve(REPLACED_PREFIX + UUID.randomUUID()), ATOMIC_MOVE))
            : Optional.empty();
        try {
          Files.move(staging, directory, ATOMIC_MOVE);
        } catch (IOException e) {
          if (replaced.isPresent()) {
            Files.move(replaced.get(), directory, ATOMIC_MOVE);
          }
          throw e;
        }
        return replaced;
      } finally {
        deleteRecursively(staging);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Could not write the graduation proposal to " + directory, e);
    }
  }

  private static void restore(Path directory, Optional<Path> replaced) {
    deleteRecursively(directory);
    try {
      if (replaced.isPresent()) {
        Files.move(replaced.get(), directory, ATOMIC_MOVE);
      }
    } catch (IOException e) {
      log.error("Could not restore the previous graduation proposal {} to {}", replaced.get(), directory, e);
    }
  }

  private static void deleteRecursively(Path path) {
    if (!Files.exists(path)) {
      return;
    }
    try (Stream<Path> tree = Files.walk(path)) {
      for (Path entry : tree.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(entry);
      }
    } catch (IOException e) {
      log.warn("Could not delete {}", path, e);
    }
  }

  private static byte[] read(Path file) {
    try {
      return Files.readAllBytes(file);
    } catch (IOException e) {
      throw new UncheckedIOException("Could not read " + file, e);
    }
  }
}

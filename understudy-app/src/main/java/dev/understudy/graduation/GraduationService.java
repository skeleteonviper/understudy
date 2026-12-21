package dev.understudy.graduation;

import static java.nio.charset.StandardCharsets.UTF_8;

import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.challenger.Readiness;
import dev.understudy.config.CurrentUser;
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
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Turns a challenger that has proven itself into deployable Camunda 8 artifacts, and deploys them.
 *
 * <p>Graduating is deliberately a two-step act. {@link #propose} generates the rewritten parent
 * process, the generated child process, the DMN decision and the evidence report, stores them and
 * marks the challenger graduated; a person reviews them; {@link #deploy} then ships the three models
 * in a single deployment. Until the new process version is deployed nothing changes in production,
 * and after it is, the kill switch (demotion) still sends every case back to people instantly.
 *
 * <p>The files are stored in the database in the same transaction as the status change, so a
 * graduated challenger always has its files, a failed graduation leaves none, and every replica
 * serves and deploys the same files.
 */
@Service
public class GraduationService {

  private static final Logger log = LoggerFactory.getLogger(GraduationService.class);

  private final ChallengerService challengers;
  private final GraduationFileRepository proposals;
  private final ProcessDefinitionSource definitions;
  private final BpmnGraduator graduator;
  private final DmnExporter dmnExporter;
  private final GraduationReport report;
  private final CamundaClient client;
  private final TransactionOperations transactions;
  private final UnderstudyProperties properties;

  public GraduationService(
      ChallengerService challengers,
      GraduationFileRepository proposals,
      ProcessDefinitionSource definitions,
      BpmnGraduator graduator,
      DmnExporter dmnExporter,
      GraduationReport report,
      CamundaClient client,
      TransactionOperations transactions,
      UnderstudyProperties properties) {
    this.challengers = challengers;
    this.proposals = proposals;
    this.definitions = definitions;
    this.graduator = graduator;
    this.dmnExporter = dmnExporter;
    this.report = report;
    this.client = client;
    this.transactions = transactions;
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
   * Generates the graduation files from the latest deployed version of the task's process, stores
   * them and marks the challenger graduated.
   *
   * @throws NotFoundException when the task has no policy or no challenger, or its process is not deployed
   * @throws ConflictException listing the blockers when the challenger has not earned graduation (this
   *     is checked before the cluster is called or anything is stored), or when a concurrent request,
   *     on any node, changed the challenger's status first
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
    return challenger.status() == ChallengerStatus.DEMOTED && proposals.exists(task, challenger.version())
        && !graduator.hasUserTask(definitions.latestXml(task), task) // else its proposal is not what runs today
        ? regraduate(challenger)
        : graduate(challenger, policy);
  }

  /**
   * The current challenger's proposal as a zip archive.
   *
   * @throws NotFoundException when the task has no challenger or no proposal was generated for it
   */
  public Download archive(TaskRef task) {
    GraduationProposal proposal = GraduationProposal.of(current(task));
    Map<String, String> files = storedFiles(proposal);
    String folder = task.slug() + "-v" + proposal.challengerVersion();
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
      for (Map.Entry<String, String> file : files.entrySet()) {
        zip.putNextEntry(new ZipEntry(folder + "/" + file.getKey()));
        zip.write(file.getValue().getBytes(UTF_8));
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
   * @throws NotFoundException when the task has no challenger or no proposal is stored for it
   * @throws ConflictException when the challenger is not graduated, files of its proposal are missing, or the
   *     process was changed since the proposal was made
   */
  public Deployment deploy(TaskRef task) {
    Challenger challenger = current(task);
    if (challenger.status() != ChallengerStatus.GRADUATED) {
      throw new ConflictException("Challenger v%d of %s is %s; only a graduated challenger can be deployed"
          .formatted(challenger.version(), task, challenger.status()));
    }
    if (properties.graduation().fourEyes()
        && challengers.statusChangedByCurrentUser(challenger)) {
      throw new ConflictException("%s graduated challenger v%d of %s; another person must deploy it"
          .formatted(CurrentUser.name(), challenger.version(), task));
    }
    GraduationProposal proposal = GraduationProposal.of(challenger);
    Map<String, String> files = storedFiles(proposal);
    List<String> missing = proposal.deploymentResources().stream()
        .filter(name -> !files.containsKey(name))
        .map(name -> "missing file " + name)
        .toList();
    if (!missing.isEmpty()) {
      throw new ConflictException("The graduation proposal of challenger v%d of %s is incomplete"
          .formatted(proposal.challengerVersion(), task), missing);
    }
    String proposedXml = files.get(proposal.processFile());
    ProcessDefinitionSource.Deployed latest = definitions.latest(task, null);
    refuseOutdated(challenger, latest, proposedXml);
    DeploymentEvent event = client.newDeployResourceCommand()
        .addResourceBytes(bytes(files, proposal.decisionFile()), proposal.decisionFile())
        .addResourceBytes(bytes(files, proposal.childProcessFile()), proposal.childProcessFile())
        .addResourceBytes(bytes(files, proposal.processFile()), proposal.processFile())
        .tenantId(task.tenantId())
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
    approveForOtherTasks(task, ProcessModel.of(latest.xml()), ProcessModel.of(proposedXml));
    log.info("{} deployed the graduation of {} (challenger v{}) as deployment {}: {}",
        CurrentUser.name(), task, challenger.version(), event.getKey(), resources);
    challengers.recordEvent(challenger, "deployed as deployment " + event.getKey());
    return new Deployment(event.getKey(), resources);
  }

  /**
   * The current challenger as a DMN decision table, for review before graduation.
   *
   * @throws NotFoundException when the task has no challenger
   */
  public Download decision(TaskRef task) {
    return decision(current(task));
  }

  /**
   * A challenger as a DMN decision table: the file of its graduation proposal when it has one, so
   * this is exactly what was reviewed and deployed, else exported from its tree.
   */
  public Download decision(Challenger challenger) {
    String xml = proposals.file(challenger.task(), challenger.version(), GraduationProposal.of(challenger).decisionFile())
        .orElseGet(() -> decisionXml(challenger, DecisionRules.from(challenger.tree())));
    return new Download(challenger.decisionId() + "-v" + challenger.version() + ".dmn", xml.getBytes(UTF_8));
  }

  /** The evidence report of a challenger's graduation proposal; empty when it was never graduated. */
  public Optional<String> report(Challenger challenger) {
    return proposals.file(challenger.task(), challenger.version(), GraduationProposal.REPORT_FILE);
  }

  /** The proposals of a challenger that a later one took the place of, oldest first, each as file name to content. */
  public List<Map<String, String>> earlierProposals(Challenger challenger) {
    int latest = proposals.latestRevision(challenger.task(), challenger.version());
    return IntStream.range(1, latest)
        .mapToObj(revision -> proposals.load(challenger.task(), challenger.version(), revision)).toList();
  }

  private GraduationProposal graduate(Challenger challenger, TaskPolicy policy) {
    TaskRef task = challenger.task();
    GraduationSpec spec = spec(challenger, policy);
    String deployed = definitions.latestXml(task);
    GraduatedModels models = graduator.callsDecision(deployed, task)
        ? graduator.renew(deployed, definitions.latestXml(task.inProcess(spec.childProcessId())), spec)
        : graduator.rewrite(deployed, spec);
    DecisionRules rules = DecisionRules.from(challenger.tree());

    GraduationProposal proposal = GraduationProposal.of(challenger);
    Map<String, String> files = new LinkedHashMap<>();
    files.put(proposal.decisionFile(), decisionXml(challenger, rules));
    files.put(proposal.childProcessFile(), models.childXml());
    files.put(proposal.processFile(), models.parentXml());
    files.put(proposal.reportFile(), report.render(
        challenger, rules, challengers.liveStats(challenger), properties.graduation(), policy.outcomes(), Instant.now()));

    // The status change goes first: it locks the challenger's row, so of two concurrent graduations on
    // any nodes the second fails there and stores nothing.
    transactions.executeWithoutResult(status -> {
      challengers.markGraduated(challenger);
      challengers.approveProcess(challenger, ProcessModel.of(models.parentXml()).elements());
      challengers.approveChild(challenger, null);
      proposals.save(task, challenger.version(), files);
    });
    log.info("Graduated challenger v{} of {}; review its proposal and deploy it", challenger.version(), task);
    return proposal;
  }

  /**
   * A demoted challenger that has earned graduation again is already deployed: its child process
   * still routes by its version, so lifting the demotion is enough. The deployed parent now holds a
   * call activity instead of the user task, so there is nothing to rewrite. The fresh evidence comes from
   * the process of today, so that is the one approved now.
   */
  private GraduationProposal regraduate(Challenger challenger) {
    if (properties.graduation().fourEyes()
        && (challengers.statusChangedByCurrentUser(challenger) || challengers.reviewedByCurrentUser(challenger))) {
      throw new ConflictException(("%s demoted challenger v%d of %s or reviewed its evidence since; another person must "
          + "graduate it again, because its processes are deployed and it decides at once")
          .formatted(CurrentUser.name(), challenger.version(), challenger.task()));
    }
    ProcessModel today = ProcessModel.of(definitions.latestXml(challenger.task()));
    transactions.executeWithoutResult(status -> {
      challengers.markGraduated(challenger);
      challengers.approveProcess(challenger, today.elements());
    });
    log.info("Graduated challenger v{} of {} again; its deployed processes route to it from the next case",
        challenger.version(), challenger.task());
    return GraduationProposal.of(challenger);
  }

  private GraduationSpec spec(Challenger challenger, TaskPolicy policy) {
    return new GraduationSpec(
        challenger.task(), challenger.decisionId(), policy.outcomes(), challenger.version(),
        properties.workers().routeJobType(), policy.readings().isEmpty() ? null : properties.workers().readJobType());
  }

  boolean callsDecision(String processXml, TaskRef task) {
    return graduator.callsDecision(processXml, task);
  }

  /** The process the graduation was approved for; before that was recorded, it was the one in the proposal. */
  ProcessModel approvedProcess(Challenger challenger) {
    return challengers.approvedProcess(challenger).map(ProcessModel::new).orElseGet(() -> {
      GraduationProposal proposal = GraduationProposal.of(challenger);
      return ProcessModel.of(storedFiles(proposal).get(proposal.processFile()));
    });
  }

  /** The generated child process as a process of its own, to look it up in the cluster. */
  static TaskRef child(TaskRef task) {
    return task.inProcess(task.childProcessId());
  }

  /**
   * How the deployed child process differs from the approved one; empty when it does not. The child decides which cases
   * are automated and what is written, so an edited one is no less a change than an edited parent. The child of an
   * earlier proposal is fine: the present one is just not deployed yet, and the route worker sends such cases to people.
   */
  Optional<String> childChange(Challenger challenger, ProcessDefinitionSource.Deployed child) {
    ProcessModel deployed = ProcessModel.of(child.xml());
    List<String> generated = proposals.everStored(challenger.task(), GraduationProposal.of(challenger).childProcessFile());
    boolean approved = generated.stream().map(ProcessModel::of).anyMatch(deployed::equals)
        || challengers.approvedChild(challenger).map(ProcessModel::new).filter(deployed::equals).isPresent();
    if (approved || generated.isEmpty()) {
      return Optional.empty();
    }
    ProcessModel expected = challengers.approvedChild(challenger).map(ProcessModel::new)
        .orElseGet(() -> ProcessModel.of(generated.getLast()));
    return Optional.of("%s differs from the approved one: %s"
        .formatted(childVersion(challenger, child), String.join(", ", expected.changesTo(deployed))));
  }

  private static String childVersion(Challenger challenger, ProcessDefinitionSource.Deployed child) {
    return "version %d of the generated process %s".formatted(child.version(), challenger.task().childProcessId());
  }

  /**
   * An operator has checked a changed process and confirms that the graduated decision still fits it: the
   * challenger decides again from the next case on. This covers the generated child process too, but only in the
   * version the pause names, so nobody confirms a change they were not told about.
   *
   * @param processVersion the version the operator looked at
   * @throws NotFoundException when the task has no challenger
   * @throws ConflictException when it is not paused, another version was deployed meanwhile, or the process
   *     does not use the decision at all
   */
  public void confirmProcess(TaskRef task, int processVersion) {
    Challenger challenger = current(task);
    if (challenger.pause() == null) {
      throw new ConflictException("Challenger v%d of %s is not paused".formatted(challenger.version(), task));
    }
    if (properties.graduation().fourEyes() && challengers.statusChangedByCurrentUser(challenger)) {
      throw new ConflictException("%s graduated challenger v%d of %s; another person must confirm the changed process"
          .formatted(CurrentUser.name(), challenger.version(), task));
    }
    ProcessDefinitionSource.Deployed latest = definitions.latest(task, null);
    if (latest.version() != processVersion) {
      throw new ConflictException("The latest version of process '%s' is %d, not %d; check that one"
          .formatted(task.processId(), latest.version(), processVersion));
    }
    if (!graduator.callsDecision(latest.xml(), task)) {
      throw new ConflictException("Version %d of process '%s' does not use the graduated decision"
          .formatted(latest.version(), task.processId()), List.of("demote, graduate again and deploy"));
    }
    ProcessDefinitionSource.Deployed child = definitions.latest(child(task), null);
    boolean childChanged = childChange(challenger, child).isPresent();
    if (childChanged && !challenger.pause().reason().startsWith(childVersion(challenger, child))) {
      throw changedMeanwhile(challenger);
    }
    ProcessModel confirmed = ProcessModel.of(latest.xml());
    transactions.executeWithoutResult(status -> {
      challengers.approveProcess(challenger, confirmed.elements());
      if (childChanged) {
        challengers.approveChild(challenger, ProcessModel.of(child.xml()).elements());
      }
      if (!challengers.resume(challenger, "process version %d confirmed".formatted(processVersion))) {
        throw changedMeanwhile(challenger);
      }
    });
  }

  private static ConflictException changedMeanwhile(Challenger challenger) {
    return new ConflictException("The processes of %s changed again; wait for the next check, reload and read why it is paused"
        .formatted(challenger.task()));
  }

  /**
   * A proposal is made from one version of the process. Deploying it over a newer one would silently undo
   * whatever was changed there.
   */
  private void refuseOutdated(Challenger challenger, ProcessDefinitionSource.Deployed latest, String proposedXml) {
    TaskRef task = challenger.task();
    TaskPolicy policy = properties.policy(task)
        .orElseThrow(() -> new NotFoundException("No Understudy policy is configured for " + task));
    String today = graduator.callsDecision(latest.xml(), task)
        ? latest.xml()
        : graduator.rewrite(latest.xml(), spec(challenger, policy)).parentXml();
    List<String> changes = ProcessModel.of(proposedXml).changesTo(ProcessModel.of(today));
    if (!changes.isEmpty()) {
      throw new ConflictException("Version %d of process '%s' has changes that this proposal would undo; "
          .formatted(latest.version(), task.processId()) + "demote and graduate again", changes);
    }
  }

  /** Deploying a graduation changes the process for the other graduated tasks in it, too; that needs no confirmation. */
  private void approveForOtherTasks(TaskRef deployed, ProcessModel before, ProcessModel after) {
    properties.tasks().stream().map(TaskPolicy::ref)
        .filter(other -> !other.equals(deployed) && other.processId().equals(deployed.processId())
            && other.tenantId().equals(deployed.tenantId()))
        .flatMap(other -> challengers.current(other).stream())
        .filter(other -> other.status() == ChallengerStatus.GRADUATED)
        .filter(other -> approvedProcess(other).changesTo(before).isEmpty())
        .forEach(other -> transactions.executeWithoutResult(status -> {
          challengers.approveProcess(other, after.elements());
          challengers.resume(other, "the graduation of %s was deployed".formatted(deployed));
        }));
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

  void recordPullRequest(Challenger challenger, String url) {
    challengers.recordEvent(challenger, "opened as pull request " + url);
  }

  Challenger current(TaskRef task) {
    return challengers.current(task)
        .orElseThrow(() -> new NotFoundException("No challenger has been trained for " + task));
  }

  Map<String, String> storedFiles(GraduationProposal proposal) {
    Map<String, String> files = proposals.load(proposal.task(), proposal.challengerVersion());
    if (files.isEmpty()) {
      throw new NotFoundException("No graduation has been proposed for challenger v%d of %s"
          .formatted(proposal.challengerVersion(), proposal.task()));
    }
    return files;
  }

  private static byte[] bytes(Map<String, String> files, String name) {
    return files.get(name).getBytes(UTF_8);
  }
}

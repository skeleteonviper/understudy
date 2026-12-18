package dev.understudy.graduation;

import dev.understudy.challenger.Challenger;
import dev.understudy.domain.TaskRef;
import java.nio.file.Path;
import java.util.List;

/**
 * The files a graduation generated for one challenger version, and where they are.
 *
 * <p>Every name is derived from the task's {@link TaskRef#slug() slug} and the version number, so a
 * proposal can be located again from the challenger alone and no name ever comes from request data.
 *
 * @param task the graduated user task
 * @param challengerVersion the challenger version the files were generated from
 * @param directory the proposal's folder, relative to the configured output directory
 * @param processFile the rewritten parent process, the user task replaced by a call activity
 * @param childProcessFile the generated child process: decision, route, fallback user task
 * @param decisionFile the DMN decision table learned from people's decisions
 * @param reportFile the evidence report for the process owner's sign-off
 * @param decisionId the DMN decision id the child process calls
 * @param childProcessId the BPMN process id the call activity calls
 * @param deploymentHint how the files must be deployed, for people reading the API response
 */
public record GraduationProposal(
    TaskRef task,
    int challengerVersion,
    String directory,
    String processFile,
    String childProcessFile,
    String decisionFile,
    String reportFile,
    String decisionId,
    String childProcessId,
    String deploymentHint) {

  public static final String REPORT_FILE = "GRADUATION.md";

  /** BPMN ids may contain characters such as '.' that are not welcome in file names. */
  private static final String UNSAFE_FILE_NAME_CHARACTERS = "[^A-Za-z0-9_-]";

  /** The proposal layout of a challenger; the files exist only after a graduation wrote them. */
  public static GraduationProposal of(Challenger challenger) {
    TaskRef task = challenger.task();
    String childProcessId = GraduationSpec.childProcessId(task);
    String processFile = task.processId().replaceAll(UNSAFE_FILE_NAME_CHARACTERS, "_") + ".bpmn";
    String childProcessFile = childProcessId + ".bpmn";
    String decisionFile = challenger.decisionId() + ".dmn";
    return new GraduationProposal(
        task,
        challenger.version(),
        task.slug() + "/" + versionFolder(challenger.version()),
        processFile,
        childProcessFile,
        decisionFile,
        REPORT_FILE,
        challenger.decisionId(),
        childProcessId,
        ("Deploy %s, %s and %s together in one deployment: the child process binds decision %s with "
            + "bindingType \"deployment\", so deploying them separately would leave it unbound.")
            .formatted(decisionFile, childProcessFile, processFile, challenger.decisionId()));
  }

  /** The proposal's folder below the output directory, built only from the slug and the version. */
  public Path directoryIn(Path outputDir) {
    return outputDir.resolve(task.slug()).resolve(versionFolder(challengerVersion));
  }

  /** The files Camunda deploys, in one deployment. */
  public List<String> deploymentResources() {
    return List.of(decisionFile, childProcessFile, processFile);
  }

  /** Every file of the proposal, the report included. */
  public List<String> files() {
    return List.of(decisionFile, childProcessFile, processFile, reportFile);
  }

  private static String versionFolder(int version) {
    return "v" + version;
  }
}

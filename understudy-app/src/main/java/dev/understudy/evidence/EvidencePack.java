package dev.understudy.evidence;

import dev.understudy.domain.TaskRef;

/**
 * The evidence pack of one challenger version, ready to be written. Names come from the task's
 * {@link TaskRef#slug() slug} and the version only, never from request data.
 */
public record EvidencePack(TaskRef task, int challengerVersion) {

  /** The folder every file of the pack sits in, inside the archive. */
  public String name() {
    return "understudy-evidence-" + task.slug() + "-v" + challengerVersion;
  }

  public String fileName() {
    return name() + ".zip";
  }
}

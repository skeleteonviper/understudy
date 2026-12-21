package dev.understudy.domain;

import java.util.Objects;
import java.util.stream.Stream;

/**
 * Identifies one user task in one process of one tenant: the BPMN process id, the user task's element id and the
 * Camunda tenant. Its string form is used in the API, the database and BPMN headers: {@code processId:elementId} for
 * the default tenant, {@code processId:elementId:tenantId} for any other. Tenants therefore never share evidence,
 * challengers or decisions.
 */
public record TaskRef(String processId, String elementId, String tenantId) {

  /** The tenant of every process in a cluster without multi-tenancy. */
  public static final String DEFAULT_TENANT = "<default>";

  private static final char SEPARATOR = ':';
  private static final String CHILD_PROCESS_PREFIX = "understudy_process_";

  public TaskRef {
    requireText(processId, "processId");
    requireText(elementId, "elementId");
    tenantId = tenantId == null ? DEFAULT_TENANT : tenantId;
    requireText(tenantId, "tenantId");
  }

  /** The same task in the tenant a job came from, so no process can name a task of another tenant. */
  public TaskRef inTenant(String tenant) {
    return new TaskRef(processId, elementId, tenant);
  }

  /** The element with the same id in another process of the same tenant. */
  public TaskRef inProcess(String process) {
    return new TaskRef(process, elementId, tenantId);
  }

  /** A user task of the default tenant. */
  public TaskRef(String processId, String elementId) {
    this(processId, elementId, DEFAULT_TENANT);
  }

  /** Parses the string form. Neither BPMN nor tenant ids can contain ':', so the split is unambiguous. */
  public static TaskRef parse(String value) {
    Objects.requireNonNull(value, "task reference");
    String[] parts = value.split(String.valueOf(SEPARATOR), -1);
    if (parts.length < 2 || parts.length > 3 || Stream.of(parts).anyMatch(String::isBlank)) {
      throw new IllegalArgumentException(
          "Task reference must look like 'processId:elementId' or 'processId:elementId:tenantId', got '" + value + "'");
    }
    return new TaskRef(parts[0], parts[1], parts.length == 3 ? parts[2] : DEFAULT_TENANT);
  }

  /**
   * A string safe to use in file names and XML ids: everything except [A-Za-z0-9_] becomes '_'. It leaves the tenant
   * out, because Camunda keeps the ids of each tenant apart.
   */
  public String slug() {
    return (processId + "__" + elementId).replaceAll("[^A-Za-z0-9_]", "_");
  }

  /** The BPMN process id of the child process Understudy generates for this task. */
  public String childProcessId() {
    return CHILD_PROCESS_PREFIX + slug();
  }

  @Override
  public String toString() {
    String task = processId + SEPARATOR + elementId;
    return DEFAULT_TENANT.equals(tenantId) ? task : task + SEPARATOR + tenantId;
  }

  private static void requireText(String value, String name) {
    if (value == null || value.isBlank() || value.indexOf(SEPARATOR) >= 0) {
      throw new IllegalArgumentException(name + " must be a non-blank id without ':'");
    }
  }
}

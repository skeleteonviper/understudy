package dev.understudy.graduation;

/**
 * The two BPMN files a graduation produces. They must be deployed together with the DMN decision,
 * because the child process binds to the decision of its own deployment.
 *
 * @param parentXml the original process with the user task replaced by a call activity
 * @param childProcessId the BPMN process id the call activity calls
 * @param childXml the generated child process: the decision first, the original user task as fallback
 */
public record GraduatedModels(String parentXml, String childProcessId, String childXml) {}

package dev.understudy.api;

import dev.understudy.domain.TaskRef;
import dev.understudy.evidence.EvidencePack;
import dev.understudy.evidence.EvidenceService;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The evidence pack of a task's challenger, for audits. The pack is checked to exist first, so a
 * missing challenger is an ordinary 404; then it is written to a temporary file and sent from there,
 * because it holds every prediction the challenger ever made.
 */
@RestController
@RequestMapping("/api/tasks")
public class EvidenceController {

  private final EvidenceService evidence;

  public EvidenceController(EvidenceService evidence) {
    this.evidence = evidence;
  }

  /**
   * @param version a challenger version of the task; the current challenger when absent
   */
  @GetMapping("/{task}/evidence.zip")
  public void evidencePack(
      @PathVariable String task, @RequestParam(required = false) Integer version, HttpServletResponse response)
      throws IOException {
    TaskRef ref = TaskRef.parse(task);
    EvidencePack pack = version == null ? evidence.pack(ref) : evidence.pack(ref, version);
    try (EvidenceService.Export export = evidence.export(pack)) {
      response.setContentType("application/zip");
      response.setContentLengthLong(export.size());
      response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
          ContentDisposition.attachment().filename(pack.fileName()).build().toString());
      export.sendTo(response.getOutputStream());
    }
  }
}

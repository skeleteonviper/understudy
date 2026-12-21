package dev.understudy.api;

import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.Review;
import dev.understudy.domain.TaskRef;
import dev.understudy.graduation.GraduationProposal;
import dev.understudy.graduation.GraduationService;
import dev.understudy.graduation.GraduationService.Deployment;
import dev.understudy.graduation.GraduationService.Download;
import dev.understudy.graduation.PullRequestService;
import dev.understudy.graduation.PullRequestService.PullRequest;
import dev.understudy.metrics.UnderstudyMetrics;
import dev.understudy.metrics.UnderstudyMetrics.Demotion;
import dev.understudy.scorecard.ScorecardService;
import dev.understudy.scorecard.TaskDetail;
import dev.understudy.scorecard.TaskScorecard;
import dev.understudy.scorecard.TaskScorecard.ChallengerView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Understudy's REST API, one resource per user task. {@code {task}} is the task reference
 * {@code processId:elementId}. Each state change is its own sub-resource (challengers, graduation,
 * deployment, demotion), so every action a person takes is an explicit, auditable POST.
 */
@RestController
@RequestMapping("/api/tasks")
public class TaskController {

  private static final MediaType ZIP = MediaType.parseMediaType("application/zip");

  private final ScorecardService scorecards;
  private final ChallengerService challengers;
  private final GraduationService graduation;
  private final PullRequestService pullRequests;
  private final UnderstudyMetrics metrics;

  public TaskController(
      ScorecardService scorecards,
      ChallengerService challengers,
      GraduationService graduation,
      PullRequestService pullRequests,
      UnderstudyMetrics metrics) {
    this.scorecards = scorecards;
    this.challengers = challengers;
    this.graduation = graduation;
    this.pullRequests = pullRequests;
    this.metrics = metrics;
  }

  /** Why a person pulled a graduated task back; stored with the challenger's status. */
  public record DemotionRequest(@NotBlank @Size(max = 500) String reason) {}

  /** @param processVersion the deployed version the operator checked */
  public record ProcessConfirmation(@NotNull Integer processVersion) {}

  public record ReviewRequest(@NotNull Review right, @NotBlank @Size(max = 500) String note) {}

  @GetMapping
  public List<TaskScorecard> scorecards() {
    return scorecards.all();
  }

  @GetMapping("/{task}")
  public TaskDetail detail(@PathVariable String task) {
    return scorecards.detail(TaskRef.parse(task));
  }

  /** Trains a new challenger version from every decision so far; it starts in shadow mode. */
  @PostMapping("/{task}/challengers")
  @ResponseStatus(HttpStatus.CREATED)
  public ChallengerView train(@PathVariable String task) {
    return ChallengerView.of(challengers.train(TaskRef.parse(task)));
  }

  @GetMapping("/{task}/challenger.dmn")
  public ResponseEntity<byte[]> challengerDecision(@PathVariable String task) {
    return attachment(graduation.decision(TaskRef.parse(task)), MediaType.APPLICATION_XML);
  }

  /** Generates the graduation files and marks the challenger graduated; deploys nothing. */
  @PostMapping("/{task}/graduation")
  @ResponseStatus(HttpStatus.CREATED)
  public GraduationProposal graduate(@PathVariable String task) {
    return graduation.propose(TaskRef.parse(task));
  }

  @GetMapping("/{task}/graduation.zip")
  public ResponseEntity<byte[]> graduationArchive(@PathVariable String task) {
    return attachment(graduation.archive(TaskRef.parse(task)), ZIP);
  }

  /** Opens the proposal as a pull request in the configured GitHub repository, instead of deploying it from here. */
  @PostMapping("/{task}/graduation/pull-request")
  @ResponseStatus(HttpStatus.CREATED)
  public PullRequest pullRequest(@PathVariable String task) {
    return pullRequests.open(TaskRef.parse(task));
  }

  @PostMapping("/{task}/graduation/deployment")
  @ResponseStatus(HttpStatus.CREATED)
  public Deployment deploy(@PathVariable String task) {
    TaskRef ref = TaskRef.parse(task);
    Deployment deployment = graduation.deploy(ref);
    metrics.deployed(ref);
    return deployment;
  }

  /** The kill switch: every case goes to people again from the next one on. */
  @PostMapping("/{task}/demotion")
  public ChallengerView demote(@PathVariable String task, @Valid @RequestBody DemotionRequest request) {
    TaskRef ref = TaskRef.parse(task);
    ChallengerView demoted = ChallengerView.of(challengers.demote(ref, oneLine(request.reason())));
    metrics.demoted(ref, Demotion.MANUAL);
    return demoted;
  }

  /** The operator has checked the changed process: the graduated decision still fits it and decides again. */
  @PostMapping("/{task}/process-confirmation")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void confirmProcess(@PathVariable String task, @Valid @RequestBody ProcessConfirmation request) {
    graduation.confirmProcess(TaskRef.parse(task), request.processVersion());
  }

  /** A second person's judgement on a case where the challenger and the person who decided it disagreed. */
  @PostMapping("/{task}/disagreements/{userTaskKey}/review")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void review(@PathVariable String task, @PathVariable long userTaskKey, @Valid @RequestBody ReviewRequest request) {
    challengers.review(TaskRef.parse(task), userTaskKey, request.right(), oneLine(request.note()));
  }

  /** Reasons and notes end up in the log and in the audit trail, where a line break could pass for an entry of its own. */
  private static String oneLine(String text) {
    return text.replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]+", " ").strip();
  }

  private static ResponseEntity<byte[]> attachment(Download download, MediaType type) {
    return ResponseEntity.ok()
        .contentType(type)
        .header(HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment().filename(download.fileName()).build().toString())
        .body(download.content());
  }
}

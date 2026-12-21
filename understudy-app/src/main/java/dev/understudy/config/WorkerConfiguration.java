package dev.understudy.config;

import dev.understudy.capture.CaptureJobHandler;
import dev.understudy.domain.ProcessContract;
import dev.understudy.reader.ReadJobHandler;
import dev.understudy.routing.RouteJobHandler;
import io.camunda.client.CamundaClient;
import io.camunda.client.api.worker.JobWorker;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Opens Understudy's job workers. They are built explicitly rather than with {@code @JobWorker}
 * so their job types and fetched variables come from validated {@link UnderstudyProperties}, and
 * so no worker ever fetches a variable outside the configured allow-lists.
 */
@Configuration(proxyBeanMethods = false)
public class WorkerConfiguration {

  /** Receives the global user task listener's jobs; fetches only allow-listed variables. */
  @Bean(destroyMethod = "close")
  JobWorker captureWorker(CamundaClient client, CaptureJobHandler handler, UnderstudyProperties properties) {
    return client.newWorker()
        .jobType(properties.workers().captureJobType())
        .handler(handler)
        .name("understudy-capture")
        .timeout(properties.workers().jobTimeout())
        .streamEnabled(properties.workers().streamJobs())
        .tenantIds(properties.workers().tenantIds())
        .fetchVariables(properties.capturedVariables())
        .open();
  }

  /** Routes cases of graduated tasks; fetches only the DMN result and the inputs it was made from. */
  @Bean(destroyMethod = "close")
  JobWorker routeWorker(CamundaClient client, RouteJobHandler handler, UnderstudyProperties properties) {
    return client.newWorker()
        .jobType(properties.workers().routeJobType())
        .handler(handler)
        .name("understudy-route")
        .timeout(properties.workers().jobTimeout())
        .streamEnabled(properties.workers().streamJobs())
        .tenantIds(properties.workers().tenantIds())
        .fetchVariables(properties.routedVariables())
        .open();
  }

  /** Answers the policies' questions about free text in graduated processes. */
  @Bean(destroyMethod = "close")
  JobWorker readWorker(CamundaClient client, ReadJobHandler handler, UnderstudyProperties properties) {
    return client.newWorker()
        .jobType(properties.workers().readJobType())
        .handler(handler)
        .timeout(properties.reader().timeout().multipliedBy(2))
        .name("understudy-read")
        .maxJobsActive(properties.reader().parallel()) // a slow model must not take every thread from capture
        .streamEnabled(properties.workers().streamJobs())
        .tenantIds(properties.workers().tenantIds())
        .fetchVariables(properties.textVariables())
        .open();
  }
}

# 9. Operations

How to monitor Understudy in production: the metrics it publishes, how to scrape them with Prometheus, and alert rules for the situations that need a person.

## Endpoints

| Endpoint | Login | Use |
|---|---|---|
| `/actuator/health` | none | Liveness and readiness probes |
| `/actuator/prometheus` | `VIEWER` role | Every metric in the Prometheus text format |
| `/actuator/metrics` | `VIEWER` role | The same metrics as JSON, one at a time (`/actuator/metrics/understudy.routes`) |

The metrics endpoints need the `VIEWER` role. Give Prometheus a read-only account of its own (see [monitoring endpoints](05-configuration.md#monitoring-endpoints)). They are not public on purpose: metric tags name your processes and tasks, and the counters show how much of your work is automated. Prometheus sends the login with `basic_auth`, so authentication costs nothing when scraping.

To keep the metrics off the port your users and ingress reach, move all Actuator endpoints to a separate management port with Spring Boot's standard setting. The login still applies there.

```bash
java -jar understudy-app-0.5.0-SNAPSHOT.jar --management.server.port=8091
```

Or as an environment variable: `MANAGEMENT_SERVER_PORT=8091`. Health probes then move to that port too.

## Scraping with Prometheus

```yaml
scrape_configs:
  - job_name: understudy
    metrics_path: /actuator/prometheus
    basic_auth:
      username: monitoring
      password_file: /etc/prometheus/understudy-password
    static_configs:
      - targets: ["understudy-1:8090", "understudy-2:8090"]
```

Keep the password of that account in a file readable only by Prometheus (`password_file`), not in the scrape configuration.

## Metrics

Prometheus adds `_total` to counter names and the base unit `_ratio` to the gauges, and replaces dots with underscores: `understudy.routes` is scraped as `understudy_routes_total`.

Tags are kept low-cardinality. A task is tagged with its `process` (BPMN process id), `element` (user task element id) and `tenant` only when it has a policy in `understudy.tasks`, which is an explicit list. Events of user tasks without a policy share the value `unconfigured` in all three tags, so unknown processes cannot add series. Nothing is ever tagged by process instance, task key or person.

### Counters

| Metric | Tags | Counts |
|---|---|---|
| `understudy.capture.events` | `process`, `element`, `event` | User task listener events recorded. `event`: `creating`, `completing`, `canceling`. |
| `understudy.capture.failures` | `event` | Listener events that could not be recorded. Capture fails open: the user task went on, unobserved (see [architecture](04-architecture.md#threading-and-fail-open)). Not tagged by task, because the failure may be that the job names no valid task. |
| `understudy.shadow.predictions` | `process`, `element`, `result` | Shadow predictions for new tasks. `result`: `confident` (at or above `min-confidence`), `low_confidence`, `abstained` (an input was missing). A redelivered listener job is counted once. |
| `understudy.shadow.scored` | `process`, `element`, `result`, `confident` | Shadow predictions compared with the person's decision. `result`: `agreed`, `disagreed`, `abstained`. `confident`: `true` for predictions graduation would automate. After graduation these are the audit sample and the uncertain cases. |
| `understudy.routes` | `process`, `element`, `route`, `cause` | Cases of graduated processes routed by the route worker. `route`: `auto` or `human`. `cause`: the safeguard that decided, see below. |
| `understudy.readings` | `process`, `element`, `result` | Free texts read by the language model: `answered` or `failed`. Failed texts go to a person |
| `understudy.challengers.trained` | `process`, `element` | Challengers trained, automatically or on request. |
| `understudy.graduations` | `process`, `element` | Challengers graduated, including graduating again after a demotion. |
| `understudy.deployments` | `process`, `element` | Graduation proposals deployed to the cluster through the API. |
| `understudy.demotions` | `process`, `element`, `trigger` | Graduated challengers demoted. `trigger`: `manual` (the kill switch) or `drift` (automatic, agreement fell below `demotion-threshold`). |

Route causes, in the order the route worker checks them (details in [architecture](04-architecture.md#routing)):

| `cause` | `route` | Meaning |
|---|---|---|
| `no_challenger` | `human` | The task has no challenger |
| `stale_process` | `human` | The process was generated from another challenger version than the current one |
| `not_graduated` | `human` | The challenger is demoted or retired: the kill switch is on |
| `outcomes_changed` | `human` | The policy names other outcome variables than the challenger learned. Train a new one |
| `process_changed` | `human` | Paused: another process model was deployed and nobody has confirmed it. Worth an alert |
| `learning_restarted` | `human` | `learn-from` changed; train a new challenger |
| `no_result` | `human` | The DMN result is missing |
| `abstained` | `human` | The DMN abstained: an input was missing |
| `low_confidence` | `human` | Confidence below `min-confidence` |
| `audit_sample` | `human` | Drawn for the audit sample (`human-sample-rate`) |
| `confident` | `auto` | Decided by the DMN |

`understudy.capture.failures` (for every event) and `understudy.demotions` (for every configured task and trigger) start at 0 when the service starts, so alert rules see the first increase. The other counters appear with their first event.

### Gauges

| Metric | Tags | Value |
|---|---|---|
| `understudy.challenger.agreement` | `process`, `element`, `window` | Confident agreement of the task's current challenger with people, 0 to 1. `window="lifetime"`: since it was trained, the number graduation checks. `window="recent"`: the last `drift-window` confident decisions, the number drift demotion checks. |
| `understudy.challenger.coverage` | `process`, `element` | Share of decided tasks the current challenger was confident about: the achievable automation rate. |

The gauges are computed from the database once a minute and a scrape reads the last values, so scraping adds no database load. A gauge is `NaN` while there is nothing to measure (no challenger, or no confident decision yet). If a refresh fails, the previous values stay and a warning is logged.

### Several replicas

Counters are per replica: each counts what it handled. Sum them across instances, for example `sum by (process, element) (increase(understudy_routes_total[1h]))`. The gauges come from the shared database, so every replica reports the same value; use `max by (process, element, window)`.

### Other metrics

Spring Boot and the Camunda client add their own metrics to the same endpoint: JVM, HTTP requests (`http_server_requests_seconds`), database connection pool, scheduled tasks and the Camunda job workers. Use them for the service's health; the `understudy_*` metrics describe the decisions.

## Alert rules

Sample Prometheus rules. Adjust thresholds and durations to your volumes.

```yaml
groups:
  - name: understudy
    rules:
      - alert: UnderstudyCaptureFailing
        # Observations are being lost: tasks continue, but evidence is missing
        expr: sum(increase(understudy_capture_failures_total[10m])) > 0
        labels:
          severity: warning
        annotations:
          summary: "Understudy could not record {{ $value }} user task events in 10 minutes"
          description: "Capture fails open, so people's work continues unobserved. Check the Understudy log for 'Could not record' and the database."

      - alert: UnderstudyDemoted
        # A graduated decision was pulled back; every case now goes to people
        expr: sum by (process, element, trigger) (increase(understudy_demotions_total[15m])) > 0
        labels:
          severity: warning
        annotations:
          summary: "Understudy demoted {{ $labels.process }}:{{ $labels.element }} ({{ $labels.trigger }})"
          description: "All cases of this task go to people again. Review the disagreements on the dashboard before graduating again."

      - alert: UnderstudyAgreementDropping
        # Early warning before drift demotion: recent agreement below the graduation threshold
        expr: max by (process, element) (understudy_challenger_agreement_ratio{window="recent"}) < 0.95
        for: 30m
        labels:
          severity: info
        annotations:
          summary: "Agreement of {{ $labels.process }}:{{ $labels.element }} fell to {{ $value | humanizePercentage }}"
          description: "The challenger disagrees with people more often than at graduation. Below demotion-threshold it is demoted automatically."

      - alert: UnderstudyRouteWorkerSilent
        # A graduated process has stopped routing (for example Understudy cannot reach the cluster)
        expr: sum(increase(understudy_routes_total[1h])) == 0 and sum(increase(understudy_routes_total[1d] offset 1h)) > 0
        labels:
          severity: warning
        annotations:
          summary: "No graduated case has been routed for an hour"
```

Match the `UnderstudyAgreementDropping` threshold to `understudy.graduation.agreement-threshold`, and keep it above `demotion-threshold`, so the alert fires before the automatic demotion.

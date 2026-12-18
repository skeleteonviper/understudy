# 5. Configuration

Understudy is a Spring Boot application. Its defaults are in `understudy-app/src/main/resources/application.yaml`. Every `understudy.*` setting is bound to `UnderstudyProperties` and validated at startup: an invalid value stops the service with a message that names the property.

## How to change settings

Use any Spring Boot configuration source. The common ones:

| Method | Example |
|---|---|
| Command line | `java -jar understudy-app-0.1.0-SNAPSHOT.jar --understudy.graduation.min-confidence=0.95` |
| Environment variable | `UNDERSTUDY_GRADUATION_MINCONFIDENCE=0.95` |
| Extra YAML file | `java -jar understudy-app-0.1.0-SNAPSHOT.jar --spring.config.additional-location=file:./understudy.yaml` |

Environment variable names follow Spring Boot's relaxed binding: upper case, `.` becomes `_`, and `-` is removed. For example `understudy.learning.max-depth` becomes `UNDERSTUDY_LEARNING_MAXDEPTH`.

For the task list, prefer an extra YAML file. A list defined in a higher-priority source replaces the whole list from `application.yaml`; it is not merged.

## Tasks (`understudy.tasks`)

Each entry opts one user task into learning. Understudy reads and stores only the variables listed here.

| Property | Required | Meaning |
|---|---|---|
| `process-id` | yes | BPMN process id of the process that contains the user task |
| `element-id` | yes | Element id of the user task |
| `inputs` | yes, at least one | Variables the person sees when deciding (the features) |
| `outcome` | yes | Variable the person's decision is written to (the label). Must hold a string, number or boolean |

Default (the demo task):

```yaml
understudy:
  tasks:
    - process-id: claim-triage
      element-id: triage-claim
      inputs: [claimAmount, claimType, customerTier, priorClaims, policyAgeMonths]
      outcome: triageDecision
```

Example of an extra file with your own task (`understudy.yaml`):

```yaml
understudy:
  tasks:
    - process-id: refund-request
      element-id: approve-refund
      inputs: [amount, reason, customerSegment, ordersLastYear]
      outcome: refundApproved
```

Tips:

- Only list inputs that are on the person's form or otherwise visible to them, and that are scalar (string, number, boolean). Lists and objects are ignored.
- Leave out personal data. Understudy does not need names or ids to learn a decision.
- Tasks without a policy are still counted (volume, handling time) so the dashboard can show which tasks are worth configuring. No variables are read for them.
- Changing a task's `inputs` affects new observations only. Train a new challenger afterwards.

## Learning (`understudy.learning`)

| Property | Default | Allowed | Meaning |
|---|---|---|---|
| `max-depth` | `5` | at least 1 | Deepest decision path. Keeps rules readable. |
| `min-samples-leaf` | `5` | at least 1 | Smallest group of past decisions a rule may be based on. |
| `min-training-decisions` | `60` | at least 10 | Decisions needed before a challenger can be trained. |
| `holdout-fraction` | `0.2` | 0.05 to 0.5 | Newest share of decisions held back to backtest a challenger. |
| `auto-train-interval` | `PT30S` | ISO-8601 duration | How often tasks without a challenger are checked for automatic first training. |

## Graduation and drift (`understudy.graduation`)

| Property | Default | Allowed | Meaning |
|---|---|---|---|
| `min-confidence` | `0.9` | 0.5 to 1.0 | A prediction at or above this is "confident": only these would be automated. Also applied by the route worker at run time. |
| `agreement-threshold` | `0.95` | 0.5 to 1.0 | Confident shadow predictions must agree with people at least this often to graduate. |
| `min-shadow-decisions` | `50` | at least 10 | Confident shadow predictions, checked against people, needed before graduation. |
| `human-sample-rate` | `0.05` | 0.0 to 1.0 | Share of confident cases still sent to people after graduation (the audit sample). |
| `demotion-threshold` | `0.9` | 0.5 to 1.0 | A graduated task is demoted when agreement over the drift window falls below this. |
| `drift-window` | `30` | at least 10 | Number of most recent audited confident decisions the drift check looks at. |

How these are used is explained in [graduation and safety](07-graduation-and-safety.md). Setting `human-sample-rate` to `0` turns off auditing, and with it drift detection; it is allowed but not recommended.

## Workers (`understudy.workers`)

| Property | Default | Meaning |
|---|---|---|
| `capture-job-type` | `understudy-capture` | Job type of the cluster's global user task listener. Must match the listener's `type`. |
| `route-job-type` | `understudy-route` | Job type written into the route step of generated BPMN. Changing it does not update processes already graduated. |

## Output (`understudy.output-dir`)

| Property | Default | Meaning |
|---|---|---|
| `output-dir` | `./understudy-output` | Where graduation proposals are written, one folder per task and challenger version. Relative to the working directory. |

The Docker Compose service sets it to `/app/data/output` (`UNDERSTUDY_OUTPUTDIR`), inside the persistent volume.

## Service settings

| Property | Environment variable | Default | Meaning |
|---|---|---|---|
| `server.port` | `UNDERSTUDY_PORT` | `8090` | HTTP port of the API and dashboard |
| `spring.security.user.name` | `UNDERSTUDY_USER` | `understudy` | API and dashboard user |
| `spring.security.user.password` | `UNDERSTUDY_PASSWORD` | `understudy` | Its password. **Change it** for anything beyond a local trial. |
| `spring.datasource.url` | `UNDERSTUDY_DB_URL` | H2 file `./data/understudy` | JDBC URL |
| `spring.datasource.username` | `UNDERSTUDY_DB_USER` | `sa` | Database user |
| `spring.datasource.password` | `UNDERSTUDY_DB_PASSWORD` | empty | Database password |

Actuator exposes `health`, `info`, `metrics` and `prometheus` over HTTP. `/actuator/health` is public; the others require the API login. Metrics, the Prometheus endpoint and how to scrape it are described in [operations](09-operations.md).

## Camunda client

Understudy uses the Camunda Spring Boot starter. Its settings live under `camunda.client`. Defaults in `application.yaml`:

| Property | Environment variable | Default |
|---|---|---|
| `camunda.client.mode` | | `self-managed` |
| `camunda.client.rest-address` | `CAMUNDA_REST_ADDRESS` | `http://localhost:8080` |
| `camunda.client.grpc-address` | `CAMUNDA_GRPC_ADDRESS` | `http://localhost:26500` |
| `camunda.client.auth.method` | `CAMUNDA_AUTH_METHOD` | `none` |

`none` matches the local `docker/` cluster, whose API is unprotected. For a secured Self-Managed cluster, use basic or OIDC authentication:

```yaml
camunda:
  client:
    auth:
      method: basic
      username: understudy-service
      password: ${CAMUNDA_PASSWORD}
```

```yaml
camunda:
  client:
    auth:
      method: oidc
      client-id: understudy
      client-secret: ${CAMUNDA_CLIENT_SECRET}
      token-url: https://identity.example.com/realms/camunda/protocol/openid-connect/token
```

For Camunda 8 SaaS, the starter supports `camunda.client.mode: saas` with `camunda.client.auth.client-id`, `camunda.client.auth.client-secret`, `camunda.client.cloud.cluster-id` and `camunda.client.cloud.region`. Because Understudy's `application.yaml` sets the REST and gRPC addresses explicitly, also set `CAMUNDA_REST_ADDRESS` and `CAMUNDA_GRPC_ADDRESS` to your cluster's addresses. A tested SaaS guide is on the [roadmap](08-roadmap.md).

See the [Camunda Spring Boot starter configuration](https://docs.camunda.io/docs/apis-tools/camunda-spring-boot-starter/configuration/) for all client settings.

### Permissions on a secured cluster

When authorizations are enabled, the identity Understudy uses needs to:

- activate and complete jobs of types `understudy-capture` and `understudy-route`;
- search process definitions and read their BPMN XML (graduation);
- deploy resources (only if you deploy graduations through Understudy rather than your own pipeline).

Grant these in the cluster's Admin UI. See the Camunda documentation on authorizations for the exact resource types.

## Global user task listener

Understudy observes tasks through one global user task listener on the cluster. It must:

| Field | Value | Why |
|---|---|---|
| `type` | `understudy-capture` | Must equal `understudy.workers.capture-job-type` |
| event types | `creating`, `completing`, `canceling` | What the person sees, what they decide, and tasks that end without a decision |
| after non-global | `true` | Runs after listeners defined in the model, so Understudy records final values |
| retries | `3` (recommended) | A short outage is retried, then raises an incident |
| priority | any; `10` in `docker/` | Order among global listeners |

Only Camunda user tasks (`zeebe:userTask`) trigger task listeners. Job worker-based user tasks are not observed.

### Self-Managed: configuration file

This is what `docker/camunda/application.yaml` contains:

```yaml
camunda:
  cluster:
    global-listeners:
      user-task:
        - id: understudy
          type: understudy-capture
          event-types: [creating, completing, canceling]
          after-non-global: true
          priority: 10
          retries: 3
```

Or as environment variables on the Orchestration Cluster:

```text
CAMUNDA_CLUSTER_GLOBAL_LISTENERS_USER_TASK_0_ID=understudy
CAMUNDA_CLUSTER_GLOBAL_LISTENERS_USER_TASK_0_TYPE=understudy-capture
CAMUNDA_CLUSTER_GLOBAL_LISTENERS_USER_TASK_0_EVENT_TYPES_0=creating
CAMUNDA_CLUSTER_GLOBAL_LISTENERS_USER_TASK_0_EVENT_TYPES_1=completing
CAMUNDA_CLUSTER_GLOBAL_LISTENERS_USER_TASK_0_EVENT_TYPES_2=canceling
CAMUNDA_CLUSTER_GLOBAL_LISTENERS_USER_TASK_0_AFTER_NON_GLOBAL=true
CAMUNDA_CLUSTER_GLOBAL_LISTENERS_USER_TASK_0_PRIORITY=10
CAMUNDA_CLUSTER_GLOBAL_LISTENERS_USER_TASK_0_RETRIES=3
```

Use the next free index if the cluster already has global listeners.

### SaaS or a running cluster: Admin UI or API

Global user task listeners can also be managed at run time, without a restart:

- **Admin UI:** open the cluster's Admin, tab **Global Task Listeners**, and create a listener with the values in the table above.
- **Orchestration Cluster API:** `POST /v2/global-task-listeners` creates a listener. The body carries the same values (id, type, event types, `afterNonGlobal`, priority, retries); check the field names in the [API reference](https://docs.camunda.io/docs/apis-tools/orchestration-cluster-api-rest/specifications/create-global-task-listener/). With authorizations enabled, the caller needs `CREATE_TASK_LISTENER` on the `GLOBAL_LISTENER` resource type.

See Camunda's [global user task listener configuration](https://docs.camunda.io/docs/components/concepts/global-user-task-listeners/configuration/).

Important: as soon as the listener exists, every new user task in the cluster waits in CREATING until Understudy completes its listener job. Start Understudy before or right after adding the listener, and run it highly available in production.

## PostgreSQL

The `postgres` profile switches the datasource to PostgreSQL. Flyway creates the schema on first start.

| Variable | Default in profile |
|---|---|
| `UNDERSTUDY_DB_URL` | `jdbc:postgresql://localhost:5432/understudy` |
| `UNDERSTUDY_DB_USER` | `understudy` |
| `UNDERSTUDY_DB_PASSWORD` | none (required) |

Windows (PowerShell):

```powershell
$env:SPRING_PROFILES_ACTIVE = "postgres"
$env:UNDERSTUDY_DB_URL = "jdbc:postgresql://db.example.com:5432/understudy"
$env:UNDERSTUDY_DB_PASSWORD = "..."
java -jar understudy-app/target/understudy-app-0.1.0-SNAPSHOT.jar
```

macOS / Linux:

```bash
SPRING_PROFILES_ACTIVE=postgres \
UNDERSTUDY_DB_URL=jdbc:postgresql://db.example.com:5432/understudy \
UNDERSTUDY_DB_PASSWORD=... \
  java -jar understudy-app/target/understudy-app-0.1.0-SNAPSHOT.jar
```

Use PostgreSQL whenever you run more than one replica. See [scaling](04-architecture.md#scaling-and-production).

## Docker Compose variables

Variables read by `docker/docker-compose.yaml`:

| Variable | Default | Meaning |
|---|---|---|
| `CAMUNDA_VERSION` | `8.10.13` | `camunda/camunda` image tag |
| `CAMUNDA_REST_PORT` | `8080` | Host port for web apps and REST API |
| `CAMUNDA_GRPC_PORT` | `26500` | Host port for gRPC |
| `CAMUNDA_MANAGEMENT_PORT` | `9600` | Host port for health and metrics |
| `UNDERSTUDY_HOST_PORT` | `8090` | Host port for Understudy (profile `app`) |
| `UNDERSTUDY_USER`, `UNDERSTUDY_PASSWORD` | `understudy` | Passed to the Understudy container |

## Demo settings

The demo (`understudy-demo`) reads `demo.*` properties, set on its command line, for example `--demo.claims=50 --demo.drift=true`.

| Property | Default | Meaning |
|---|---|---|
| `demo.claims` | `300` | Claims (process instances) to start |
| `demo.noise` | `0.03` | Probability that a handler deviates from the team policy |
| `demo.drift` | `false` | Team follows the newer policy (policies younger than 3 months are investigated) |
| `demo.seed` | `42` | Seed for reproducible claims and behaviour |
| `demo.handlers` | `alice,bob,chandra,dmitri` | Simulated handlers |
| `demo.poll-interval` | `500ms` | Pause between task searches when idle |
| `demo.idle-timeout` | `60s` | Stop when no task appeared for this long |
| `demo.max-attempts` | `5` | Attempts per Camunda call when the cluster is briefly unavailable |

The demo also honours `CAMUNDA_REST_ADDRESS`, `CAMUNDA_GRPC_ADDRESS` and `CAMUNDA_AUTH_METHOD`.

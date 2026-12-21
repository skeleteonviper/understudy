# 4. Architecture

Understudy is one Spring Boot service next to a Camunda 8.10 Orchestration Cluster. It talks to the cluster with the Camunda Java client: two job workers (gRPC) and a few Orchestration Cluster REST API calls. It stores its own state in a relational database (H2 locally, PostgreSQL in production).

```mermaid
flowchart LR
    subgraph Cluster[Camunda 8.10 Orchestration Cluster]
        Z[Zeebe engine]
        L[Global user task listener<br/>type understudy-capture]
        API[Orchestration Cluster API]
    end
    subgraph U[Understudy service]
        CW[Capture worker]
        RW[Route worker]
        CH[Challenger service<br/>train, readiness, demote]
        SH[Shadow service<br/>predict, score, drift]
        GR[Graduation service<br/>BPMN + DMN + report]
        SC[Scorecards]
        REST[REST API + dashboard]
        DB[(PostgreSQL)]
    end
    Z --> L -->|listener jobs| CW
    Z -->|route jobs<br/>type understudy-route| RW
    CW --> SH
    SH --> DB
    CH --> DB
    RW --> DB
    GR -->|read deployed BPMN,<br/>deploy| API
    REST --> SC & CH & GR
    SC --> DB
```

## Components

| Package | Component | Responsibility |
|---|---|---|
| `capture` | `CaptureJobHandler` | Handles jobs of the global user task listener (CREATING, COMPLETING, CANCELING). Records the event, then completes the job without variables. Fails open. |
| `reader` | `TextReader`, `ReadJobHandler` | Asks the language model a policy's questions about free text. `capture.TextReadingService` runs it in the background. |
| `capture` | `CaptureService`, `ObservationRepository` | Turns events into observation rows. Applies the allow-list. Triggers shadow prediction and scoring. |
| `challenger` | `ChallengerService` | Training, readiness checks, graduation status, demotion. Every threshold rule lives here. |
| `challenger` | `ShadowService`, `PredictionRepository` | Records the current challenger's prediction when a task is created; scores it when the person decides; demotes on drift. |
| `challenger` | `ChallengerRepository` | Challenger versions and their append-only status history. |
| `challenger` | `TrainingScheduler` | Trains a task's first challenger once enough decisions exist. Later versions are trained only on request. Runs on every replica; the database lets only one of them create the challenger. |
| `learning` | `DecisionTreeLearner`, `Backtest`, `DecisionTree` | CART decision tree (Gini impurity, binary splits) and a chronological backtest. |
| `dmn` | `DecisionRules`, `DmnExporter` | Flattens the tree into FEEL rules and writes a DMN 1.3 decision table. |
| `graduation` | `GraduationService`, `BpmnGraduator`, `GraduationReport`, `ProcessDefinitionSource`, `GraduationFileRepository` | Reads the deployed process, rewrites it, generates the child process, DMN and report, stores them in the database in the transaction that marks the challenger graduated, deploys them on request. |
| `routing` | `RouteJobHandler`, `RoutingService`, `RoutingRepository` | Decides per case of a graduated process whether the DMN decision stands or a person decides; records every decision. |
| `metrics` | `UnderstudyMetrics`, `AgreementGauges` | Micrometer counters for capture, shadow scoring, routing and the challenger lifecycle; agreement and coverage gauges refreshed every minute. See [operations](09-operations.md#metrics). |
| `scorecard` | `ScorecardService` | Read models for the API and dashboard. Asks `ChallengerService` for every threshold decision, so the dashboard cannot disagree with enforcement. |
| `api` | `TaskController`, `CurrentUserController`, `ApiExceptionHandler` | REST API, the signed-in account (`/api/me`), RFC 9457 errors. See [API](06-api.md). |
| `config` | `UnderstudyProperties`, `WorkerConfiguration`, `SecurityConfiguration`, `BasicSignInConfiguration`, `OidcSignInConfiguration` | Validated settings, the two job workers, HTTP security: roles and authorization in one place, one configuration per sign-in mode. See [configuration](05-configuration.md). |
| `domain` | `TaskRef`, `Literal`, `ProcessContract` | Shared types. `ProcessContract` holds the names generated BPMN depends on. |

Static files under `resources/static` form the dashboard: plain HTML, CSS and an ES module, no build step, no external resources.

## Key concepts

- **Task reference.** A user task is identified by `processId:elementId`, for example `claim-triage:triage-claim`. BPMN ids cannot contain `:`, so this is unambiguous.
- **Policy.** An entry under `understudy.tasks` that opts a task into learning and names its `inputs` and `outcome` variables.
- **Literal.** Every scalar value is stored in a canonical JSON literal form (`"APPROVE"`, `true`, `2500`). JSON literals for strings, numbers and booleans are also FEEL literals, so the same text serves as database value, class label and DMN output entry. Numbers are normalised, so `2`, `2L` and `2.0` are the same decision.
- **Challenger.** One trained version of a task's model. Status `SHADOW`, `GRADUATED`, `DEMOTED` or `RETIRED`. At most one non-retired challenger per task.
- **Confident.** A prediction with confidence at or above `understudy.graduation.min-confidence`. Only confident predictions would ever be automated; graduation is judged on them.

```text
SHADOW ──graduate──▶ GRADUATED ──drift / manual──▶ DEMOTED ──graduate──▶ GRADUATED
  │                                                   │
  └──────────── retrain (new version) ────────────────┴──▶ RETIRED
```

A graduated challenger cannot be retrained; demote it first.

## Data flow

### Capture and shadow prediction

The cluster's global user task listener creates a job for each user task lifecycle event. The engine holds the task until the job is completed.

```mermaid
sequenceDiagram
    participant Z as Zeebe
    participant CW as Capture worker
    participant CS as CaptureService
    participant DB as Database
    participant SH as ShadowService
    Z->>CW: listener job (CREATING), allow-listed variables only
    CW->>CS: record(TaskEvent)
    CS->>DB: INSERT observation (OPEN, inputs)
    alt first delivery and task has a policy
        CS->>SH: predict(task, inputs)
        SH->>DB: INSERT prediction (label, confidence, rule) or abstention
    end
    CW->>Z: complete job (no variables)
    Note over CW,Z: on any error while recording: log, then still complete
```

- The CREATING job carries the variables the person sees. The worker fetches only the variables named in some policy.
- A variable set to `null` counts as absent.
- If the current challenger cannot predict (an input it uses is missing or has another type), it abstains. The abstention is stored too, so it counts against coverage.

### Scoring

```mermaid
sequenceDiagram
    participant Z as Zeebe
    participant CW as Capture worker
    participant CS as CaptureService
    participant DB as Database
    participant SH as ShadowService
    participant CH as ChallengerService
    Z->>CW: listener job (COMPLETING), submitted variables
    CW->>CS: record(TaskEvent)
    CS->>DB: UPDATE observation SET DECIDED, outcome, decided_by
    CS->>SH: score(task, outcome)
    SH->>DB: UPDATE prediction SET agreed, scored_at (unscored rows only)
    opt challenger is GRADUATED
        SH->>CH: recent confident stats (drift window)
        alt full window and agreement below demotion threshold
            SH->>CH: demote("drift: ...")
        end
    end
    CW->>Z: complete job (no variables)
```

- The COMPLETING job carries what the person submitted, before the completion is final. Understudy only reads it.
- The outcome must be a string, number or boolean. Otherwise the decision is recorded without an outcome, a warning is logged, and it is not used for learning.
- A task created before Understudy was running has no OPEN row; it is recorded from the completion event alone.
- CANCELING marks the observation `CANCELED`, so a cancelled task is never mistaken for a decision.

### Training

`TrainingScheduler` runs every `understudy.learning.auto-train-interval` on every replica. For each policy whose task has no challenger and at least `min-training-decisions` decided examples, it trains one, as version 1 only. When two replicas train the same task at once, the unique `(task_ref, version)` lets only the first insert through; the second insert does nothing, and that replica creates nothing and retires nothing. `POST /api/tasks/{task}/challengers` trains a new version on request; the previous version is retired, and its shadow evidence does not carry over.

Training:

1. Loads every decided example (inputs and outcome), oldest first.
2. Infers each input's type. An input is usable only if all its non-null values share one type (number, string or boolean). Examples missing a usable input are left out.
3. **Backtest:** trains on the older `1 - holdout-fraction` share and scores the newest `holdout-fraction` share. This is the same direction in which the model will be used.
4. Trains the final tree on all examples.

The tree uses CART with Gini impurity. Numeric inputs split on `value < threshold`; string and boolean inputs split one-versus-rest on equality. Depth is capped by `max-depth`, and each leaf covers at least `min-samples-leaf` examples. Each leaf is a rule `R1`, `R2`, ... with its majority label and a Laplace-smoothed confidence: `(count of label + 1) / (leaf size + number of labels)`. Training is deterministic for the same data.

### Graduation

```mermaid
sequenceDiagram
    actor P as Person
    participant API as REST API
    participant GS as GraduationService
    participant CH as ChallengerService
    participant C as Orchestration Cluster API
    participant DB as Database
    P->>API: POST /api/tasks/{task}/graduation
    API->>GS: propose(task)
    GS->>CH: readiness(challenger)
    alt not ready
        GS-->>P: 409 with reasons
    end
    GS->>C: search latest process definition, get its XML
    GS->>GS: rewrite parent, build child, export DMN, render report
    GS->>CH: markGraduated (re-checks readiness, locks the challenger row)
    GS->>DB: INSERT graduation files (same transaction)
    GS-->>P: 201 proposal (file names, deployment hint)
    P->>P: review files (graduation.zip)
    P->>API: POST /api/tasks/{task}/graduation/deployment
    API->>GS: deploy(task)
    GS->>C: deploy DMN + child BPMN + parent BPMN (one deployment)
    GS-->>P: 201 deployment key and versions
```

Graduation always starts from the latest deployed version of the process, read from the cluster, never from a file on disk. The status change and the files are one transaction: if the status change fails (for example another request, on any replica, changed it first), nothing is stored. The proposal is stored once per challenger version and never replaced; `graduation.zip` and the deployment read it from the database, so every replica serves and deploys the same files.

### Routing

A graduated process runs the generated child process in place of the user task (see [generated models](#generated-bpmn-and-dmn)).

```mermaid
sequenceDiagram
    participant Z as Zeebe
    participant RW as Route worker
    participant RS as RoutingService
    participant DB as Database
    Z->>Z: business rule task evaluates DMN -> understudyResult
    Z->>RW: route job (headers: understudy-task, understudy-challenger), fetches understudyResult only
    RW->>RS: route(task, version, result)
    RS->>DB: current challenger
    RS->>RS: decide AUTO or HUMAN
    RS->>DB: INSERT routing (route, reason, confidence)
    RW->>Z: complete job with understudyRoute = "auto" | "human"
    alt auto
        Z->>Z: script task copies understudyResult.decision to the outcome variable
    else human
        Z->>Z: copy of the original user task
    end
```

People are the default. A case is routed `auto` only if all of these hold, checked in this order:

| Check | Reason recorded when it fails | Metric `cause` |
|---|---|---|
| The task has a current challenger | `no challenger` | `no_challenger` |
| Its version equals the `understudy-challenger` header of the process | `process built from vN, current challenger is vM` | `stale_process` |
| Its status is `GRADUATED` | `challenger vN is DEMOTED` (or `SHADOW`) | `not_graduated` |
| The task is still under `understudy.tasks` | `the task has no policy any more` | `no_policy` |
| The policy's inputs, outcome, limits and when-missing values are the ones it was trained with | `inputs, outcome, limits or when-missing changed since training` | `policy_changed` |
| Outcome variables unchanged since training | `the outcome variables changed since training` | `outcomes_changed` |
| No unconfirmed change of the process | `process version 7 differs from the approved one: changed review-late` | `process_changed` |
| It was trained with the policy's present `learn-from` date | `learn-from changed since training` | `learning_restarted` |
| `understudyResult` is present | `no challenger result` | `no_result` |
| The DMN returned a decision (no guard rule matched) | `challenger abstained: missing or unfamiliar input: ...` | `abstained` |
| Confidence is at least `min-confidence` | `confidence below 0.9` | `low_confidence` |
| The language model and questions are the ones the evidence was gathered with | `the language model or its questions changed` | `reader_changed` |
| The rule has enough evidence of its own and its decision is not reserved for people | `rule R3 may not decide on its own` | `rule_not_allowed` |
| Understudy decides the case again itself and gets the same decision from the same rule | `the decision table's result is not what the challenger decides` | `result_changed` |
| The case is not drawn for the audit sample (`human-sample-rate`) | `audit sample` | `audit_sample` |

An `auto` case records `confident, rule R3` (for example; metric cause `confident`). The `cause` is the `understudy.routes` tag described in [operations](09-operations.md#metrics). Because the check reads the challenger's current status on every case, a demotion or retraining takes effect on the next case without redeploying.

### Demotion

```mermaid
sequenceDiagram
    actor P as Person
    participant API as REST API
    participant CH as ChallengerService
    participant DB as Database
    participant RW as Route worker
    P->>API: POST /api/tasks/{task}/demotion {"reason": "..."}
    API->>CH: demote(task, reason)
    CH->>DB: UPDATE challenger SET DEMOTED WHERE status = GRADUATED
    API-->>P: 200 challenger view
    Note over RW: next route job: status is DEMOTED -> "human"
```

Automatic drift demotion uses the same `demote` call (see [scoring](#scoring)).

### Whose jobs count

The capture, route and read workers know a generated process by its header `understudy-task`. The header counts only in the process generated for exactly that task (`understudy_process_<slug>`, same tenant). In any other process, such as a copy with its own id:

- a user task is recorded as a task of its own, so nobody can feed evidence to another task;
- a route or read job fails with a message that names the right process, which becomes an incident. It never automates a case.

Each time `understudy.foreign.jobs` counts it. Camunda does not say who deployed a process, so a person who may deploy the generated process id itself can still change it; the [process check](07-graduation-and-safety.md#changing-the-process-after-graduation) notices that. Restrict that permission in Camunda.

## Generated BPMN and DMN

Names are derived from the task's slug: `processId__elementId` with every character other than `[A-Za-z0-9_]` replaced by `_`. Two configured tasks of one tenant whose slugs are the same, such as `a-b:x` and `a_b:x`, are refused at startup. For `claim-triage:triage-claim` the slug is `claim_triage__triage_claim`.

| Artifact | Id |
|---|---|
| DMN decision | `understudy_<slug>` |
| Child process | `understudy_process_<slug>` |
| Proposal folder in `graduation.zip` | `<slug>-v<version>/` |

### Parent process: the call activity swap

Only the graduated user task changes. It becomes a call activity with the **same id**, so sequence flows, boundary events and the diagram shape still point at it. The edit is spliced into the original XML text rather than re-serialised, so the diff a reviewer sees is limited to that element:

- the start tag is renamed to `callActivity`; unprefixed attributes (`id`, `name`, `default`, ...) stay; `implementation` and prefixed extension attributes (such as element template bindings) are dropped;
- the extension elements are replaced by `<zeebe:calledElement processId="understudy_process_<slug>" propagateAllChildVariables="true"/>`;
- the end tag is renamed.

Documentation, loop characteristics and every other byte stay as they were.

### Child process

```mermaid
flowchart LR
    S((Decision needed)) --> D[Understudy decides<br/>business rule task]
    D --> R[Understudy routes<br/>service task]
    R --> G{Confident?}
    G -->|understudyRoute = auto| A[Apply decision<br/>script task]
    A --> EA((Decided automatically))
    G -->|default| H[Copy of the original<br/>user task]
    H --> EP((Decided by a person))
```

| Element | Id | Configuration |
|---|---|---|
| Business rule task | `understudy_decides` | `zeebe:calledDecision decisionId="understudy_<slug>" resultVariable="understudyResult" bindingType="deployment"` |
| Service task | `understudy_routes` | job type `understudy-route` (from `understudy.workers.route-job-type`), retries 3, headers `understudy-task` and `understudy-challenger` |
| Exclusive gateway | `understudy_confident` | condition `=understudyRoute = "auto"`; default flow to the user task |
| Script task | `understudy_apply` | `=understudyResult.decision`, result variable = the policy's `outcome` |
| User task | original element id | deep copy of the original task: form, assignment, headers, listeners; plus header `understudy-task` |

The copied user task keeps the original element id. Its `understudy-task` header lets the capture worker count its decisions for the original task, so audit samples and uncertain cases keep feeding the evidence.

Both generated BPMN files are validated with Zeebe's BPMN model and design-time validators before they are returned.

Graduation is refused (HTTP 409) when the element is not part of the process, is not a user task, is a job worker-based user task (no `zeebe:userTask`), uses an embedded form (`camunda-forms:bpmn:` form key), or when another step binds a resource with `bindingType="deployment"`. It returns 404 if the element does not exist.

### DMN decision table

- DMN 1.3, hit policy **FIRST**.
- **Inputs:** only the variables the tree actually uses, with `typeRef` `number`, `string` or `boolean`. Names that are not plain FEEL names, and FEEL keywords, are quoted with backticks.
- **Outputs:** `decision` (typed when all outcomes share a type), `confidence` (number), `rule` (string).
- **Guard rules first:** one per input, `not(? instance of <type>)`, returning `decision = null`, `confidence = 0`, `rule = "missing or unfamiliar input: <name>"`. The engine therefore abstains exactly where the tree abstains.
- **Learned rules next:** one per tree leaf, mutually exclusive, with numeric ranges (`< 20000`, `[2000..20000[`, `>= 3`) and categorical tests (`"glass"`, `not("glass", "home")`). Each rule's description gives its support and confidence.

The DMN contains all learned rules, including those below `min-confidence`. Whether a rule's decision stands is decided by the route worker at run time, so `min-confidence` applies without redeploying.

Parity between the DMN and the tree is tested with the Zeebe broker's own DMN engine (`DmnExporterParityTest`), including missing and wrongly typed inputs.

### Why `bindingType="deployment"`

The business rule task binds the decision deployed in the same deployment. That pins each process version to the exact decision it was reviewed with. It is also why the three models must be deployed together: deploying the DMN alone later would not be picked up. `POST .../graduation/deployment` does this in one call.

## Data model

Flyway migrations in `db/migration`, from `V1__initial_schema.sql` on. Portable SQL, unchanged on H2 and PostgreSQL. JSON is stored as text. The database holds all of Understudy's state; no replica keeps state of its own.

### `observation`

One row per user task seen.

| Column | Type | Meaning |
|---|---|---|
| `user_task_key` | BIGINT, PK | Camunda user task key |
| `task_ref` | VARCHAR(512) | `processId:elementId` |
| `process_instance_key` | BIGINT | Process instance |
| `status` | VARCHAR(16) | `OPEN`, `DECIDED`, `CANCELED` |
| `inputs` | text | JSON object of allow-listed inputs; null for tasks without a policy, or after the [retention period](05-configuration.md#retention) |
| `outcome` | VARCHAR(4096) | The person's decision as a literal |
| `decided_by` | VARCHAR(255) | Assignee at completion; null like `inputs` |
| `created_at`, `closed_at` | timestamp with time zone | Lifecycle times (used for handling time) |

### `challenger`

| Column | Type | Meaning |
|---|---|---|
| `id` | BIGINT identity, PK | |
| `task_ref` | VARCHAR(512) | |
| `version` | INT | Unique per task; never reused |
| `status` | VARCHAR(16) | `SHADOW`, `GRADUATED`, `DEMOTED`, `RETIRED` |
| `status_reason` | VARCHAR(1024) | Why the status last changed; `trained on N decisions` after training |
| `model` | text | The decision tree as JSON |
| `backtest` | VARCHAR(4096) | Backtest metrics as JSON |
| `created_at`, `status_changed_at` | timestamp with time zone | |
| `learn_from` | timestamp with time zone | The policy's `learn-from` date it was trained with; null for every decision |
| `policy_fingerprint` | VARCHAR(64) | Fingerprint of the inputs, limits and when-missing values it was trained with; null for challengers trained before V6 |
| `approved_child` | text | The generated child process an operator confirmed, like `approved_process`; null while only the generated one is approved |
| `process_checked_at` | timestamp with time zone | When its processes were last compared with the approved ones |
| `approved_process` | text | The process model its graduation was approved for: a hash per BPMN element, as JSON |
| `paused_version`, `paused_reason` | INT, VARCHAR(1000) | Set while it is paused because another process model was deployed |

### `challenger_status_change`

Append-only history of every challenger status, written in the transaction of each status change. A pause and its end are rows from `GRADUATED` to `GRADUATED`, and so are a deployment and a pull request. Challengers trained before V2 have no rows before their next change.

| Column | Type | Meaning |
|---|---|---|
| `id` | BIGINT identity, PK | Order of the changes |
| `challenger_id` | BIGINT, FK `challenger` | |
| `from_status` | VARCHAR(16) | Previous status; null for the training that created the challenger |
| `status` | VARCHAR(16) | New status |
| `reason` | VARCHAR(1024) | Why, as stored in `challenger.status_reason` |
| `changed_by`, `changed_by_id` | VARCHAR | Who, by name and by the account's stable id (`sub` in mode `oidc`); null for what Understudy did itself |
| `changed_at` | timestamp with time zone | |

### `graduation_file`

The files of graduation proposals, so every replica serves and deploys the same ones.

| Column | Type | Meaning |
|---|---|---|
| `task_ref`, `challenger_version`, `revision`, `file_name` | PK; FK `(task_ref, challenger_version)` to `challenger (task_ref, version)` | One row per file of a proposal. A new proposal of the same version is its next revision; earlier ones stay |
| `content` | text | The rewritten process, child process, DMN or `GRADUATION.md` |
| `created_at` | timestamp with time zone | |

### `prediction`

| Column | Type | Meaning |
|---|---|---|
| `user_task_key`, `challenger_id` | PK | One prediction per task and challenger |
| `predicted` | VARCHAR(4096) | Predicted literal; null when the challenger abstained |
| `confidence` | DOUBLE | 0 for abstentions |
| `rule_id` | VARCHAR(64) | Leaf that decided |
| `agreed` | BOOLEAN | Set when the person decided; null for abstentions |
| `review`, `review_note`, `reviewed_by`, `reviewed_by_id`, `reviewed_at` | | A second person's verdict on a disagreement: `PERSON` or `CHALLENGER` was right |
| `created_at`, `scored_at` | timestamp with time zone | |

### `pending_text`

Texts waiting for the language model. A row is deleted as soon as its text is read or given up after five attempts. `claimed_until` is a lease: one replica works on the text until then, and it doubles as the retry delay.

### `routing`

The audit trail of graduated tasks: one row per route job.

| Column | Type | Meaning |
|---|---|---|
| `id` | BIGINT identity, PK | |
| `task_ref` | VARCHAR(512) | |
| `challenger_version` | INT | Version the process was built from |
| `process_instance_key` | BIGINT | The child process instance |
| `route` | VARCHAR(8) | `AUTO` or `HUMAN` |
| `reason` | VARCHAR(255) | See the routing table above |
| `confidence` | DOUBLE | Null when no confidence was given |
| `created_at` | timestamp with time zone | |

## Threading and fail-open

- Job workers are opened by `WorkerConfiguration` with the Camunda client's job worker defaults. Each job is handled on a client worker thread.
- **Capture is local and quick:** a few indexed SQL statements in one transaction, plus a tree walk for the prediction. It makes no remote calls.
- **Capture is fail-open:** any exception while recording is logged (`Could not record the ... event of user task ...; the task continues unobserved`) and the listener job is still completed. Observation never blocks people's work. The cost is a missing observation, not a stuck task.
- If completing the job itself fails (cluster unreachable), the client reports the job as failed; the listener's `retries: 3` then lets Zeebe retry, and an incident appears in Operate after the last retry.
- A capture job that is not a task listener job fails on purpose, so the misconfiguration shows up as an incident.
- **Routing fails closed:** a route job without valid Understudy headers fails with a message that names the problem, which becomes an incident. Any doubt about the challenger routes the case to a person.
- **Evidence packs** are written to a temporary file in one read-only transaction and sent after it, two at a time per replica, so a slow download never holds a database connection that capture and routing need.
- Learned trees are immutable and cached per challenger id, so the route worker does not re-parse a model per case.

## Idempotency

Listener jobs can be delivered more than once (for example after a timeout), possibly to another replica while the first is still handling them. Requests and scheduled jobs can run on several replicas at once. Every guarantee below is the database's, never a replica's memory.

| Write | How a repeat or a concurrent attempt is handled |
|---|---|
| Observation open | Primary key `user_task_key`, `INSERT ... ON CONFLICT DO NOTHING`: a duplicate does nothing, no second prediction is made, and the capture transaction stays usable (on PostgreSQL a failed insert would abort it). |
| Observation decide / cancel | Updates only rows still `OPEN`. A repeated completion changes nothing. |
| Prediction save | Primary key `(user_task_key, challenger_id)`, `ON CONFLICT DO NOTHING`. |
| Prediction score | Updates only rows with `scored_at IS NULL`, one prediction at a time; drift is checked and metrics are counted only for what this call scored. |
| Challenger insert | Unique `(task_ref, version)`, `ON CONFLICT DO NOTHING`: of two concurrent trainings the second creates nothing. A training on request then answers HTTP 409 (or 429 when the same replica is training already); the scheduler, which only ever inserts version 1, skips the task. |
| Challenger status change | Optimistic: `UPDATE ... WHERE status = <expected>`; a concurrent change waits for the first one's row lock, then matches no row. A lost race returns HTTP 409 (or is logged, for drift demotion). Each change is appended to `challenger_status_change` in the same transaction. |
| Graduation files | Inserted in the transaction of the status change, after it: a graduation that loses the race stores nothing. Primary key per task, version, revision and file: a proposal is never replaced. |

Routing rows are not deduplicated: if a route job is retried after Understudy recorded it, a second audit row is written for the same process instance.

## Security and data minimisation

- **Allow-list.** The capture worker asks Zeebe only for the variables named in policies (`inputs` and `outcome`). With no policy configured it requests a single name no process defines, because an empty fetch list would mean "all variables". The route worker fetches only `understudyResult`.
- **What is stored for tasks without a policy:** task reference, keys, status and timestamps, used for volume and handling-time scorecards. No variables, and not who decided.
- **Personal data:** `decided_by` stores the assignee's user id. Inputs are stored as configured; do not allow-list personal data you do not need. An optional [retention period](05-configuration.md#retention) blanks both for old decisions.
- **API:** two roles, enforced on the server by HTTP method: reading (`GET` under `/api/**` and `/actuator/**`) needs `VIEWER`, every other request there needs `OPERATOR`, which includes `VIEWER`; a refused request gets a `403` problem detail. `SecurityConfiguration` holds these rules, the headers and the error handling for every sign-in mode; the mode itself is a small `SignIn` contribution. Mode `basic` (default): stateless HTTP Basic, no session, no cookie, users from configuration with `DelegatingPasswordEncoder` passwords. Mode `oidc`: the dashboard signs in through an OpenID Connect provider (`oauth2Login`, session cookie, cookie-to-header CSRF tokens, sign-out, a longest session age), API clients send bearer JWTs (`oauth2ResourceServer`, stateless, no CSRF token needed); roles are mapped from a configurable claim (`OidcRoleMapping`). In every mode, state-changing requests that a browser marks as cross-site (`Sec-Fetch-Site`, or `Origin` where that is missing) are refused, the Content Security Policy allows only same-origin resources, and only `/actuator/health` is public. `GET /api/me` tells the dashboard the account's roles so it can disable what the role may not do; the server stays the authority. See [API](06-api.md#authentication) and [configuration](05-configuration.md#sign-in-and-roles-understudysecurity).
- **Errors** never return stack traces or cluster internals; details go to the log.
- **XML:** BPMN from the cluster is parsed with DOCTYPEs, external entities, external DTDs and schemas, and XInclude disabled.
- **Container:** the image runs as a non-root user (uid 10001) on a JRE-only base.

## Scaling and production

- **Database:** PostgreSQL. The `h2` profile is only for a quick trial on one machine. See [configuration](05-configuration.md#postgresql).
- **Multiple replicas** are supported behind any load balancer, without shared storage (sign-in mode `oidc` needs sticky sessions, because dashboard sessions live in the replica). All state, graduation proposals included, is in the shared database, so any replica can answer any request. Zeebe hands each job to one worker; every write is idempotent or optimistic (see [idempotency](#idempotency)); the training scheduler runs on every replica, and the database lets only one create a task's first challenger. The only state a replica keeps is a cache of immutable learned trees.
- **Availability:** while Understudy is down, new user tasks wait in CREATING and graduated cases wait at "Understudy routes". Run at least two replicas in production and monitor `/actuator/health`, and scrape `/actuator/prometheus` (see [operations](09-operations.md)).
- **Metrics** are per replica: counters count what that replica handled, so sum them across replicas. Every replica reports the same agreement gauges, computed from the shared database.
- **Kubernetes:** the [Helm chart](../charts/understudy/README.md) runs two replicas against PostgreSQL with liveness and readiness probes (`/actuator/health/liveness`, `/actuator/health/readiness`) and a PodDisruptionBudget.
- **Volume:** capture costs a few SQL statements per task event. Scorecards are computed on request with a handful of queries per task. Measured throughput: [performance](11-performance.md).

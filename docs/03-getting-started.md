# 3. Getting started

This guide runs everything on one machine: Camunda 8.10 in Docker, the Understudy service, and a demo that plays a claims team. At the end you will have graduated a user task to a DMN decision and seen it decide claims.

Every step shows the command for **Windows (PowerShell)** and **macOS / Linux (bash)**. Run all commands from the repository root (the folder that contains `pom.xml`).

## What you need

| Tool | Version | Check |
|---|---|---|
| Java (JDK) | 21 | `java -version` |
| Maven | 3.9 | `mvn -v` |
| Docker | Docker Desktop (Windows, macOS) or Docker Engine with the Compose plugin (Linux) | `docker compose version` |

Free ports: 8080, 26500 and 9600 for Camunda, 8090 for Understudy. If something else uses them, see [Ports already in use](#ports-already-in-use).

About 2 GB of free memory: the Camunda container is capped at 1 GB.

On Windows PowerShell 5.1, `curl` is an alias for `Invoke-WebRequest`. Always type `curl.exe` in this guide's commands.

## Step 1: Build

Windows (PowerShell):

```powershell
mvn -DskipTests package
```

macOS / Linux:

```bash
mvn -DskipTests package
```

Expected: the build ends with `BUILD SUCCESS` and these two files exist:

```text
understudy-app/target/understudy-app-0.5.0-SNAPSHOT.jar
understudy-demo/target/understudy-demo-0.5.0-SNAPSHOT.jar
```

To also run the tests, use `mvn verify` instead. See [CONTRIBUTING.md](../CONTRIBUTING.md).

## Step 2: Start Camunda 8.10

The compose file starts PostgreSQL, where Understudy keeps its data, and one Orchestration Cluster container (Zeebe, Operate, Tasklist, Admin). The cluster's configuration, `docker/camunda/application.yaml`, already registers the global user task listener that feeds Understudy (job type `understudy-capture`).

Windows (PowerShell):

```powershell
docker compose -f docker/docker-compose.yaml up -d
```

macOS / Linux:

```bash
docker compose -f docker/docker-compose.yaml up -d
```

Wait until the container is healthy. This takes about 30 to 90 seconds the first time (the image is downloaded first).

```bash
docker compose -f docker/docker-compose.yaml ps
```

Expected: `understudy-orchestration` and `understudy-postgres` show `Up ... (healthy)`. If port 5432 is taken, set `UNDERSTUDY_DB_PORT` before starting and point `UNDERSTUDY_DB_URL` at the same port in step 3. The helper container `understudy-camunda-data-init` runs once and exits; that is normal.

Check it in a browser: <http://localhost:8080/operate> and <http://localhost:8080/tasklist>. Sign in with `demo` / `demo`.

## Step 3: Start Understudy

Understudy connects to `http://localhost:8080` (REST) and `http://localhost:26500` (gRPC) by default. It stores its data, graduation files included, in the PostgreSQL from step 2 (`localhost:5432`, database, user and password `understudy`).

Windows (PowerShell):

```powershell
java -jar understudy-app/target/understudy-app-0.5.0-SNAPSHOT.jar
```

macOS / Linux:

```bash
java -jar understudy-app/target/understudy-app-0.5.0-SNAPSHOT.jar
```

Expected: the log ends with a line like `Started UnderstudyApplication in ... seconds` and Tomcat listens on port 8090. Leave this terminal open.

Check it from a second terminal:

Windows (PowerShell):

```powershell
curl.exe http://localhost:8090/actuator/health
```

macOS / Linux:

```bash
curl http://localhost:8090/actuator/health
```

Expected:

```json
{"status":"UP"}
```

The default login for the dashboard and API is `understudy` / `understudy`. That is fine for this local trial only: as long as you use it, nobody but this machine can reach Understudy, and the log says so. To set your own, start Understudy with environment variables:

Windows (PowerShell):

```powershell
$env:UNDERSTUDY_USER = "admin"
$env:UNDERSTUDY_PASSWORD = "choose-a-long-password"
java -jar understudy-app/target/understudy-app-0.5.0-SNAPSHOT.jar
```

macOS / Linux:

```bash
UNDERSTUDY_USER=admin UNDERSTUDY_PASSWORD='choose-a-long-password' \
  java -jar understudy-app/target/understudy-app-0.5.0-SNAPSHOT.jar
```

Alternative: run Understudy in Docker next to Camunda instead of with `java -jar`:

```bash
docker compose -f docker/docker-compose.yaml --profile app up -d --build
```

The container keeps its database and generated files in the `understudy-data` volume. Download graduation files through the API or dashboard (`graduation.zip`) in that case.

## Step 4: Run the demo claims team

The demo deploys the `claim-triage` process and its form (only if the process is not deployed yet, so it never undoes a graduation), starts claims, and completes the "Triage claim" user tasks as four simulated handlers (`alice`, `bob`, `chandra`, `dmitri`). They follow an unwritten policy (large or frequent claims are investigated, small glass and modest gold-tier claims are fast-tracked, the rest are standard) and deviate from it at random 3% of the time, as real people do.

Understudy is already configured to learn this task: inputs `claimAmount`, `claimType`, `customerTier`, `priorClaims`, `policyAgeMonths`; outcome `triageDecision`.

Windows (PowerShell):

```powershell
java -jar understudy-demo/target/understudy-demo-0.5.0-SNAPSHOT.jar
```

macOS / Linux:

```bash
java -jar understudy-demo/target/understudy-demo-0.5.0-SNAPSHOT.jar
```

Expected demo output (claim ids and timings differ):

```text
Claims team [alice, bob, chandra, dmitri] starts with 300 claims (noise 0.03, drift false, seed 42)
Started 300 claims
alice triaged CLM-...-00001 (motor 2841.17, standard customer, 0 prior claims, policy 57 months) as STANDARD
...
Claims team finished in ... s: 300/300 claims triaged, decisions {...}, ... deviated from policy, 0 tasks not started by this run, 0 tasks failed
```

The demo exits when it is done.

In the Understudy terminal, within 30 seconds of the 60th decision, you should see:

```text
Trained challenger v1 of claim-triage:triage-claim on ... decisions: ... rules over [...]; backtest on the newest ...: agreement ...%, confident coverage ...%, confident agreement ...%
```

Why a second run is needed: the demo starts all its claims at once, so all 300 tasks were created before the challenger existed. Shadow predictions are made when a task is created, so they start with the next batch.

## Step 5: Collect shadow evidence

Windows (PowerShell):

```powershell
java -jar understudy-demo/target/understudy-demo-0.5.0-SNAPSHOT.jar --demo.claims=150
```

macOS / Linux:

```bash
java -jar understudy-demo/target/understudy-demo-0.5.0-SNAPSHOT.jar --demo.claims=150
```

Every new task now gets a silent prediction, scored when the simulated handler completes it. Graduation needs at least 50 confident shadow predictions that agree with people at least 95% of the time, enough of them to prove that 95% is no luck, and a review of every confident disagreement (the defaults, see [configuration](05-configuration.md)). If the dashboard still shows "needs N more confident shadow decisions", run the demo again.

## Step 6: Review in the dashboard

Open <http://localhost:8090/> and sign in with your Understudy credentials. Select `claim-triage:triage-claim`.

You see:

- the stage (Collecting, Shadow, Ready, Graduated, Demoted) and the next step;
- the evidence against each threshold, the backtest and live agreement;
- the learned rules, exactly as they would be exported to DMN;
- recent disagreements between the challenger and people.

Choose **Download DMN** to look at the decision table now. You can open it in Camunda Modeler.

The same data is available from the API:

Windows (PowerShell):

```powershell
curl.exe -u understudy:understudy http://localhost:8090/api/tasks/claim-triage:triage-claim
```

macOS / Linux:

```bash
curl -u understudy:understudy http://localhost:8090/api/tasks/claim-triage:triage-claim
```

## Step 7: Graduate and deploy

When the stage is **Ready**:

1. Choose **Graduate**. Understudy reads the deployed `claim-triage` process from the cluster and stores four files in its database as the proposal of challenger v1:
   - `claim-triage.bpmn`: the original process, with the user task replaced by a call activity of the same id;
   - `understudy_process_claim_triage__triage_claim.bpmn`: the generated child process;
   - `understudy_claim_triage__triage_claim.dmn`: the decision table;
   - `GRADUATION.md`: the evidence report.
2. Choose **Download proposal** and review the files, above all `GRADUATION.md`. Nothing is deployed yet.
3. Choose **Deploy**. The three models are deployed in one deployment.

With curl instead of the dashboard:

```bash
curl -u understudy:understudy -X POST http://localhost:8090/api/tasks/claim-triage:triage-claim/graduation
curl -u understudy:understudy -o proposal.zip http://localhost:8090/api/tasks/claim-triage:triage-claim/graduation.zip
curl -u understudy:understudy -X POST http://localhost:8090/api/tasks/claim-triage:triage-claim/graduation/deployment
```

(On Windows, use `curl.exe` with the same arguments.)

See [graduation and safety](07-graduation-and-safety.md) for what each step checks.

## Step 8: Watch it decide

Run the demo again:

```bash
java -jar understudy-demo/target/understudy-demo-0.5.0-SNAPSHOT.jar --demo.claims=100
```

New claims start the new process version. Confident claims are decided by the DMN and never reach the team. The rest (uncertain cases and the 5% audit sample) reach the team through the copied user task in the child process. Because automated claims never reach the team, the demo ends with a warning that some claims never reached it. That is expected.

The dashboard now shows the automation rate, and Operate shows instances ending at "Decided automatically" or "Decided by a person".

## Step 9: Pull it back (kill switch)

In the dashboard, choose **Demote** and give a reason. Or:

```bash
curl -u understudy:understudy -X POST -H "Content-Type: application/json" \
  -d '{"reason":"Testing the kill switch"}' \
  http://localhost:8090/api/tasks/claim-triage:triage-claim/demotion
```

From the next case on, every claim goes to a person, without redeploying anything. The challenger keeps predicting in shadow mode and can graduate again.

To exercise automatic drift demotion, the demo can switch the team to a newer policy (claims on policies younger than 3 months are also investigated): `--demo.drift=true`. Automatic demotion only judges a full window of 30 audited confident decisions, and at the default 5% audit sample that takes many claims. See [drift demotion](07-graduation-and-safety.md#drift-demotion).

## More: a process with an AI agent

The second demo story is a bank's loan process. An AI agent (an ad-hoc sub-process) picks the tools it needs, such as the credit bureau or bank statements, and recommends a decision. A DMN table checks affordability and another service the identity, all in parallel. An underwriter then reviews the recommendation.

```bash
java -jar understudy-demo/target/understudy-demo-0.5.0-SNAPSHOT.jar --demo.story=loans --demo.claims=400
```

Understudy learns from `loan-application:review-recommendation` when underwriters simply confirm the AI and when they overrule it, for example because the loan is not affordable. Train, collect shadow evidence, review the disagreements and graduate it like the claims task. Two limits of its policy always hold: a person takes every rejection, and every loan above 35,000.

A scripted stand-in plays the agent, so the demo needs no model and is repeatable. To let a real one play it, set `demo.ai.url` and `demo.ai.model` ([demo settings](05-configuration.md#demo-settings)).

## More: real issues, a real AI agent

The third story runs live issues of a public GitHub project through Camunda's AI Agent connector and compares with what the maintainers decided. It needs a model. See [the live issue desk](12-live-issue-desk.md).

## Clean up

Stop Understudy with Ctrl+C. Then stop Camunda.

Keep the data:

```bash
docker compose -f docker/docker-compose.yaml down
```

Delete everything, including Camunda's data (`-v` removes the volumes):

```bash
docker compose -f docker/docker-compose.yaml down -v
```

To reset Understudy as well, delete the `data` folder in the folder you started it from. Reset both sides together: Understudy's records refer to Camunda's task keys.

## Troubleshooting

### Ports already in use

Symptom: `docker compose up` fails with `port is already allocated` or `address already in use`, or Understudy fails with `Port 8090 was already in use`.

Find what uses a port:

Windows (PowerShell):

```powershell
Get-NetTCPConnection -LocalPort 8080 -State Listen
```

macOS / Linux:

```bash
lsof -i :8080
```

Or move this stack to other host ports. The containers keep their standard ports inside; only the host side changes.

Windows (PowerShell):

```powershell
$env:CAMUNDA_REST_PORT = "18080"
$env:CAMUNDA_GRPC_PORT = "36500"
$env:CAMUNDA_MANAGEMENT_PORT = "19600"
docker compose -f docker/docker-compose.yaml up -d
```

macOS / Linux:

```bash
CAMUNDA_REST_PORT=18080 CAMUNDA_GRPC_PORT=36500 CAMUNDA_MANAGEMENT_PORT=19600 \
  docker compose -f docker/docker-compose.yaml up -d
```

Then point Understudy and the demo at the new ports. For a different Understudy port, set `UNDERSTUDY_PORT`.

Windows (PowerShell):

```powershell
$env:CAMUNDA_REST_ADDRESS = "http://localhost:18080"
$env:CAMUNDA_GRPC_ADDRESS = "http://localhost:36500"
java -jar understudy-app/target/understudy-app-0.5.0-SNAPSHOT.jar
```

macOS / Linux:

```bash
export CAMUNDA_REST_ADDRESS=http://localhost:18080
export CAMUNDA_GRPC_ADDRESS=http://localhost:36500
java -jar understudy-app/target/understudy-app-0.5.0-SNAPSHOT.jar
```

Set the same two variables in the terminal where you run the demo. When Understudy runs in Docker (`--profile app`), set `UNDERSTUDY_HOST_PORT` to change its host port.

### Docker Desktop does not start

- Windows: Docker Desktop needs WSL 2 or Hyper-V. Run `wsl --status` and install or update WSL with `wsl --update` if needed. Make sure virtualization is enabled in the BIOS/UEFI.
- Check that the engine runs: `docker info` must print server details, not an error.
- If the Camunda container restarts in a loop, give Docker at least 2 GB of memory (Docker Desktop, Settings, Resources).

### Tasks stay in CREATING; the demo finds no tasks

Symptom: the demo logs `No triage task appeared for PT1M; stopping` and warns that claims never reached the team. Operate shows instances waiting at the user task; Tasklist shows nothing.

Cause: the cluster's global user task listener creates a job of type `understudy-capture` for each task, and the task waits in CREATING until that job is completed. If Understudy is not running or cannot reach the cluster, nobody completes the job.

Fix:

1. Start Understudy (step 3) and check its log for connection errors to `localhost:26500`.
2. Check that `CAMUNDA_GRPC_ADDRESS` and `CAMUNDA_REST_ADDRESS` point at the cluster's host ports.
3. Check that `understudy.workers.capture-job-type` matches the listener's `type` (both default to `understudy-capture`).

Waiting tasks continue as soon as Understudy completes their jobs. This blocking is by design of Camunda task listeners; Understudy keeps its part quick and fail-open (see [architecture](04-architecture.md#threading-and-fail-open)).

### The dashboard stays empty

Cause: the cluster has no global user task listener for Understudy, so no events arrive. This happens when you use your own cluster instead of `docker/`. Add the listener as described in [configuration](05-configuration.md#global-user-task-listener).

### 401 Unauthorized

- Browser: reload the page and sign in again. The browser caches Basic credentials per session; close all its windows to clear them.
- curl: pass `-u user:password`. Without it every `/api/**` call returns 401.
- If you set `UNDERSTUDY_USER` or `UNDERSTUDY_PASSWORD`, use those values; the defaults no longer apply.
- Sign-in mode `oidc`: API clients send `Authorization: Bearer <token>`; when the dashboard's session has expired, reload the page to sign in again through the provider.

### 403 Forbidden: "Your role does not allow this request"

The account is a viewer, or has no role, and the request needs more. Changes (train, graduate, deploy, demote) need the operator role. The dashboard shows the signed-in account and its role in the header. See [sign-in and roles](05-configuration.md#sign-in-and-roles-understudysecurity).

### 403 Forbidden on a POST from another web page

Understudy refuses state-changing requests that a browser marks as cross-site. Call the API from the dashboard, curl or a server-side client. See [API](06-api.md#authentication).

### "Training needs at least 60" or no challenger appears

Fewer than 60 tasks have been decided with recorded inputs and a text, number or boolean outcome. A completion without such an outcome is logged as a warning and not used for learning. Run the demo again or lower `understudy.learning.min-training-decisions` (minimum 10).

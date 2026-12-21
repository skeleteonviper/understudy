# Understudy for Camunda 8

[![CI](https://github.com/skeleteonviper/understudy/actions/workflows/ci.yml/badge.svg)](https://github.com/skeleteonviper/understudy/actions/workflows/ci.yml)
[![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

Understudy watches how people complete Camunda 8 user tasks, learns a decision model in shadow mode, measures how often it agrees with them on live work, and graduates the task to a DMN decision only when the evidence says it is safe.

Status: v0.5 (early, working end to end; no production reference yet). License: [Apache-2.0](LICENSE). Built for Camunda 8.10 (Orchestration Cluster, Java client, Spring Boot 4.2). It does not support Camunda 7.

## See it in three minutes

https://github.com/user-attachments/assets/730096e1-b58b-412d-a509-63e2cd779a3d

How to connect Understudy to your own Camunda 8. Every step as text to copy: [docs/15-connect-your-camunda.md](docs/15-connect-your-camunda.md).

## The problem

Many user tasks are routine decisions: triage a claim, approve a small refund, route a request. Teams want to automate them. Today that means someone writes rules or trains a model, and then the business asks: "How do we know it decides like our people do?"

Nobody can answer that with production evidence before the switch. Backtests on exported data are a start, but they say nothing about this week's cases. So the decision stays manual, or it is automated on trust.

Understudy answers the question with evidence collected from your own running processes, without changing them until a person approves.

## How it works

1. **Watch.** A cluster-wide [global user task listener](https://docs.camunda.io/docs/components/concepts/global-user-task-listeners/) sends every user task event to Understudy. For the tasks you opt in, it records the allow-listed inputs the person saw and the decision they made. No BPMN change is needed.
2. **Shadow.** Once enough decisions are recorded, Understudy trains a readable decision tree (the "challenger"). From then on it predicts every new task silently, before the person decides. Nothing is automated.
3. **Score.** Each prediction is compared with the person's decision. Understudy reports agreement on the cases it is confident about, how many cases it could take over, and every disagreement.
4. **Graduate.** When the challenger meets your thresholds, a person asks Understudy to graduate the task. It generates a DMN decision table, a child process and a minimally changed parent process, plus a `GRADUATION.md` evidence report. A person reviews and deploys them.
5. **Keep watching, or demote.** After graduation, confident cases are decided by the DMN. A random audit sample and every uncertain case still go to people, and their decisions keep measuring agreement. If agreement drops, Understudy demotes the task on its own. A kill switch does the same on request, without redeploying.

```mermaid
flowchart LR
    A[People complete<br/>user tasks] -->|global listener| B[Watch:<br/>record inputs + decisions]
    B --> C[Train challenger<br/>decision tree]
    C --> D[Shadow:<br/>predict silently]
    D --> E[Score against<br/>people's decisions]
    E -->|thresholds met| F[Graduate:<br/>DMN + BPMN + report]
    F -->|person reviews<br/>and deploys| G[Confident cases<br/>decided by DMN]
    G -->|audit sample +<br/>uncertain cases| A
    G -->|agreement drops<br/>or kill switch| H[Demoted:<br/>people decide all]
    H --> D
```

## Key features

- **Zero BPMN changes to start.** Observation uses a global user task listener configured once per cluster.
- **Allow-listed data only.** Understudy fetches and stores only the variables you name per task.
- **Fail-open capture.** A capture error is logged and the listener job is still completed, so observing never blocks people's work.
- **Readable models.** The challenger is a CART decision tree. Each leaf is one rule a business reviewer can read.
- **Exact DMN export.** The tree becomes a DMN 1.3 decision table (hit policy FIRST, guard rules for missing inputs). Tests check it decides exactly like the tree, using the DMN engine the Zeebe broker runs.
- **Evidence before change.** Graduation is refused (HTTP 409 with reasons) until the shadow evidence meets the configured thresholds.
- **Minimal, reviewable BPMN diff.** Only the user task changes: it becomes a call activity with the same id. Flows, boundary events and layout stay as they were.
- **People stay in the loop.** Audit sampling, automatic drift demotion, and a kill switch that takes effect on the next case.
- **Dashboard and REST API.** Scorecards for every task, evidence, rules, disagreements and actions. Viewer and operator roles; HTTP Basic out of the box, or sign-in through your OpenID Connect provider (Keycloak, Entra ID, Okta) with bearer tokens for CI.
- **Prometheus metrics.** Captures, capture failures, shadow agreement, routes, graduations and demotions, with sample alert rules. See [operations](docs/09-operations.md).

## Quickstart (about 10 minutes)

This runs a local Camunda 8.10, Understudy, and a demo that simulates a claims team triaging insurance claims. The full step-by-step version, with Windows commands, expected output and troubleshooting, is in [docs/03-getting-started.md](docs/03-getting-started.md).

Prerequisites: Java 21, Maven 3.9, Docker (Docker Desktop on Windows and macOS). Commands below are for bash; run them from the repository root.

1. Build:

   ```bash
   mvn -DskipTests package
   ```

2. Start Camunda 8.10 (with the global user task listener already configured):

   ```bash
   docker compose -f docker/docker-compose.yaml up -d
   ```

3. Start Understudy (dashboard and API on port 8090):

   ```bash
   java -jar understudy-app/target/understudy-app-0.6.0-SNAPSHOT.jar
   ```

4. In a second terminal, run the demo claims team (300 claims):

   ```bash
   java -jar understudy-demo/target/understudy-demo-0.6.0-SNAPSHOT.jar
   ```

   Understudy trains the first challenger automatically once 60 decisions are recorded.

5. Run the demo again so the challenger can predict new tasks in shadow mode:

   ```bash
   java -jar understudy-demo/target/understudy-demo-0.6.0-SNAPSHOT.jar --demo.claims=150
   ```

6. Open the dashboard at <http://localhost:8090/> and sign in with `understudy` / `understudy`. Select `claim-triage:triage-claim`. When its stage is **Ready**, choose **Graduate**, review the proposal (**Download proposal**), then choose **Deploy**.

7. Run the demo once more. Confident claims are now decided by the DMN; the rest still reach the simulated team.

The default credentials `understudy` / `understudy` (an operator) are for local trials only: with them, only your own machine can reach Understudy. Set `UNDERSTUDY_USER` and `UNDERSTUDY_PASSWORD` for anything else, add read-only viewers, or sign in through your identity provider: see [sign-in and roles](docs/05-configuration.md#sign-in-and-roles-understudysecurity).

Want to see it on real data? Two complete examples:

- **[Home loans](docs/13-home-loans.md):** a headless bank process with 2,533 applications a real lender decided. Understudy refused its first model, proved the second, then decided 81% of the remaining cases and matched the lender in 96.6% of them.
- **[Live issue desk](docs/12-live-issue-desk.md):** real GitHub issues and a real AI agent. The AI agreed with the maintainers 47% of the time, and Understudy refused to automate the task.

Thinking about one of your own tasks? See [how to run a pilot](docs/14-pilot.md).

## Run in production

- **Container image:** `ghcr.io/skeleteonviper/understudy` (linux/amd64 and linux/arm64), published for every release.
- **Helm chart:** runs Understudy next to the Camunda 8 Helm chart, with PostgreSQL, two replicas and health probes. See the [chart README](charts/understudy/README.md).

  ```bash
  helm install understudy oci://ghcr.io/skeleteonviper/charts/understudy --version 0.5.0 \
    --set database.url=jdbc:postgresql://postgres:5432/understudy \
    --set secrets.existingSecret=understudy-credentials
  ```

- **Camunda 8 SaaS:** see [docs/10-camunda-saas.md](docs/10-camunda-saas.md).

The image and chart are published by the release workflow from version 0.2.0 on.

## Project structure

```text
understudy/
├── pom.xml                     Maven parent (Spring Boot 4.2, Camunda 8.10.13, Java 21)
├── understudy-app/             The Understudy service
│   └── src/main/
│       ├── java/dev/understudy/
│       │   ├── capture/        Global listener worker, observations
│       │   ├── learning/       Decision tree learner, backtest
│       │   ├── challenger/     Challenger lifecycle, shadow predictions, scoring, training scheduler
│       │   ├── dmn/            Tree to decision rules to DMN 1.3
│       │   ├── graduation/     BPMN rewrite, child process, report, deployment
│       │   ├── routing/        Route worker for graduated processes
│       │   ├── metrics/        Micrometer counters and gauges (Prometheus)
│       │   ├── scorecard/      Read models for the API and dashboard
│       │   ├── api/            REST API and error handling
│       │   ├── config/         Properties, job workers, security
│       │   └── domain/         Shared types and the BPMN/DMN naming contract
│       └── resources/
│           ├── application.yaml, application-h2.yaml
│           ├── db/migration/   Flyway schema
│           ├── graduation/     Child process template
│           └── static/         Dashboard (plain HTML, CSS, JS)
├── understudy-demo/            Demo: a claims process, a loan process with an AI agent, a live GitHub issue desk, and simulated teams (not part of the product)
├── understudy-bank/            Example: a headless home loan service and real applications (not part of the product)
├── charts/understudy/          Helm chart
├── docker/                     Local Camunda 8.10 via Docker Compose, with the global listener configured
├── Dockerfile                  Container image of the Understudy service
└── docs/                       Documentation
```

## Documentation

| Document | What it covers |
|---|---|
| [01 Why Understudy](docs/01-why-understudy.md) | The problem, who it is for, what it is not |
| [02 Prior art](docs/02-prior-art.md) | Related work in the Camunda ecosystem and how Understudy differs |
| [03 Getting started](docs/03-getting-started.md) | Step-by-step setup on Windows, macOS and Linux, with troubleshooting |
| [04 Architecture](docs/04-architecture.md) | Components, data flow, sequence diagrams, data model, generated BPMN and DMN |
| [05 Configuration](docs/05-configuration.md) | Every setting, Camunda client, global listener, PostgreSQL |
| [06 API](docs/06-api.md) | REST endpoints with curl examples and error format |
| [07 Graduation and safety](docs/07-graduation-and-safety.md) | Readiness rules, evidence report, deployment, drift, kill switch, limitations |
| [08 Roadmap](docs/08-roadmap.md) | Planned next steps |
| [09 Operations](docs/09-operations.md) | Metrics, Prometheus scraping, alert rules |
| [10 Camunda 8 SaaS](docs/10-camunda-saas.md) | API client, client settings, global listener and authorizations on SaaS |
| [11 Performance](docs/11-performance.md) | Measured throughput, and a 75-minute run with outages on real Camunda |
| [12 Live issue desk](docs/12-live-issue-desk.md) | Real GitHub issues, Camunda's AI Agent connector, and the result of a first run |
| [13 Home loans](docs/13-home-loans.md) | A complete bank process on real lending decisions, and what happened |
| [14 Run a pilot](docs/14-pilot.md) | How to try Understudy on one of your own tasks |
| [15 Connect your Camunda](docs/15-connect-your-camunda.md) | The five steps of the setup video, as text to copy |
| [16 Security review](docs/16-security-review.md) | What an AI reviewer checked and found, and what was done about it |
| [Helm chart](charts/understudy/README.md) | Installing on Kubernetes next to the Camunda 8 Helm chart, all values |
| [Marketplace listing](docs/marketplace-listing.md) | Camunda Marketplace listing text (submission pending) |
| [Contributing](CONTRIBUTING.md) | Build, tests, code standards, pull requests |

## License

Apache License 2.0. See [LICENSE](LICENSE).

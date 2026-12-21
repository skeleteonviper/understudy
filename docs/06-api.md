# 6. REST API

Base URL: `http://localhost:8090` (see `UNDERSTUDY_PORT`). The endpoints are under `/api/tasks`, plus `/api/me` for the signed-in account. The dashboard uses exactly this API.

`{task}` is the task reference `processId:elementId`, for example `claim-triage:triage-claim`. A task of a tenant other than the default one adds its id: `processId:elementId:tenantId`. If an id contains characters that are special in URLs, percent-encode the whole reference.

Each state change is its own `POST` to a sub-resource, so every action a person takes is explicit and appears in the access log.

| Method | Path | Purpose | Success |
|---|---|---|---|
| GET | `/api/tasks` | Scorecards of all tasks | 200 |
| GET | `/api/tasks/{task}` | One task in depth | 200 |
| POST | `/api/tasks/{task}/challengers` | Train a new challenger version | 201 |
| GET | `/api/tasks/{task}/challenger.dmn` | Current challenger as DMN | 200 |
| POST | `/api/tasks/{task}/graduation` | Generate the graduation proposal and mark graduated | 201 |
| GET | `/api/tasks/{task}/graduation.zip` | Download the proposal | 200 |
| POST | `/api/tasks/{task}/graduation/deployment` | Deploy the proposal to the cluster | 201 |
| POST | `/api/tasks/{task}/demotion` | Kill switch | 200 |
| GET | `/api/me` | The signed-in account and its roles ([below](#get-apime)) | 200 |

Examples use bash. On Windows PowerShell, type `curl.exe` instead of `curl`, and put JSON bodies in a file (`-d "@body.json"`) to avoid quoting issues.

## Authentication

How people and clients sign in depends on `understudy.security.mode` (see [configuration](05-configuration.md#sign-in-and-roles-understudysecurity)):

| Mode | People (dashboard) | Scripts, CI, machine clients |
|---|---|---|
| `basic` (default) | The browser's HTTP Basic prompt | HTTP Basic credentials |
| `oidc` | Sign-in through your OpenID Connect provider (Keycloak, Entra ID, Okta...), kept in a session cookie | A bearer JWT from the same provider |

**Changes from a browser** are accepted only from Understudy's own pages. The browser says where a request comes from (`Sec-Fetch-Site`, or `Origin` where it does not send that, as over plain HTTP); the origin must be the host it asked. Behind a proxy, keep the `Host` header or set `X-Forwarded-Host`. Scripts and other clients send neither header and are not affected. HTTP Basic sends the password with every request, so use HTTPS for anything but your own machine.

### Roles

| Role | May |
|---|---|
| `VIEWER` | Read everything: every `GET` under `/api/**` and `/actuator/**` (scorecards, task details, DMN and proposal downloads), and open the dashboard |
| `OPERATOR` | Everything a viewer may, plus every other request under `/api/**` and `/actuator/**`: train a challenger, graduate, deploy and demote |

The rule follows the HTTP method, not a list of endpoints, so new endpoints are covered as they are added. In the endpoint table above, every `GET` needs `VIEWER` and every `POST` needs `OPERATOR`. The server checks every request; the dashboard only disables the actions a viewer may not take.

In mode `basic`, the user from `UNDERSTUDY_USER` / `UNDERSTUDY_PASSWORD` (default `understudy` / `understudy`; change them outside local trials) is an operator, and `understudy.security.users` adds further users with their roles. In mode `oidc`, roles come from a claim of the provider's tokens.

```bash
curl -u understudy:understudy http://localhost:8090/api/tasks
```

```bash
curl -H "Authorization: Bearer $TOKEN" http://localhost:8090/api/tasks
```

### GET /api/me

Who is signed in and which roles they hold, including implied ones (an operator is also a viewer). Any signed-in account may call it, also one without a role, so the dashboard can explain what is missing.

```bash
curl -u understudy:understudy http://localhost:8090/api/me
```

```json
{ "name": "understudy", "roles": ["VIEWER", "OPERATOR"] }
```

An account without a role gets `"roles": []` and `403` everywhere else.

### Responses and rules

- Without valid credentials the API answers `401 Unauthorized`: with `WWW-Authenticate: Basic` in mode `basic`, `WWW-Authenticate: Bearer` in mode `oidc`. In mode `oidc` the dashboard's pages redirect to the provider instead; `/api/**` and `/actuator/**` never redirect.
- A request the role does not allow is refused with `403 Forbidden` and a problem detail (see [error format](#error-format)):

  ```json
  {
    "type": "about:blank",
    "title": "Forbidden",
    "status": 403,
    "detail": "Your role does not allow this request: reading needs the VIEWER role, changes need the OPERATOR role.",
    "instance": "/api/tasks/claim-triage:triage-claim/graduation"
  }
  ```

- A `POST` that a browser marks as cross-site (`Sec-Fetch-Site` other than `same-origin` or `none`) is refused with `403 Forbidden`. Clients that are not browsers, such as curl or a CI job, send no such header and are not affected.
- Mode `basic` creates no session and sets no cookie; send credentials with every request.
- Mode `oidc`: a signed-in browser session must send the CSRF token with every `POST`. Understudy sets it in the `XSRF-TOKEN` cookie; send its value in the `X-XSRF-TOKEN` header (the dashboard does this). Requests with a bearer token need no CSRF token and create no session.
- Public without login: `/actuator/health` only. The metrics endpoints need `VIEWER` (see [operations](09-operations.md)). The dashboard needs a signed-in account, and its API calls reuse that sign-in.

Use HTTPS in front of Understudy (a reverse proxy or ingress) outside localhost: Basic auth sends the password with every request, and the session cookie and tokens of mode `oidc` must not travel in clear text either.
## GET /api/tasks

Scorecards of every configured task and every task ever observed. Configured tasks come first, then by decided volume.

```bash
curl -u understudy:understudy http://localhost:8090/api/tasks
```

Response `200` (example, one task, values shortened):

```json
[
  {
    "task": { "processId": "claim-triage", "elementId": "triage-claim" },
    "configured": true,
    "stage": "SHADOW",
    "volume": { "open": 0, "decided": 450, "canceled": 0, "medianHandlingSeconds": 2 },
    "challenger": {
      "version": 1,
      "status": "SHADOW",
      "statusReason": "trained on 62 decisions",
      "trainedOn": 62,
      "rules": 7,
      "features": ["claimAmount", "claimType", "customerTier", "priorClaims"],
      "backtest": { "trainSize": 50, "testSize": 12, "agreement": 0.92, "confidentCoverage": 0.58, "confidentAgreement": 1.0 },
      "createdAt": "2026-12-18T10:15:30.123456Z",
      "statusChangedAt": "2026-12-18T10:15:30.123456Z"
    },
    "live": {
      "scored": 150, "abstained": 0, "agreed": 141, "confident": 38, "confidentAgreed": 38,
      "agreement": 0.94, "confidentAgreement": 1.0, "coverage": 0.25
    },
    "recent": null,
    "routing": { "auto": 0, "human": 0, "automationRate": 0.0 },
    "readiness": { "ready": false, "blockers": ["needs 12 more confident shadow decisions (38 of 50)"] },
    "nextStep": "In shadow: needs 12 more confident shadow decisions (38 of 50)"
  }
]
```

| Field | Meaning |
|---|---|
| `stage` | `NOT_CONFIGURED`, `COLLECTING`, `SHADOW`, `READY`, `GRADUATED`, `DEMOTED` |
| `volume` | Task counts by status; median handling time (seconds) over the last 100 decisions |
| `challenger` | Current challenger, or `null` before the first one |
| `live` | Agreement over all scored predictions of the challenger (shadow and audit) |
| `recent` | Agreement over the drift window; only after the challenger has been graduated |
| `routing` | How graduated cases were routed; `automationRate` = auto / (auto + human) |
| `readiness` | What still blocks graduation; `null` without a challenger |
| `nextStep` | One line for people |

Agreement fields: `agreement` is over non-abstained predictions; `confidentAgreement` is over confident predictions; `coverage` is confident / scored, the achievable automation rate.

## GET /api/tasks/{task}

One task in depth: what a reviewer reads before approving a graduation.

```bash
curl -u understudy:understudy http://localhost:8090/api/tasks/claim-triage:triage-claim
```

Response `200`:

```json
{
  "scorecard": { "...": "as in GET /api/tasks" },
  "policy": {
    "processId": "claim-triage",
    "elementId": "triage-claim",
    "inputs": ["claimAmount", "claimType", "customerTier", "priorClaims", "policyAgeMonths"],
    "outcome": "triageDecision",
    "outcomes": ["triageDecision"]
  },
  "minTrainingDecisions": 60,
  "thresholds": {
    "minConfidence": 0.9, "agreementThreshold": 0.95, "minShadowDecisions": 50,
    "humanSampleRate": 0.05, "demotionThreshold": 0.9, "driftWindow": 30,
    "provenAgreement": 0.95, "minRuleDecisions": 20, "fourEyes": false, "processCheckInterval": "PT30S",
    "processCheckTimeout": "PT1H"
  },
  "rules": {
    "inputs": [ { "name": "claimAmount", "feelType": "number" }, { "name": "priorClaims", "feelType": "number" } ],
    "outputType": "string",
    "rules": [
      { "id": "R1", "tests": ["< 20000", "< 3"], "outcome": "\"STANDARD\"", "confidence": 0.93, "support": 40 }
    ]
  },
  "deciders": 4,
  "disagreements": [
    {
      "userTaskKey": 2251799813685321,
      "inputs": { "claimAmount": 812.5, "claimType": "glass" },
      "humanDecision": "\"STANDARD\"",
      "decidedBy": "bob",
      "predicted": "\"FAST_TRACK\"",
      "confidence": 0.95,
      "ruleId": "R4",
      "decidedAt": "2026-12-18T10:20:01.5Z"
    }
  ]
}
```

- `policy` is `null` for a task that is observed but not configured.
- `rules` are the challenger's rules exactly as they would be exported to DMN (`tests` in input order, `-` for "any"); `null` without a challenger.
- Outcomes and decisions are literals: strings keep their JSON quotes.
- `deciders`: how many different people made the decisions behind the confident evidence. A single one is worth a closer look.
- `disagreements`: the 20 most recent, newest first.

Errors: `404` if the task is neither configured nor ever observed; `400` if `{task}` is not a task reference.

## POST /api/tasks/{task}/challengers

Trains a new challenger version from the decisions recorded so far (the newest `max-training-decisions`), or since the policy's `learn-from` date. It starts in `SHADOW`. A previous non-graduated version is retired, and its shadow evidence does not carry over.

```bash
curl -u understudy:understudy -X POST http://localhost:8090/api/tasks/claim-triage:triage-claim/challengers
```

Response `201`: the challenger, in the same shape as `challenger` in the scorecard.

| Status | When |
|---|---|
| 404 | No policy is configured for the task |
| 409 | The current challenger is `GRADUATED` (demote first); fewer than `min-training-decisions` decisions; no decision has a complete, consistently typed set of inputs; another request trained the same task at the same moment |
| 429 | This replica is training another challenger |

## POST /api/tasks/{task}/process-confirmation

Ends a pause: the operator has checked the changed process, and the graduated decision still fits it ([when to confirm](07-graduation-and-safety.md#changing-the-process-after-graduation)). While a task is paused its `stage` is `PAUSED` and `challenger.pause` holds `processVersion` and `reason`.

```bash
curl -u understudy:understudy -X POST -H 'Content-Type: application/json' -d '{"processVersion": 7}' \
  http://localhost:8090/api/tasks/claim-triage:triage-claim/process-confirmation
```

Response `204`.

| Status | When |
|---|---|
| 404 | No challenger has been trained |
| 409 | The challenger is not paused; another version of the process or of the generated child process was deployed meanwhile; the process does not use the graduated decision; with `four-eyes`, you graduated the challenger yourself |

## GET /api/tasks/{task}/challenger.dmn

The current challenger as a DMN 1.3 decision table, for review in Camunda Modeler. It can be fetched at any stage.

```bash
curl -u understudy:understudy -OJ http://localhost:8090/api/tasks/claim-triage:triage-claim/challenger.dmn
```

Response `200`, `application/xml`, `Content-Disposition: attachment; filename="understudy_claim_triage__triage_claim-v1.dmn"`.

`404` if no challenger has been trained. The structure is described in [architecture](04-architecture.md#dmn-decision-table).

## POST /api/tasks/{task}/graduation

Checks readiness, reads the latest deployed version of the process from the cluster and generates the proposal: rewritten process, child process, DMN and `GRADUATION.md`. Then, in one transaction, marks the challenger `GRADUATED` and stores the proposal in the database, where every replica finds it. **Nothing is deployed.**

```bash
curl -u understudy:understudy -X POST http://localhost:8090/api/tasks/claim-triage:triage-claim/graduation
```

Response `201`:

```json
{
  "task": { "processId": "claim-triage", "elementId": "triage-claim" },
  "challengerVersion": 1,
  "processFile": "claim-triage.bpmn",
  "childProcessFile": "understudy_process_claim_triage__triage_claim.bpmn",
  "decisionFile": "understudy_claim_triage__triage_claim.dmn",
  "reportFile": "GRADUATION.md",
  "decisionId": "understudy_claim_triage__triage_claim",
  "childProcessId": "understudy_process_claim_triage__triage_claim",
  "deploymentHint": "Deploy understudy_claim_triage__triage_claim.dmn, understudy_process_claim_triage__triage_claim.bpmn and claim-triage.bpmn together in one deployment: ..."
}
```

A `DEMOTED` challenger that meets the thresholds again can be graduated again with the same call.

| Status | When |
|---|---|
| 404 | No policy; no challenger; the process is not deployed; the element id is not in the model |
| 409 | Not ready (the `reasons` list the blockers); the challenger is not `SHADOW` or `DEMOTED`; the element cannot be graduated (not a user task, job worker-based user task, embedded form, not in this process); the process is deployed to several tenants; the status changed meanwhile; with `four-eyes`, you demoted the challenger yourself |
| 502 | The cluster could not be reached or rejected the call |

## GET /api/tasks/{task}/graduation.zip

The current challenger's proposal as a zip with one folder `<slug>-v<version>/` containing the four files.

```bash
curl -u understudy:understudy -OJ http://localhost:8090/api/tasks/claim-triage:triage-claim/graduation.zip
```

Response `200`, `application/zip`, file name `understudy-<slug>-v<version>.zip`.

| Status | When |
|---|---|
| 404 | No challenger, or no proposal was stored for the current version |

## GET /api/tasks/{task}/evidence.zip

Everything an auditor needs about one challenger, as one archive: a `README.md` explaining each file, `GRADUATION.md` (once graduated), the DMN decision, the backtest, every prediction with the person's decision, every disagreement, the routing audit trail, every status change with its reason and who made it, and earlier proposals of the version if there were any. Lists are JSON Lines. Inputs are only the allow-listed ones.

`?version=2` selects a version, retired or not; without it the current challenger is used.

```bash
curl -u understudy:understudy -OJ http://localhost:8090/api/tasks/claim-triage:triage-claim/evidence.zip
```

Response `200`, `application/zip`, file name `understudy-evidence-<slug>-v<version>.zip`.

| Status | When |
|---|---|
| 404 | No challenger, or no such version |
| 409 | The pack is larger than 1 GB |
| 429 | Two packs are being prepared or downloaded from this replica already |

The pack names the people who decided (`decidedBy`), so treat it as personal data. Challengers trained before v0.2 have no status history before their next status change.

## POST /api/tasks/{task}/graduation/pull-request

Opens the stored proposal as a pull request in the repository set with `understudy.git`. Response `201`: `{"url": "..."}`. `404` without a challenger or proposal; `409` when no repository is configured or GitHub refuses a step, for example because this version's branch already exists.

## POST /api/tasks/{task}/graduation/deployment

Deploys the DMN decision, the child process and the rewritten process **in one deployment**, from the stored proposal of the current graduated challenger. Use it after reviewing the proposal, or deploy the same three files with your own pipeline instead.

```bash
curl -u understudy:understudy -X POST http://localhost:8090/api/tasks/claim-triage:triage-claim/graduation/deployment
```

Response `201`:

```json
{
  "deploymentKey": 2251799813690001,
  "resources": [
    { "type": "decision", "id": "understudy_claim_triage__triage_claim", "version": 1, "key": 2251799813690002 },
    { "type": "process", "id": "understudy_process_claim_triage__triage_claim", "version": 1, "key": 2251799813690003 },
    { "type": "process", "id": "claim-triage", "version": 2, "key": 2251799813690004 }
  ]
}
```

| Status | When |
|---|---|
| 404 | No challenger, or no proposal was stored for it |
| 409 | The challenger is not `GRADUATED`; files of the proposal are missing (the `reasons` name them) |
| 502 | The cluster could not be reached or rejected the deployment |

## POST /api/tasks/{task}/demotion

The kill switch. From the next case on, the route worker sends every case of this task to a person. Nothing is redeployed. The challenger keeps predicting in shadow mode.

Body: `{"reason": "..."}`. `reason` is required, not blank, at most 500 characters. It is stored as the challenger's status reason.

```bash
curl -u understudy:understudy -X POST \
  -H "Content-Type: application/json" \
  -d '{"reason":"Policy for young contracts changed on 1 Dec"}' \
  http://localhost:8090/api/tasks/claim-triage:triage-claim/demotion
```

Response `200`: the challenger with `"status": "DEMOTED"` and your reason.

| Status | When |
|---|---|
| 400 | Missing or invalid body |
| 404 | No challenger |
| 409 | The challenger is not `GRADUATED` |

## POST /api/tasks/{task}/disagreements/{userTaskKey}/review

A second person's judgement on a case where the challenger and the person disagreed. Final, and stored with the reviewer's name.

Body: `{"right": "PERSON" | "CHALLENGER", "note": "..."}`. Both are required; `note` has at most 500 characters.

Response `204`.

| Status | When |
|---|---|
| 400 | Missing or invalid body |
| 404 | No challenger, or the current challenger has no disagreement on this user task |
| 409 | Already reviewed, or the reviewer took the decision in question; with `four-eyes`, also when nobody knows who took it |

## Error format

Every error is an [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem detail (`application/problem+json`). Messages are written for people. No stack traces or cluster internals are returned; those go to Understudy's log.

```json
{
  "type": "about:blank",
  "title": "Not possible right now",
  "status": 409,
  "detail": "Challenger v1 of claim-triage:triage-claim is not ready to graduate",
  "instance": "/api/tasks/claim-triage:triage-claim/graduation",
  "reasons": [
    "needs 12 more confident shadow decisions (38 of 50)"
  ]
}
```

| Status | `title` | Extra properties |
|---|---|---|
| 400 | `Bad request` (for example a malformed task reference), `Invalid request` (a body that fails validation; `detail` names each invalid field), or Spring's default `Bad Request` (a missing or unreadable body) | |
| 403 | `Forbidden`: the role does not allow the request, the CSRF token is missing or invalid (mode `oidc`), or a browser sent a cross-site change. `detail` says which | |
| 404 | `Not found` | |
| 409 | `Not possible right now` | `reasons`: list of strings (may be empty) |
| 429 | `Busy`: too many exports or trainings at once, or too many wrong passwords. Try again after `Retry-After` seconds | |
| 500 | `Unexpected error` | |
| 502 | `Camunda cluster error` | `camundaStatus`: the cluster's HTTP status, when there was one |

Possible readiness `reasons`:

- `challenger is GRADUATED; only SHADOW or DEMOTED challengers can graduate`
- `needs N more confident shadow decisions (X of M)`
- `confident agreement 93.1% is below the 95.0% threshold`

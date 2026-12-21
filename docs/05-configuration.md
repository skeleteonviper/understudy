# 5. Configuration

Understudy is a Spring Boot application. Its defaults are in `understudy-app/src/main/resources/application.yaml`. Every `understudy.*` setting is bound to `UnderstudyProperties` (sign-in settings to `UnderstudySecurityProperties`) and validated at startup: an invalid value stops the service with a message that names the property.

## How to change settings

Use any Spring Boot configuration source. The common ones:

| Method | Example |
|---|---|
| Command line | `java -jar understudy-app-0.5.0-SNAPSHOT.jar --understudy.graduation.min-confidence=0.95` |
| Environment variable | `UNDERSTUDY_GRADUATION_MINCONFIDENCE=0.95` |
| Extra YAML file | `java -jar understudy-app-0.5.0-SNAPSHOT.jar --spring.config.additional-location=file:./understudy.yaml` |

Environment variable names follow Spring Boot's relaxed binding: upper case, `.` becomes `_`, and `-` is removed. For example `understudy.learning.max-depth` becomes `UNDERSTUDY_LEARNING_MAXDEPTH`.

For the task list, prefer an extra YAML file. A list defined in a higher-priority source replaces the whole list from `application.yaml`; it is not merged.

## Tasks (`understudy.tasks`)

Each entry opts one user task into learning. Understudy reads and stores only the variables listed here.

| Property | Required | Meaning |
|---|---|---|
| `process-id` | yes | BPMN process id of the process that contains the user task |
| `element-id` | yes | Element id of the user task |
| `inputs` | yes, at least one | Variables the person sees when deciding (the features) |
| `outcome` | this or `outcomes` | Variable the person's decision is written to (the label). Must hold a string, number or boolean |
| `outcomes` | this or `outcome` | The variables, when the decision is written to several, for example `[decision, riskTier]`. See [several variables](#decisions-of-several-variables) |
| `people-only` | no | Decisions only a person may take, for example `[REJECT]` or `[false]`. Never automated, however certain. With several outcome variables, a decision is reserved when any of them has such a value. YAML reads an unquoted `NO`, `YES`, `ON` or `OFF` as true or false; such a word is reserved all the same, but quote it (`["NO"]`) to be clear. The log warns about a decision nobody has made yet, which is often a spelling mistake |
| `limits` | no | Bounds for numeric inputs, for example `claimAmount: {min: 0, max: 5000}`. A case outside them always goes to a person |
| `readings` | no | Inputs a language model reads from free text. See [free text](#free-text-understudyreader) |
| `when-missing` | no | What a missing input counts as, for example `priorClaims: 0`. Without it, a case with a missing input always goes to a person |
| `learn-from` | no | Learn only from tasks created at or after this time, for example `2026-12-20T00:00:00Z`. Set it when the rules or the process changed, so that older decisions no longer teach the wrong thing; then train a new challenger. A challenger trained with another date stops deciding at once |
| `tenant-id` | no | Camunda tenant of the process, default `<default>`. The same process in two tenants needs two policies and never shares evidence. The tenant must be listed in `understudy.workers.tenant-ids` |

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

### Decisions of several variables

```yaml
      outcomes: [decision, riskTier]
      people-only: [REJECT]
```

The variables are learned, checked and automated together, as one decision:

- The challenger agrees with a person only when **every** variable is the same. One different value counts as a disagreement.
- The first variable is the main one and must be set. The others may be unset, for example no tier after a rejection. Understudy then sets them to `null`.
- Name only variables with a limited set of values, such as a tier or a reason code. A free amount or a comment makes nearly every decision unique, so nothing would ever be proven. Leave such variables out only if the process works without them: an automated case does not set them.
- Names must be plain (letters, digits, `_`). Lists and objects are not accepted as values.
- After changing the variables, train a new challenger. A challenger trained for other variables stops deciding at once.

Tips:

- Only list inputs that are on the person's form or otherwise visible to them, and that are scalar (string, number, boolean). Lists and objects are ignored.
- Leave out personal data. Understudy does not need names or ids to learn a decision.
- Tasks without a policy are still counted (volume, handling time) so the dashboard can show which tasks are worth configuring. No variables are read for them.
- Changing a task's `inputs`, `limits` or `when-missing` stops its trained challenger at once: people decide until you train a new one. Otherwise a limit you tightened would be ignored, because it is part of the learned rules.

## Learning (`understudy.learning`)

| Property | Default | Allowed | Meaning |
|---|---|---|---|
| `max-depth` | `5` | at least 1 | Deepest decision path. Keeps rules readable. |
| `min-samples-leaf` | `5` | at least 1 | Smallest group of past decisions a rule may be based on. |
| `min-training-decisions` | `60` | at least 10 | Decisions needed before a challenger can be trained. |
| `max-training-decisions` | `50000` | at least 1000 | A challenger learns from this many of the newest decisions, so a large task still fits in memory. |
| `holdout-fraction` | `0.2` | 0.05 to 0.5 | Newest share of decisions held back to backtest a challenger. |
| `auto-train-interval` | `PT30S` | ISO-8601 duration | How often tasks without a challenger are checked for automatic first training. |

Limits that need no setting: each replica trains one challenger at a time (another request gets `429`); a task with more than 200 different decisions cannot be learned; a text input whose different values are longer than 100,000 characters together, such as a customer number written as text, is ignored because it is no category.

## Retention

`understudy.retention` (`UNDERSTUDY_RETENTION`), for example `P365D`, is off by default. Set it to forget the inputs and the person of tasks closed longer ago than that, at least one day. It runs once an hour.

- The rows stay with their decision and times, so volumes and handling times do not change.
- Decisions that a challenger which is not retired was checked against keep everything, however old: its evidence must stay complete. They are blanked once it is replaced.
- Blanked decisions can no longer be learned from, and evidence packs of replaced challengers show `null` for them. Download a pack first if you must keep it.
- Names of people who reviewed, graduated, deployed or demoted stay: they are the audit trail.

## Free text (`understudy.reader`)

Some decisions depend on text: an email, a damage description. A policy can list questions about such a variable, and a language model answers them. The answers become ordinary inputs of the challenger. **The model only reads; it never decides.** The decision stays in DMN rules people can check.

```yaml
understudy:
  reader:
    url: http://localhost:11434/v1     # any OpenAI-compatible API: Ollama, vLLM, OpenAI, Azure OpenAI, a gateway
    model: qwen3
    api-key: ${UNDERSTUDY_READER_API_KEY:}
  tasks:
    - process-id: claim-triage
      element-id: triage-claim
      inputs: [claimAmount]
      outcome: triageDecision
      readings:
        injury:
          from: description
          question: Does the customer report that a person was injured?
          answers: ["YES", "NO"]       # quote YES and NO, YAML reads them as booleans otherwise
```

| Property | Default | Meaning |
|---|---|---|
| `url`, `model` | | Required when any task has `readings` |
| `api-key` | none | Sent as a bearer token |
| `reasoning-effort` | none | Sent as `reasoning_effort` when set. `none` switches off the thinking of models that think before they answer, which makes short questions many times faster |
| `timeout` | `PT30S` | Longest wait for one answer |
| `max-text-length` | `20000` | Longer texts are not read; a person decides |
| `parallel` | `4` | Texts each replica reads at once |
| `interval` | `PT2S` | How often waiting texts are looked for |

In a small trial on 19 December 2026, Claude Sonnet answered both questions about each of 10 short claim messages correctly, one of them in German and one with instructions hidden in it. That shows the approach works, not how accurate it is on your texts: shadow mode measures that.

The text is sent to the configured model, so choose one that may see it. Understudy deletes its own copy as soon as the text is read and keeps only the answers. How failures and manipulated texts are handled is explained in [graduation and safety](07-graduation-and-safety.md#free-text-read-by-a-language-model).

## Proposals as pull requests (`understudy.git`)

For teams that deploy process models from a GitHub repository. **Open pull request** on the dashboard commits the proposal to a new branch and opens it for review; nothing is deployed from Understudy.

| Property | Default | Meaning |
|---|---|---|
| `repository` | none | `owner/name`; empty turns the feature off |
| `token` | none | Needs write access to contents and pull requests of this repository only |
| `base-branch` | `main` | Branch the pull request targets |
| `directory` | root | Where the files go |
| `api-url` | `https://api.github.com` | `https://<host>/api/v3` for GitHub Enterprise Server |

The three model files must still be deployed together in one deployment.

## Graduation and drift (`understudy.graduation`)

| Property | Default | Allowed | Meaning |
|---|---|---|---|
| `min-confidence` | `0.9` | 0.5 to 1.0 | A prediction at or above this is "confident": only these would be automated. Also applied by the route worker at run time. |
| `agreement-threshold` | `0.95` | 0.5 to 1.0 | Confident shadow predictions must agree with people at least this often to graduate. |
| `min-shadow-decisions` | `50` | at least 10 | Confident shadow predictions, checked against people, needed before graduation. |
| `human-sample-rate` | `0.05` | 0.0 to 1.0 | Share of confident cases still sent to people after graduation (the audit sample). |
| `demotion-threshold` | `0.9` | 0.5 to 1.0 | A graduated task is demoted when agreement over the drift window falls below this. |
| `drift-window` | `30` | at least 10 | Number of most recent audited confident decisions the drift check looks at. |
| `proven-agreement` | `0.95` | 0.5 to below 1.0 | Agreement that must be proven with 95% certainty, not just measured, to graduate. 0.95 needs at least 59 checked decisions, 0.99 at least 299. |
| `min-rule-decisions` | `20` | at least 1 | Checked confident decisions each single rule needs before it may decide on its own. |
| `process-check-interval` | `PT30S` | | How often Understudy checks whether another version of a graduated process was deployed ([changing the process](07-graduation-and-safety.md#changing-the-process-after-graduation)). |
| `process-check-timeout` | `PT1H` | | How long that check may keep failing before graduated tasks are paused. |
| `four-eyes` | `false` | | Whether [steps that start automation](07-graduation-and-safety.md#two-people) need two people. |

How these are used is explained in [graduation and safety](07-graduation-and-safety.md). Setting `human-sample-rate` to `0` turns off auditing, and with it drift detection; it is allowed but not recommended.

## Workers (`understudy.workers`)

| Property | Default | Meaning |
|---|---|---|
| `capture-job-type` | `understudy-capture` | Job type of the cluster's global user task listener. Must match the listener's `type`. |
| `route-job-type` | `understudy-route` | Job type written into the route step of generated BPMN. Changing it does not update processes already graduated. |
| `read-job-type` | `understudy-read` | Job type of the read step in generated processes of tasks with `readings` |
| `tenant-ids` | `<default>` | Tenants to observe. Assign Understudy's client to each of them in Camunda |
| `stream-jobs` | `true` | Camunda pushes jobs over gRPC as soon as they exist. Polling goes on beside it, so a cluster without gRPC works too, only slower |
| `job-timeout` | `PT30S` | How long Camunda waits before it hands out a job again whose answer got lost, for example on a broken connection. The person's task stands still that long |

`camunda.client.execution-threads` (`UNDERSTUDY_WORKER_THREADS`, default `8`) is how many jobs one replica handles at once. A user task waits for its job, so too few threads slow people down in a busy hour. Keep it above `understudy.reader.parallel` and near the size of the database pool.

## Service settings

| Property | Environment variable | Default | Meaning |
|---|---|---|---|
| `server.port` | `UNDERSTUDY_PORT` | `8090` | HTTP port of the API and dashboard |
| `spring.security.user.name` | `UNDERSTUDY_USER` | `understudy` | The operator in sign-in mode `basic` ([roles](#sign-in-and-roles-understudysecurity)) |
| `spring.security.user.password` | `UNDERSTUDY_PASSWORD` | `understudy` | Its password. **Change it** for anything beyond a local trial: with the default one [only this machine](#the-default-password) can reach Understudy. |
| `server.address` | `SERVER_ADDRESS` | all addresses | Address the server listens on |
| `spring.datasource.url` | `UNDERSTUDY_DB_URL` | `jdbc:postgresql://localhost:5432/understudy` | JDBC URL |
| `spring.datasource.username` | `UNDERSTUDY_DB_USER` | `understudy` | Database user |
| `spring.datasource.password` | `UNDERSTUDY_DB_PASSWORD` | `understudy` | Its password. **Change it** for anything beyond a local trial. |

Actuator exposes `health`, `info`, `metrics` and `prometheus` over HTTP. `/actuator/health` is public; the others need the `VIEWER` role ([monitoring](#monitoring-endpoints)). The metrics are listed in [operations](09-operations.md).

### The default password

Everybody can read the default password in this documentation. As long as it is in use:

- without `server.address`, Understudy listens on `127.0.0.1` only and logs a warning;
- with a `server.address` that other machines can reach, or a separate management port that they can, it does not start.

`understudy.security.allow-default-password=true` (`UNDERSTUDY_ALLOW_DEFAULT_PASSWORD`) lifts this where something else keeps others out. The Docker Compose file sets it, because it opens Understudy's port to your machine only. To run the image yourself, set `UNDERSTUDY_PASSWORD`; otherwise the published port reaches nothing.

## Sign-in and roles (`understudy.security`)

Understudy has two roles. `VIEWER` reads everything (the dashboard, every `GET` under `/api/**` and `/actuator/**`). `OPERATOR` may also change state: train challengers, graduate, deploy and demote. An operator is always a viewer too. Which request needs which role is listed in [API](06-api.md#authentication).

| Property | Environment variable | Default | Meaning |
|---|---|---|---|
| `understudy.security.mode` | `UNDERSTUDY_SECURITY_MODE` | `basic` | `basic`: HTTP Basic users configured here, no session, no cookie. `oidc`: people sign in through an OpenID Connect provider, machine clients send bearer JWTs. Any other value stops startup. |

### Mode `basic`: users

The default mode needs no configuration: the user from `spring.security.user` (`UNDERSTUDY_USER` / `UNDERSTUDY_PASSWORD`, see [service settings](#service-settings)) is an `OPERATOR`. Add more users, for example read-only colleagues or a monitoring account, under `understudy.security.users`:

| Property | Required | Meaning |
|---|---|---|
| `name` | yes | User name. Must differ from `spring.security.user.name` and from the other users. |
| `password` | yes | The password with its encoding id in front: `{bcrypt}$2a$...` (recommended) or `{noop}plain-text` (local trials only). A password without an encoding id stops startup; the message names the user, never the password. |
| `roles` | yes, at least one | `VIEWER`, `OPERATOR` |

```yaml
understudy:
  security:
    users:
      - name: alice
        password: "{bcrypt}$2y$12$...the hash of alice's password..."
        roles: [OPERATOR]
      - name: monitoring
        password: "{bcrypt}$2y$12$...the hash of the monitoring password..."
        roles: [VIEWER]
```

Quote the password in YAML: a value starting with `{` would otherwise be read as a map. Create a bcrypt hash with Apache's `htpasswd` (on Docker: `docker run --rm httpd:2.4-alpine htpasswd ...`) and drop the leading `:` of its output:

```bash
htpasswd -nbBC 12 "" 'choose-a-long-password'
```

After 10 wrong passwords in a row for a user from one address, that login is refused with `429` for a minute, also with the right password. Each replica counts for itself, in memory. Behind a proxy, set `server.forward-headers-strategy: framework` so that Understudy sees each client's own address, and have the proxy overwrite the `X-Forwarded-*` headers clients send. This only slows guessing down; use mode `oidc` where that matters.

As for tasks, a list from a higher-priority source replaces the whole list, so keep all users in one place. With environment variables, number them: `UNDERSTUDY_SECURITY_USERS_0_NAME`, `UNDERSTUDY_SECURITY_USERS_0_PASSWORD`, `UNDERSTUDY_SECURITY_USERS_0_ROLES`, then `_1_`, and so on.

### Mode `oidc`: enterprise sign-in

Set `understudy.security.mode: oidc`. Understudy then uses two standard Spring Boot features, configured with their usual `spring.security.oauth2.*` properties:

- **Dashboard:** opening it redirects people to the provider's login page (OpenID Connect authorization code flow with PKCE). Their sign-in is kept in a session cookie; changes are protected by a CSRF token (`XSRF-TOKEN` cookie, echoed by the dashboard in the `X-XSRF-TOKEN` header). Configure one client registration under `spring.security.oauth2.client`.
- **API clients** (CI jobs, scripts, monitoring) send `Authorization: Bearer <JWT>` from the same provider, typically obtained with the client credentials flow. These requests stay stateless and need no CSRF token. Configure `spring.security.oauth2.resourceserver.jwt`.

`spring.security.user` and `understudy.security.users` are not used in this mode. Roles come from a claim of the tokens: the ID token and user info for people, the access token for API clients.

| Property (`understudy.security.oidc.*`) | Default | Meaning |
|---|---|---|
| `roles-claim` | `roles` | Claim listing the account's roles or groups. A list, or a string of space-separated values. A nested claim is written as a path, for example `realm_access.roles`; a claim whose name contains dots (such as `https://example.com/roles`) is matched by its full name first. |
| `viewer-values` | `understudy-viewer` | Claim values that grant `VIEWER` (comma-separated or a YAML list) |
| `operator-values` | `understudy-operator` | Claim values that grant `OPERATOR` |
| `user-name-claim` | `preferred_username` | Claim shown as the user's name in the dashboard and `/api/me`. Tokens without it show `sub`. |
| `session-max-age` | `PT8H` | How long after signing in to the dashboard a person must sign in again, however active they are. A role taken away at the provider stops working then at the latest. |

An account whose claim has none of these values can sign in but gets no role: the dashboard tells it so, and every other request is refused with `403`.

#### Worked example: Keycloak

Assume Keycloak at `https://login.example.com`, realm `camunda`, and Understudy at `https://understudy.example.com`. In the Keycloak admin console:

1. **Roles.** Realm roles → create `understudy-viewer` and `understudy-operator`. Assign them to users or, better, to groups.
2. **A client scope that carries them.** Client scopes → Create client scope `understudy`, type *Default*, protocol OpenID Connect. In its Mappers tab add:
   - *By configuration → User Realm Role*: name `understudy roles`, Multivalued on, Token Claim Name `roles`, Add to ID token, Add to access token and Add to userinfo on.
   - *By configuration → Audience*: name `understudy audience`, Included Client Audience `understudy`, Add to access token on.
3. **The dashboard's client.** Clients → Create client `understudy`: OpenID Connect, Client authentication on, Standard flow on, Valid redirect URIs `https://understudy.example.com/login/oauth2/code/keycloak`. In its Client scopes tab, add the `understudy` scope as *Default*. Copy the client secret from the Credentials tab.
4. **A client for CI (optional).** Clients → Create client `understudy-ci`: Client authentication on, Standard flow off, Service accounts roles on. Add the `understudy` scope as *Default*, and in Service accounts roles assign `understudy-operator` (or `understudy-viewer` for read-only monitoring).

Understudy's configuration, for example in an extra YAML file:

```yaml
understudy:
  security:
    mode: oidc
    oidc:
      roles-claim: roles
      viewer-values: [understudy-viewer]
      operator-values: [understudy-operator]

spring:
  security:
    oauth2:
      client:
        registration:
          keycloak:                    # the registration id; part of the redirect URI
            client-id: understudy
            client-secret: ${UNDERSTUDY_OIDC_CLIENT_SECRET}
            authorization-grant-type: authorization_code
            redirect-uri: "{baseUrl}/login/oauth2/code/{registrationId}"
            scope: openid, profile
        provider:
          keycloak:
            issuer-uri: https://login.example.com/realms/camunda
      resourceserver:
        jwt:
          issuer-uri: https://login.example.com/realms/camunda
          audiences: understudy        # refuse tokens issued for other clients of the realm

server:
  forward-headers-strategy: framework  # behind a TLS-terminating proxy: https redirect URIs, secure cookies
```

A CI job then calls the API with a token of `understudy-ci`:

```bash
TOKEN=$(curl -s -d grant_type=client_credentials -d client_id=understudy-ci -d "client_secret=$CI_SECRET" \
  https://login.example.com/realms/camunda/protocol/openid-connect/token | jq -r .access_token)
curl -H "Authorization: Bearer $TOKEN" https://understudy.example.com/api/tasks
```

Using Keycloak's built-in realm roles claim instead of a mapper also works: set `roles-claim: realm_access.roles`. Keycloak puts that claim in access tokens only, so turn on *Add to ID token* for the *realm roles* mapper of the `roles` client scope as well, or people signing in to the dashboard get no role.

#### Microsoft Entra ID

- Register an application with a *Web* redirect URI `https://understudy.example.com/login/oauth2/code/entra` and a client secret.
- Under *App roles*, create two roles with the values `Understudy.Viewer` and `Understudy.Operator`, allowed for *Users/Groups* and *Applications*. Assign people or groups in *Enterprise applications → Users and groups*; grant a CI application the role as an application permission (*API permissions*, then admin consent). Entra puts assigned app roles in the `roles` claim of the ID token and of the CI application's access token. Prefer app roles to the `groups` claim, which contains object ids and is left out for accounts in many groups.
- Under *Expose an API*, set the Application ID URI (for example `api://<client-id>`). In the *Manifest*, set the access token version to 2 (`api.requestedAccessTokenVersion`, or `accessTokenAcceptedVersion` in the older manifest format), so access tokens carry the v2.0 issuer and the client id as audience.

```yaml
understudy:
  security:
    mode: oidc
    oidc:
      viewer-values: [Understudy.Viewer]
      operator-values: [Understudy.Operator]
spring:
  security:
    oauth2:
      client:
        registration:
          entra:
            client-id: <client-id>
            client-secret: ${UNDERSTUDY_OIDC_CLIENT_SECRET}
            authorization-grant-type: authorization_code
            redirect-uri: "{baseUrl}/login/oauth2/code/{registrationId}"
            scope: openid, profile
        provider:
          entra:
            issuer-uri: https://login.microsoftonline.com/<tenant-id>/v2.0
      resourceserver:
        jwt:
          issuer-uri: https://login.microsoftonline.com/<tenant-id>/v2.0
          audiences: <client-id>
```

CI requests a token with `scope=api://<client-id>/.default`. Okta and other providers work the same way; Okta usually delivers group names in a `groups` claim (`roles-claim: groups`).

#### Operating notes

- The provider must be reachable when Understudy starts: Spring Boot reads its configuration from `issuer-uri`.
- Always set `audiences`. Without it, any valid token from the same issuer is accepted, also one issued for another application. Understudy then logs a warning at startup.
- Sessions are kept in memory by each replica and end after `server.servlet.session.timeout` (default 30 minutes) of inactivity, after `session-max-age`, or when the browser closes; the dashboard then signs in again through the provider. With several replicas behind a load balancer, enable sticky sessions. API clients with bearer tokens are not affected.
- **Sign out** on the dashboard ends the session in Understudy and, if the provider supports it (`end_session_endpoint`), at the provider.

### Monitoring endpoints

Every Actuator endpoint except `/actuator/health` needs `VIEWER`. Give a metrics scraper its own read-only account instead of a person's or an operator's: in mode `basic` a user with `roles: [VIEWER]` (the scraper sends HTTP Basic credentials), in mode `oidc` a client credentials client holding only the viewer value (the scraper's OAuth 2 support fetches the token).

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

For Camunda 8 SaaS, the starter supports `camunda.client.mode: saas` with `camunda.client.auth.client-id`, `camunda.client.auth.client-secret`, `camunda.client.cloud.cluster-id` and `camunda.client.cloud.region`. Because Understudy's `application.yaml` sets the REST and gRPC addresses and the auth method explicitly, also set `CAMUNDA_REST_ADDRESS`, `CAMUNDA_GRPC_ADDRESS` and `CAMUNDA_AUTH_METHOD=oidc`. The full setup, including the global listener and authorizations, is in [Camunda 8 SaaS](10-camunda-saas.md).

See the [Camunda Spring Boot starter configuration](https://docs.camunda.io/docs/apis-tools/camunda-spring-boot-starter/configuration/) for all client settings.

### Permissions on a secured cluster

Give Understudy an account of its own. When authorizations are enabled, it needs only these, tested on a Self-Managed 8.10.13 cluster:

| Resource type | Permissions | For |
|---|---|---|
| `PROCESS_DEFINITION` | `UPDATE_PROCESS_INSTANCE`, `READ_PROCESS_DEFINITION` | Observing tasks, graduating and routing |
| `RESOURCE` (`*`) | `CREATE` | Deploying graduations through Understudy; leave it out if your own pipeline deploys them |

Grant them in the cluster's Admin application, for the observed processes or for `*` ([which to choose](10-camunda-saas.md#3-grant-authorizations)). For a cluster with Basic authentication, set `CAMUNDA_AUTH_METHOD=basic`, `CAMUNDA_CLIENT_AUTH_USERNAME` and `CAMUNDA_CLIENT_AUTH_PASSWORD`.

## Global user task listener

Understudy observes tasks through one global user task listener on the cluster. It must:

| Field | Value | Why |
|---|---|---|
| `type` | `understudy-capture` | Must equal `understudy.workers.capture-job-type` |
| event types | `creating`, `completing`, `canceling` | What the person sees, what they decide, and tasks that end without a decision |
| after non-global | `true` | Runs after listeners defined in the model, so Understudy records final values. Give other global listeners that may refuse a completion a turn before it too: a completion refused after Understudy saw it is recorded as a decision |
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

- **Admin UI:** open the cluster's Admin, page **Global user task listeners**, and create a listener with the values in the table above.
- **Orchestration Cluster API:** `POST /v2/global-task-listeners` creates a listener. The body carries the same values (id, type, event types, `afterNonGlobal`, priority, retries); check the field names in the [API reference](https://docs.camunda.io/docs/apis-tools/orchestration-cluster-api-rest/specifications/create-global-task-listener/). With authorizations enabled, the caller needs `CREATE_TASK_LISTENER` on the `GLOBAL_LISTENER` resource type.

See Camunda's [global user task listener configuration](https://docs.camunda.io/docs/components/concepts/global-user-task-listeners/configuration/).

Important: as soon as the listener exists, every new user task in the cluster waits in CREATING until Understudy completes its listener job. Start Understudy before or right after adding the listener, and run it highly available in production.

## PostgreSQL

Understudy stores everything in PostgreSQL 14 or newer. Flyway creates the schema on first start. The defaults match the local Docker Compose file; set your own for anything else.

| Variable | Default |
|---|---|
| `UNDERSTUDY_DB_URL` | `jdbc:postgresql://localhost:5432/understudy` |
| `UNDERSTUDY_DB_USER` | `understudy` |
| `UNDERSTUDY_DB_PASSWORD` | `understudy` |

Windows (PowerShell):

```powershell
$env:UNDERSTUDY_DB_URL = "jdbc:postgresql://db.example.com:5432/understudy"
$env:UNDERSTUDY_DB_PASSWORD = "..."
java -jar understudy-app/target/understudy-app-0.5.0-SNAPSHOT.jar
```

macOS / Linux:

```bash
UNDERSTUDY_DB_URL=jdbc:postgresql://db.example.com:5432/understudy \
UNDERSTUDY_DB_PASSWORD=... \
  java -jar understudy-app/target/understudy-app-0.5.0-SNAPSHOT.jar
```

All replicas share the one database, which holds all of Understudy's state, graduation proposals included. Understudy writes no files of its own. See [scaling](04-architecture.md#scaling-and-production).

### Making the audit trail append-only

Understudy only ever adds to its audit tables. By default its database user owns them, so somebody with that user's password could still change them. To rule that out, let another user own the schema and run the migrations, and give the running service only what it needs:

```sql
-- as the owner, after the first start
GRANT USAGE ON SCHEMA public TO understudy;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO understudy;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA public TO understudy;
REVOKE UPDATE, DELETE ON routing, challenger_status_change, graduation_file FROM understudy;
```

Set `SPRING_FLYWAY_USER` and `SPRING_FLYWAY_PASSWORD` to the owner, and `UNDERSTUDY_DB_USER` to the other user. Repeat the grants after an upgrade that adds tables. `prediction` and `observation` cannot be append-only, because decisions and reviews are written into existing rows.

**Quick trial without PostgreSQL.** `SPRING_PROFILES_ACTIVE=h2` stores the data in an H2 file under `./data` instead. It is for one instance on your own machine only: H2 can lose the most recent changes when the process is killed.

**Upgrading from 0.2.** The default database used to be that H2 file. To keep using it for a trial, add the `h2` profile. The former `postgres` profile is no longer needed; leaving it set does no harm.

## Docker Compose variables

Variables read by `docker/docker-compose.yaml`. All ports are open to this machine only, because the Camunda API in it needs no sign-in:

| Variable | Default | Meaning |
|---|---|---|
| `CAMUNDA_VERSION` | `8.10.13` | `camunda/camunda` image tag |
| `CAMUNDA_REST_PORT` | `8080` | Host port for web apps and REST API |
| `CAMUNDA_GRPC_PORT` | `26500` | Host port for gRPC |
| `CAMUNDA_MANAGEMENT_PORT` | `9600` | Host port for health and metrics |
| `UNDERSTUDY_DB_PORT` | `5432` | Host port for PostgreSQL |
| `UNDERSTUDY_DB_PASSWORD` | `understudy` | PostgreSQL password, also passed to the Understudy container |
| `UNDERSTUDY_HOST_PORT` | `8090` | Host port for Understudy (profile `app`) |
| `UNDERSTUDY_USER`, `UNDERSTUDY_PASSWORD` | `understudy` | Passed to the Understudy container |

## Demo settings

The demo (`understudy-demo`) reads `demo.*` properties, set on its command line, for example `--demo.claims=50 --demo.drift=true`.

| Property | Default | Meaning |
|---|---|---|
| `demo.story` | `claims` | Which demo to play: `claims`, `loans` with an AI agent in the process, or `issues` with [live GitHub issues](12-live-issue-desk.md) |
| `demo.claims` | `300` | Claims, loan applications or past issues (process instances) to start |
| `demo.noise` | `0.03` | Probability that a handler deviates from the team policy |
| `demo.drift` | `false` | Team follows the newer policy (policies younger than 3 months are investigated) |
| `demo.seed` | `42` | Seed for reproducible claims and behaviour |
| `demo.handlers` | `alice,bob,chandra,dmitri` | Simulated handlers |
| `demo.poll-interval` | `500ms` | Pause between task searches when idle |
| `demo.idle-timeout` | `60s` | Stop when no task appeared for this long |
| `demo.max-attempts` | `5` | Attempts per Camunda call when the cluster is briefly unavailable |
| `demo.ai.url` | none | Base URL of an OpenAI-compatible API that plays the AI analyst of the `loans` story; without it a scripted stand-in does |
| `demo.ai.model`, `demo.ai.api-key` | none | Model name and API key for it; pass the key as environment variable `DEMO_AI_APIKEY` |
| `demo.ai.reasoning-effort` | none | `none` switches a model's thinking off; much faster |
| `demo.issues.repository` | `spring-projects/spring-boot` | Public project of the `issues` story; its labels must follow the scheme of the Spring projects |
| `demo.issues.since` | `2026-07-01T00:00:00Z` | Go through issues opened since then |
| `demo.issues.parallel` | `3` | Past issues in the process at the same time |
| `demo.issues.live` | `true` | Keep following the project for new issues and decisions until stopped |
| `demo.issues.look-every` | `3m` | How often to look, at least a minute; GitHub allows 60 anonymous requests an hour |

The demo also honours `CAMUNDA_REST_ADDRESS`, `CAMUNDA_GRPC_ADDRESS` and `CAMUNDA_AUTH_METHOD`.

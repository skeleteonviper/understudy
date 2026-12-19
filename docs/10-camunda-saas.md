# 10. Camunda 8 SaaS

This guide connects Understudy to a Camunda 8.10 SaaS cluster: API client, client settings, the global user task listener, and the authorizations Understudy needs.

> **Not yet tested against a live SaaS cluster.** The maintainers have not run this guide end to end on Camunda 8 SaaS. The client settings come from the Camunda Spring Boot starter 8.10.13 that Understudy ships with, and the listener and authorization steps from the Camunda 8.10 documentation and the 8.10 Java client. Steps we could not verify are marked **Unverified**. If you run it, please report what worked or what did not in an issue, so this note can go.

Understudy itself runs wherever you like (a VM, Kubernetes with the [Helm chart](../charts/understudy/README.md), Docker). It only needs outbound HTTPS to the cluster and a PostgreSQL database. Nothing changes in Understudy's behaviour on SaaS: it observes, shadows, graduates and routes exactly as on Self-Managed.

## 1. Create an API client

1. In Camunda Hub (Console), open **Clusters**, select the cluster and open the **API** tab.
2. Choose **Create new client**, name it (for example `understudy`) and select the scope **Orchestration Cluster API**. It covers both the REST API and Zeebe gRPC, which Understudy both uses. Understudy needs no other scope.
3. Download or copy the credentials. Keep the client secret; it is shown once.

The credentials contain, among others:

| Credential | Used for |
|---|---|
| `ZEEBE_CLIENT_ID`, `ZEEBE_CLIENT_SECRET` | `camunda.client.auth.client-id` / `client-secret` |
| `CAMUNDA_CLUSTER_ID`, `CAMUNDA_CLUSTER_REGION` | `camunda.client.cloud.cluster-id` / `region`, and the addresses below |
| `CAMUNDA_OAUTH_URL` (or `ZEEBE_AUTHORIZATION_SERVER_URL`) | `camunda.client.auth.token-url` |
| `ZEEBE_TOKEN_AUDIENCE` | `camunda.client.auth.audience` |

Camunda recommends fresh credentials for 8.10 clusters: credentials created before 8.10 may carry legacy addresses or audiences.

## 2. Configure the Camunda client

The Camunda Spring Boot starter has a SaaS mode (`camunda.client.mode: saas`) that derives addresses, token URL and audience from the cluster id and region. Understudy's own `application.yaml`, however, sets the REST and gRPC addresses and `auth.method: none` explicitly (for the local Docker setup), and those explicit values take precedence. So set all of them, not only the mode:

| Setting | Environment variable | Value |
|---|---|---|
| `camunda.client.mode` | `CAMUNDA_CLIENT_MODE` | `saas` |
| `camunda.client.cloud.cluster-id` | `CAMUNDA_CLIENT_CLOUD_CLUSTERID` | your cluster id |
| `camunda.client.cloud.region` | `CAMUNDA_CLIENT_CLOUD_REGION` | your region, e.g. `bru-2` |
| `camunda.client.rest-address` | `CAMUNDA_REST_ADDRESS` | `https://<region>.api.camunda.io/<cluster-id>` |
| `camunda.client.grpc-address` | `CAMUNDA_GRPC_ADDRESS` | `https://<cluster-id>.<region>.zeebe.camunda.io:443` |
| `camunda.client.auth.method` | `CAMUNDA_AUTH_METHOD` | `oidc` |
| `camunda.client.auth.client-id` | `CAMUNDA_CLIENT_AUTH_CLIENTID` | client id |
| `camunda.client.auth.client-secret` | `CAMUNDA_CLIENT_AUTH_CLIENTSECRET` | client secret |
| `camunda.client.auth.token-url` | `CAMUNDA_CLIENT_AUTH_TOKENURL` | from the credentials; the starter's SaaS default is `https://login.cloud.camunda.io/oauth/token` |
| `camunda.client.auth.audience` | `CAMUNDA_CLIENT_AUTH_AUDIENCE` | from the credentials; the starter's SaaS default is `zeebe.camunda.io` |

The address patterns and SaaS defaults above are the ones built into the 8.10.13 starter (`modes/saas.yaml`). Prefer the exact values from your credentials when they differ.

As an extra YAML file (`--spring.config.additional-location=file:./saas.yaml`):

```yaml
camunda:
  client:
    mode: saas
    cloud:
      cluster-id: 1a2b3c4d-0000-0000-0000-000000000000
      region: bru-2
    rest-address: https://bru-2.api.camunda.io/1a2b3c4d-0000-0000-0000-000000000000
    grpc-address: https://1a2b3c4d-0000-0000-0000-000000000000.bru-2.zeebe.camunda.io:443
    auth:
      method: oidc
      client-id: ${CAMUNDA_CLIENT_ID}
      client-secret: ${CAMUNDA_CLIENT_SECRET}
      token-url: https://login.cloud.camunda.io/oauth/token
      audience: zeebe.camunda.io
```

With the Helm chart:

```yaml
camunda:
  mode: saas
  restAddress: https://bru-2.api.camunda.io/1a2b3c4d-0000-0000-0000-000000000000
  grpcAddress: https://1a2b3c4d-0000-0000-0000-000000000000.bru-2.zeebe.camunda.io:443
  auth:
    method: oidc
    clientId: <client id>
    tokenUrl: https://login.cloud.camunda.io/oauth/token
    audience: zeebe.camunda.io
  cloud:
    clusterId: 1a2b3c4d-0000-0000-0000-000000000000
    region: bru-2
secrets:
  existingSecret: understudy-credentials   # with key camunda-client-secret
```

Check the connection: start Understudy and look for job activation errors in its log (`Failed to activate jobs for worker understudy-capture`). None after the first few seconds means the client authenticates and reaches the cluster.

## 3. Grant authorizations

On SaaS, authorizations can be switched on or off per cluster by an organization owner or admin. When they are on, a new API client has **no permissions** even with the Orchestration Cluster API scope: grant them in the cluster's **Admin** application (Authorizations, or through a role assigned to the client).

What Understudy calls, and the authorization each call needs according to the 8.10 authorization reference:

| Understudy does | API | Resource type | Permission |
|---|---|---|---|
| Activate and complete `understudy-capture` listener jobs and `understudy-route` jobs | job activation and completion | `PROCESS_DEFINITION` | `UPDATE_PROCESS_INSTANCE` |
| Find the deployed process to graduate | process definition search | `PROCESS_DEFINITION` | `READ_PROCESS_DEFINITION` |
| Read its BPMN XML | process definition XML | `PROCESS_DEFINITION` | `READ_PROCESS_DEFINITION` |
| Deploy a graduation (only if you deploy through Understudy) | deployment | `RESOURCE` | `CREATE` (wildcard `*` only) |

Scope the `PROCESS_DEFINITION` authorizations to the process ids Understudy observes and graduates, or to `*`. Every user task in the cluster raises an `understudy-capture` job, so the capture worker must be allowed to activate jobs of every process that has user tasks; a process it may not access leaves its tasks waiting for the listener job.

Understudy does not evaluate decisions, read process instance variables through search, or touch user tasks directly: the listener job carries the allow-listed variables, and graduated decisions are evaluated by the cluster's business rule task. So no `DECISION_DEFINITION`, `USER_TASK` or `READ_PROCESS_INSTANCE` permission is needed.

`RESOURCE: CREATE` lets the client deploy any process. If your deployments go through your own pipeline, leave it out: download the proposal (`graduation.zip`) and deploy it there.

**Unverified:** whether completing a *task listener* job needs any permission beyond `UPDATE_PROCESS_INSTANCE` (for example `UPDATE_USER_TASK`). The authorization reference does not say. If listener jobs are activated but completing them fails with 403, add `UPDATE_USER_TASK` on `PROCESS_DEFINITION` and let us know.

## 4. Create the global user task listener

Self-Managed clusters can define the listener in their configuration file (see [configuration](05-configuration.md#global-user-task-listener)). On SaaS you cannot edit the cluster configuration; create the listener at run time instead.

| Field | Value |
|---|---|
| Id | `understudy` |
| Job type | `understudy-capture` (must equal `understudy.workers.capture-job-type`) |
| Event types | `creating`, `completing`, `canceling` |
| After non-global | `true` |
| Retries | `3` |
| Priority | `10` (any value; order among global listeners) |

**Before you create it:** start Understudy and check that it connects (step 2) and is authorized (step 3). From the moment the listener exists, every new user task in the cluster waits until Understudy completes its listener job.

### With the Admin UI

Open the cluster's **Admin**, tab **Global Task Listeners**, create a listener and enter the values above.

**Unverified on SaaS:** the Camunda documentation describes this tab for the Orchestration Cluster Admin; we have not confirmed it is present and identical in a SaaS cluster's Admin.

### With the Orchestration Cluster API

The caller needs `CREATE_TASK_LISTENER` on resource type `GLOBAL_LISTENER` (wildcard `*`) when authorizations are on. Use a separate, short-lived admin client for this rather than Understudy's own client.

```bash
TOKEN=$(curl -s -X POST https://login.cloud.camunda.io/oauth/token \
  -H "Content-Type: application/x-www-form-urlencoded" \
  --data-urlencode grant_type=client_credentials \
  --data-urlencode audience=zeebe.camunda.io \
  --data-urlencode client_id="$ADMIN_CLIENT_ID" \
  --data-urlencode client_secret="$ADMIN_CLIENT_SECRET" | jq -r .access_token)

curl -X POST "https://$REGION.api.camunda.io/$CLUSTER_ID/v2/global-task-listeners" \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"id":"understudy","type":"understudy-capture","eventTypes":["creating","completing","canceling"],
       "afterNonGlobal":true,"priority":10,"retries":3}'
```

Expected: HTTP 201. HTTP 409 means a global listener with id `understudy` already exists.

The endpoint (`POST /v2/global-task-listeners`), its required authorization and its responses are from the 8.10 API reference; the body field names (`id`, `type`, `eventTypes`, `afterNonGlobal`, `priority`, `retries`) and the lower-case event names are those of the 8.10 Java client's request model. **Unverified on SaaS:** the request itself.

To check it, list the listeners with `GET .../v2/global-task-listeners/understudy` (or in the Admin tab). To remove it, `DELETE .../v2/global-task-listeners/understudy`; user tasks then stop waiting for Understudy immediately.

## 5. Checklist

- [ ] API client with scope **Orchestration Cluster API**, created for the 8.10 cluster.
- [ ] PostgreSQL for Understudy (profile `postgres`), reachable from where Understudy runs.
- [ ] Understudy configured with mode `saas`, cluster id, region, both addresses, `oidc`, client id and secret, token URL and audience.
- [ ] Your user tasks configured in `understudy.tasks` (inputs and outcome).
- [ ] Understudy running, at least two replicas, no job activation errors in the log.
- [ ] If authorizations are on: `UPDATE_PROCESS_INSTANCE` and `READ_PROCESS_DEFINITION` on the observed processes; `RESOURCE: CREATE` only if Understudy deploys.
- [ ] Global user task listener `understudy` with type `understudy-capture`, events `creating`, `completing`, `canceling`, after non-global.
- [ ] A test user task completed in Tasklist shows up in the Understudy dashboard (volume, and inputs for a configured task).
- [ ] Monitoring on `/actuator/health` of every replica: while none runs, new user tasks wait.

## Rolling back

Delete the global listener first (Admin tab or `DELETE /v2/global-task-listeners/understudy`), then stop Understudy. Graduated processes keep calling the `understudy-route` job: [demote](07-graduation-and-safety.md) those tasks and deploy the original process again before you stop Understudy for good.

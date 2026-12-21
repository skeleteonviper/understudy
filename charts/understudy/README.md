# Understudy Helm chart

Runs [Understudy](https://github.com/skeleteonviper/understudy) on Kubernetes next to a Camunda 8.10 Orchestration Cluster (Self-Managed from the Camunda 8 Helm chart, or SaaS). Camunda 7 is not supported.

What the chart creates:

| Resource | When |
|---|---|
| Deployment (2 replicas by default) | always |
| Service (ClusterIP, port 8090) | always |
| Secret with the passwords | unless `secrets.existingSecret` is set |
| Secret `<name>-config` with an extra `application.yaml` | when `tasks` or `config` is set |
| ServiceAccount (no API token mounted) | `serviceAccount.create` (default) |
| PodDisruptionBudget (`minAvailable: 1`) | `podDisruptionBudget.enabled` (default) |
| Ingress | `ingress.enabled` |
| HorizontalPodAutoscaler (CPU) | `autoscaling.enabled` |
| NetworkPolicy | `networkPolicy.enabled` |

Every replica shares one PostgreSQL database. No shared volume is needed. The root file system is read-only; each pod gets one `emptyDir` for `/tmp`. With Understudy's sign-in mode `oidc`, turn on sticky sessions at your ingress: dashboard sessions live in the replica.

## Prerequisites

- Kubernetes 1.25 or newer, Helm 3.8 or newer (OCI support; Helm 4 works too).
- PostgreSQL 14 or newer with an empty database and a user that may create tables (Flyway creates the schema on first start). Understudy is tested against PostgreSQL 17.
- A Camunda 8.10 Orchestration Cluster with a global user task listener of type `understudy-capture` for the events `creating`, `completing` and `canceling`. See [the listener settings](../../docs/05-configuration.md#global-user-task-listener).

## Install next to the Camunda 8 Helm chart

1. Install Camunda 8.10 with the [Camunda 8 Helm chart](https://docs.camunda.io/docs/self-managed/deployment/helm/) as usual, for example as release `camunda` in namespace `camunda`. Find the Orchestration Cluster service and its ports:

   ```bash
   kubectl get svc --namespace camunda
   ```

   The REST API listens on port 8080 and gRPC on 26500. The chart's defaults (`http://camunda-zeebe-gateway:8080` and `http://camunda-zeebe-gateway:26500`) assume that service name; set `camunda.restAddress` and `camunda.grpcAddress` if yours differs.

2. Create the global user task listener on the cluster. At run time, with the Admin UI (tab **Global Task Listeners**) or with `POST /v2/global-task-listeners`:

   ```bash
   curl -X POST http://<orchestration>:8080/v2/global-task-listeners \
     -H "Content-Type: application/json" \
     -d '{"id":"understudy","type":"understudy-capture","eventTypes":["creating","completing","canceling"],
          "afterNonGlobal":true,"priority":10,"retries":3}'
   ```

   (add authentication if the API is protected). Or statically, through environment variables on the Orchestration Cluster, as listed in [configuration](../../docs/05-configuration.md#self-managed-configuration-file); in the Camunda 8 Helm chart that is the orchestration component's `env` list (check the values of your chart version).

   As soon as the listener exists, every new user task waits until Understudy completes its listener job. Install Understudy right after the listener, or before it.

3. Put the passwords into a Secret (recommended over plain values):

   ```bash
   kubectl create secret generic understudy-credentials --namespace camunda \
     --from-literal=database-password='<postgres password>' \
     --from-literal=auth-password='<password for the Understudy dashboard and API>'
   ```

   Add `--from-literal=camunda-client-secret=...` (OIDC) or `--from-literal=camunda-password=...` (basic) when the Orchestration Cluster API is protected.

4. Install the chart from GHCR:

   ```bash
   helm install understudy oci://ghcr.io/skeleteonviper/charts/understudy --version 0.4.0 \
     --namespace camunda \
     --set database.url=jdbc:postgresql://postgres.camunda.svc:5432/understudy \
     --set secrets.existingSecret=understudy-credentials \
     --set camunda.restAddress=http://camunda-zeebe-gateway:8080 \
     --set camunda.grpcAddress=http://camunda-zeebe-gateway:26500
   ```

   From a clone of the repository, use `charts/understudy` instead of the `oci://` reference.

5. Open the dashboard:

   ```bash
   kubectl port-forward --namespace camunda svc/understudy 8090:8090
   ```

   and browse to <http://localhost:8090/>.

Camunda 8 SaaS instead of Self-Managed: see [docs/10-camunda-saas.md](../../docs/10-camunda-saas.md) for the values.

## Configuring the tasks Understudy learns

`tasks` becomes `understudy.tasks`. A non-empty list replaces the image's default (the demo's `claim-triage` task):

```yaml
tasks:
  - process-id: refund-request
    element-id: approve-refund
    inputs: [amount, reason, customerSegment, ordersLastYear]
    outcome: refundApproved
```

Any other setting goes into `config`, written exactly as in `application.yaml`. The chart mounts it as a file and loads it with `spring.config.additional-location`, so it overrides the image's defaults:

```yaml
config:
  understudy:
    graduation:
      agreement-threshold: 0.97
      min-shadow-decisions: 100
```

Settings added in later Understudy versions (for example login with an identity provider, roles, or a metrics endpoint) need no chart change: put them in `config`, or into `extraEnv` when they are secret (with `valueFrom.secretKeyRef`). See [configuration](../../docs/05-configuration.md) for the names. `extraEnv` is appended after the chart's own variables; do not repeat a variable the chart already sets.

## Values

| Key | Default | Description |
|---|---|---|
| `replicaCount` | `2` | Replicas when autoscaling is off. Keep at least 2: while no replica runs, new user tasks wait. |
| `image.repository` | `ghcr.io/skeleteonviper/understudy` | Image repository |
| `image.tag` | `""` | Image tag; defaults to the chart's `appVersion` |
| `image.pullPolicy` | `IfNotPresent` | Pull policy |
| `imagePullSecrets` | `[]` | Pull secrets for a private registry |
| `nameOverride`, `fullnameOverride` | `""` | Override the generated names |
| `database.url` | `""` | **Required.** JDBC URL, `jdbc:postgresql://host:5432/db` |
| `database.username` | `understudy` | Database user |
| `database.password` | `""` | Database password; required unless `secrets.existingSecret` is set |
| `auth.username` | `understudy` | User of Understudy's API and dashboard |
| `auth.password` | `""` | Its password, not the default `understudy`, with which the pods would only answer themselves; required unless `secrets.existingSecret` is set |
| `camunda.mode` | `self-managed` | `self-managed` or `saas` |
| `camunda.restAddress` | `http://camunda-zeebe-gateway:8080` | Orchestration Cluster REST API |
| `camunda.grpcAddress` | `http://camunda-zeebe-gateway:26500` | Orchestration Cluster gRPC |
| `camunda.auth.method` | `none` | `none`, `basic` or `oidc` |
| `camunda.auth.username` | `""` | `basic`: user name |
| `camunda.auth.password` | `""` | `basic`: password (or key `camunda-password` in the existing secret) |
| `camunda.auth.clientId` | `""` | `oidc`: client id |
| `camunda.auth.clientSecret` | `""` | `oidc`: client secret (or key `camunda-client-secret` in the existing secret) |
| `camunda.auth.tokenUrl` | `""` | `oidc`: token endpoint |
| `camunda.auth.audience` | `""` | `oidc`: token audience |
| `camunda.auth.scope` | `""` | `oidc`: scope, if your identity provider needs one |
| `camunda.cloud.clusterId` | `""` | SaaS: cluster id |
| `camunda.cloud.region` | `""` | SaaS: region |
| `secrets.existingSecret` | `""` | Read all passwords from this Secret; the chart then creates none |
| `secrets.keys.databasePassword` | `database-password` | Key of the database password |
| `secrets.keys.authPassword` | `auth-password` | Key of the Understudy password |
| `secrets.keys.camundaPassword` | `camunda-password` | Key of the Camunda basic auth password |
| `secrets.keys.camundaClientSecret` | `camunda-client-secret` | Key of the Camunda OIDC client secret |
| `tasks` | `[]` | `understudy.tasks`; empty keeps the image's default |
| `config` | `{}` | Extra `application.yaml` content, stored in a Secret |
| `extraEnv` | `[]` | Extra container environment variables |
| `extraEnvFrom` | `[]` | Extra `envFrom` sources |
| `extraVolumes`, `extraVolumeMounts` | `[]` | Extra volumes, for example a CA bundle |
| `serviceAccount.create` | `true` | Create a ServiceAccount |
| `serviceAccount.name` | `""` | Its name; defaults to the full name |
| `serviceAccount.annotations` | `{}` | Annotations, for example for workload identity |
| `serviceAccount.automountServiceAccountToken` | `false` | Understudy does not call the Kubernetes API |
| `podAnnotations`, `podLabels` | `{}` | Added to every pod |
| `metrics.podAnnotations` | `false` | Add `prometheus.io/scrape`, `path: /actuator/prometheus` and `port`. The application must expose that endpoint. |
| `podSecurityContext` | non-root uid/gid 10001, `RuntimeDefault` seccomp | Pod security context |
| `securityContext` | read-only root file system, no privilege escalation, all capabilities dropped | Container security context |
| `service.type` | `ClusterIP` | Service type |
| `service.port` | `8090` | Service and container port |
| `service.annotations` | `{}` | Service annotations |
| `ingress.enabled` | `false` | Create an Ingress |
| `ingress.className` | `""` | Ingress class |
| `ingress.annotations` | `{}` | Ingress annotations |
| `ingress.hosts` | `understudy.example.com`, `/` | Hosts and paths |
| `ingress.tls` | `[]` | TLS sections |
| `networkPolicy.enabled` | `false` | Create a NetworkPolicy that opens only the HTTP port. It needs a network plugin that enforces policies |
| `networkPolicy.from` | `[]` | Peers that may call that port, for example the ingress controller and Prometheus; empty allows everybody |
| `networkPolicy.egress` | `[]` | Egress rules; empty leaves outgoing traffic open. List DNS, PostgreSQL, Camunda and whatever else you use |
| `resources` | requests 250m CPU, 512Mi; limit 1Gi | The JVM sizes its heap to 75% of the memory limit |
| `startupProbe` | `/actuator/health/liveness`, up to 3 minutes | Startup probe |
| `livenessProbe` | `/actuator/health/liveness` | Liveness probe |
| `readinessProbe` | `/actuator/health/readiness` | Readiness probe |
| `podDisruptionBudget.enabled` | `true` | Create a PodDisruptionBudget |
| `podDisruptionBudget.minAvailable` | `1` | Pods that must stay up during voluntary disruptions |
| `autoscaling.enabled` | `false` | Create a CPU HorizontalPodAutoscaler (replaces `replicaCount`) |
| `autoscaling.minReplicas` | `2` | Lower bound |
| `autoscaling.maxReplicas` | `4` | Upper bound |
| `autoscaling.targetCPUUtilizationPercentage` | `75` | Target CPU utilisation |
| `terminationGracePeriodSeconds` | `30` | Time to finish running jobs on shutdown |
| `priorityClassName` | `""` | Pod priority class |
| `nodeSelector`, `tolerations`, `affinity`, `topologySpreadConstraints` | empty | Scheduling. Spreading the replicas over nodes or zones is recommended. |

`values.schema.json` validates the values; the chart also stops with a clear message when a required value is missing.

## Health probes

The probes use Spring Boot's liveness and readiness groups, which the chart switches on with `MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED`. Both are public (no login). Readiness does not depend on Camunda: a replica that cannot reach the cluster keeps serving the dashboard and retries its job workers, and the cluster simply hands the jobs to another replica.

## Upgrading

**From 0.4:** the settings from `tasks` and `config` moved from a ConfigMap to a Secret; Helm replaces one with the other.

Configuration changes in `tasks`, `config` or the chart-created Secret roll the pods automatically (checksum annotations). With `secrets.existingSecret`, restart the Deployment yourself after changing the Secret: `kubectl rollout restart deployment/understudy`.

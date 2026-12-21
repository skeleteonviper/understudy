# 15. Connect Understudy to your own Camunda 8

The written version of the [setup video](../README.md#see-it-in-three-minutes). You need a running Camunda 8.10 cluster, Java 21 and PostgreSQL. No cluster yet? [Getting started](03-getting-started.md) runs everything on one machine, with a demo team.

## 1. Download

Download `understudy-app-0.5.0.jar` from the [latest release](https://github.com/skeleteonviper/understudy/releases/latest). There is also a container image and a [Helm chart](../charts/understudy/README.md).

## 2. Start a database

For a trial, with Docker:

```bash
docker run -d --name understudy-db -p 127.0.0.1:5432:5432 -e POSTGRES_DB=understudy -e POSTGRES_USER=understudy -e POSTGRES_PASSWORD=understudy postgres:17-alpine
```

To use your own database, see [PostgreSQL](05-configuration.md#postgresql).

## 3. Write one settings file

Save this as `understudy.yaml` next to the jar, and put in your own addresses and names:

```yaml
# 1. Where is your Camunda 8?
camunda:
  client:
    rest-address: http://localhost:8080
    grpc-address: http://localhost:26500

# 2. Which user task should Understudy learn?
understudy:
  tasks:
    - process-id: claim-triage        # your BPMN process id
      element-id: triage-claim        # your user task id
      inputs:                         # what the person sees
        - claimAmount
        - claimType
        - customerTier
        - priorClaims
        - policyAgeMonths
      outcome: triageDecision         # what the person decides
```

Understudy stores only the variables listed here. Leave out personal data.

If your cluster needs a login, add it under `camunda.client`:

```yaml
camunda:
  client:
    auth:
      method: oidc                # or basic, with username and password
      client-id: understudy
      client-secret: ${CAMUNDA_CLIENT_SECRET}
      token-url: https://your-login/token
```

See [permissions on a secured cluster](05-configuration.md#permissions-on-a-secured-cluster). [Camunda 8 SaaS](10-camunda-saas.md) has its own guide; it has not been tested on a live SaaS cluster yet.

## 4. Start Understudy

```bash
java -jar understudy-app-0.5.0.jar --spring.config.additional-location=file:./understudy.yaml
```

Wait for `Started UnderstudyApplication` and leave it running.

## 5. Add the listener in Camunda

Only now, because from this moment every new user task waits until Understudy answers. In Camunda, open **Admin**, then **Global user task listeners**, and create one:

| Field | Value |
|---|---|
| Task listener ID | any name, for example `understudy` |
| Listener type | `understudy-capture` |
| Event type | Creating, Completing, Canceling |
| Retries | 3 |
| Execution order | After model-level listeners |

It can also be set in the cluster's configuration file or through the API: see [global user task listener](05-configuration.md#global-user-task-listener). To disconnect Understudy, delete this listener before you stop it.

## Check that it works

Start your process and complete the user task in Tasklist. Then open <http://localhost:8090/> and sign in with `understudy` / `understudy`; that login works only on the machine Understudy runs on, so change it for anything but a trial ([sign-in and roles](05-configuration.md#sign-in-and-roles-understudysecurity)). The task shows one recorded decision.

Nothing there? See [troubleshooting](03-getting-started.md#troubleshooting).

## What happens next

People keep working as before. After 60 decisions Understudy trains its first rules and predicts every new task silently. When its agreement with people is proven, the task becomes **Ready**: a person reviews it, chooses **Graduate** and then **Deploy**. Read [graduation and safety](07-graduation-and-safety.md) first, and [how to run a pilot](14-pilot.md) for a real task.

The video uses a simulated claims team. Its first rules were not good enough, and Understudy refused them; the second version, trained on 3,151 decisions, passed. A real task takes as long as your people need to decide that many cases.

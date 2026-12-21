# Camunda Marketplace listing

Ready-to-paste content for the [Camunda Marketplace](https://marketplace.camunda.com/) submission. A maintainer submits it; nothing here is published yet. Update the version numbers and links before submitting.

## Name

Understudy for Camunda 8

## Short description (one sentence)

Learns how your people decide routine user tasks, proves in shadow mode that a DMN decision agrees with them on live work, and graduates the task only when the evidence says it is safe.

## Category

- Primary: **Process automation / AI and decision automation** (choose the closest category the submission form offers, e.g. "AI" or "Decisions")
- Type: **Application** (self-hosted service; open source)

## Camunda versions

- Camunda 8.10 (Orchestration Cluster API, Camunda Java client and Spring Boot starter 8.10)
- Self-Managed: tested with the `camunda/camunda` 8.10 image, with and without authentication and authorizations
- SaaS: configuration guide available, not yet tested end to end by the maintainers
- Not compatible with Camunda 7

## Long description

Many user tasks are routine decisions: triage a claim, approve a small refund, route a request. Automating them raises one question nobody can answer before the switch: does the automation decide like our people do, on this week's cases?

Understudy answers it with evidence from your own running processes.

1. **Watch.** One cluster-wide global user task listener sends user task events to Understudy. For the tasks you opt in, it records only the allow-listed inputs the person saw and the decision they made. No BPMN change is needed to start.
2. **Shadow.** Understudy trains a readable decision tree and predicts every new task silently, before the person decides. Nothing is automated.
3. **Score.** Each prediction is compared with the person's decision: agreement on confident cases, coverage, and every disagreement, in a dashboard and a REST API.
4. **Graduate.** When your thresholds are met, a person asks Understudy to graduate the task. It generates a DMN 1.3 decision table that decides exactly like the tree (checked with the DMN engine the broker runs), a child process, a minimally changed parent process and an evidence report. A person reviews and deploys them.
5. **Keep watching, or demote.** Confident cases are decided by the DMN; an audit sample and every uncertain case still go to people. If agreement drops, Understudy demotes the task on its own; a kill switch does the same on request, without redeploying.

Built for operations: PostgreSQL, multiple replicas, Kubernetes health probes, a Helm chart and a multi-arch container image. Apache-2.0 licensed.

## Key features (bullet list for the listing)

- Zero BPMN changes to start observing (global user task listener)
- Allow-listed data only; fail-open capture never blocks people's work
- Readable decision-tree challenger, exported to DMN 1.3 with proven parity
- Graduation refused until shadow evidence meets your thresholds
- Minimal, reviewable BPMN diff plus a GRADUATION.md evidence report
- Decisions of several variables, learned and checked as one
- Audit sampling, automatic drift demotion and a kill switch
- Dashboard and REST API; Helm chart and GHCR image
- Security review by an AI agent and a 75-minute run with outages, both written up in the docs

## Links

| Field | Link |
|---|---|
| Source code | https://github.com/skeleteonviper/understudy |
| Documentation | https://github.com/skeleteonviper/understudy/tree/main/docs |
| Getting started | https://github.com/skeleteonviper/understudy/blob/main/docs/03-getting-started.md |
| SaaS guide | https://github.com/skeleteonviper/understudy/blob/main/docs/10-camunda-saas.md |
| Helm chart | `oci://ghcr.io/skeleteonviper/charts/understudy` ([README](https://github.com/skeleteonviper/understudy/blob/main/charts/understudy/README.md)) |
| Container image | `ghcr.io/skeleteonviper/understudy` |
| Releases | https://github.com/skeleteonviper/understudy/releases |
| Issues / support | https://github.com/skeleteonviper/understudy/issues |
| License | Apache-2.0 |

## Screenshots to capture

Capture them from the local demo ([getting started](03-getting-started.md)), at 1600x1000 or larger, with no real customer data:

1. Dashboard overview: the task list with stages (Collecting, Shadow, Ready, Graduated).
2. Task detail in **Shadow**: evidence against each threshold, backtest and live agreement.
3. Learned rules, as they are exported to DMN.
4. Recent disagreements between the challenger and people.
5. The generated DMN decision table opened in Camunda Modeler.
6. The graduated parent process in Camunda Modeler (user task replaced by a call activity with the same id), side by side with the original.
7. Operate: instances ending at "Decided automatically" and "Decided by a person".
8. The dashboard after a **Demote** (kill switch), with its reason.

## Submission checklist

- [ ] A release (image, chart and jar) exists for the version named in the listing.
- [ ] Screenshots captured as listed above.
- [ ] Logo or icon (square PNG) prepared.
- [ ] Contact e-mail of the maintainer for the Marketplace team.

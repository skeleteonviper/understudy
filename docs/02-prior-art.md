# 2. Prior art

Before building Understudy we searched the [Camunda Marketplace](https://marketplace.camunda.com/), the [Camunda Community Hub](https://github.com/camunda-community-hub) and the [Camunda forum](https://forum.camunda.io/), plus public GitHub projects, for anything that graduates user tasks to automated decisions based on shadow-mode evidence. The search was done in December 2026.

We found no Marketplace listing, Community Hub project or forum thread that does this. We did find related work. It is summarised below as fairly as we can; if we have described a project wrongly, please open an issue.

## Related work

| Project | What it does | How Understudy differs |
|---|---|---|
| [AI Decision Gateway prototype](https://github.com/camunda-community-hub/ai-decision-gateway-prototype) (Camunda Community Hub, 2024 to 2025, archived) | Exported user task completion data so it could be used to train machine learning models. | It had no runtime component: no shadow predictions, no live scoring, no graduation or demotion. Understudy does the whole loop inside the running cluster. |
| [camunda-ai-learning](https://github.com/malekinasim/camunda-ai-learning) | An HR-specific approach with autonomy levels. It records attempts by humans and by an agent. | It does not learn a DMN decision and has no evidence-based graduation. Understudy is domain-neutral and produces a deployable DMN plus BPMN. |
| [spyglass](https://github.com/dariiahacker/spyglass) | A policy-governed AI decision step and a BPMN rewriter. | Its decisions are governed by policy, not by shadow evidence collected against people's decisions. Understudy refuses to graduate until production agreement is measured. |
| Camunda 8.10 ProcessOS ([Camunda docs](https://docs.camunda.io/)) | A design-time harness for re-engineering processes. | Its documentation lists production measurement as out of scope. Understudy is the production measurement. |
| Camunda Process Test, agent evaluation ([Camunda docs](https://docs.camunda.io/)) | Evaluates agents and processes at test time. | Test-time, on test data. Understudy measures on live production cases. |
| Camunda Optimize business value dashboard ([Camunda docs](https://docs.camunda.io/)) | Measures the automation rate of processes. | It measures automation that exists. Understudy earns automation, case by case, with evidence. |

## How they fit together

Understudy is complementary to all of these. A short way to say it:

> ProcessOS, Copilot and similar tools propose automation. Understudy proves it with production evidence.

A realistic combination:

1. A design-time tool or a modeler suggests that a user task could be automated.
2. Understudy observes that task in production, learns a challenger and measures it in shadow mode.
3. If the evidence holds, Understudy generates the DMN and the BPMN change for review.
4. Optimize then shows the automation rate going up, and Understudy keeps auditing it.

## What makes Understudy different

- **Evidence is collected in production, before any change.** Shadow predictions are recorded when a task is created and scored when the person completes it.
- **Graduation is gated by thresholds.** The API refuses graduation with a list of reasons until the evidence meets them. See [graduation and safety](07-graduation-and-safety.md).
- **The output is standard Camunda.** A DMN 1.3 table, a child BPMN process and a one-element change to the parent process. No proprietary runtime decides cases; the Zeebe engine does.
- **It keeps watching.** Audit samples continue after graduation, and drift demotes automatically.

## Next

- [Getting started](03-getting-started.md)
- [Architecture](04-architecture.md)

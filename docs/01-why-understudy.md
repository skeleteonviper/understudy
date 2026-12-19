# 1. Why Understudy

## The problem

Most Camunda processes contain user tasks that are really decisions. A claims handler triages a claim. A support lead routes a ticket. A clerk approves a small refund. The person looks at a few fields and picks one of a few outcomes.

Teams want to automate these steps. The technology is not the hard part. DMN, rules engines and AI models can all make the decision. The hard part is the question every business owner, risk officer and auditor asks first:

> How do we know the automated decision decides like our people do, on our real cases, today?

Today there is no good answer:

- **Writing rules by hand** captures the documented policy, not the unwritten policy people actually follow.
- **Training a model on exported history** gives a backtest. It says nothing about how the model does on this week's cases, and the export goes stale.
- **Switching over and watching** puts production at risk first and collects evidence second.

So the decision either stays manual forever, or it is automated on trust.

## What Understudy does

Understudy collects the evidence in production, before anything changes:

1. It records what people see and decide in the user tasks you opt in.
2. It learns a readable decision model and lets it predict every new case silently, in shadow mode.
3. It scores each prediction against the person's actual decision.
4. Only when the measured agreement meets your thresholds does it let a person graduate the task. It then generates the DMN and BPMN, plus an evidence report for sign-off.
5. After graduation it keeps checking a sample of cases with people and pulls the automation back if agreement drops.

The name comes from theatre: an understudy learns a role by watching the lead perform, and only goes on stage once they have proven they know it.

## Who it is for

| Role | What Understudy gives them |
|---|---|
| Camunda developers | Automation of a user task with no BPMN change to start, a generated DMN and a minimal BPMN diff to review, and an API to script it. |
| Architects | A pattern for moving decisions from people to DMN with production evidence, a defined data contract (allow-listed variables only) and a kill switch that does not need a redeployment. |
| Risk and compliance | A `GRADUATION.md` report per graduation with measured agreement against thresholds, every rule in plain form, a routing audit trail of every automated case, and automatic demotion on drift. |
| Clients and process owners | A scorecard per user task: volume, handling time, how much could be automated, and how safe that is, before any money is spent on change. |

## What Understudy is not

- **Not an LLM agent framework.** Understudy learns decision trees from structured variables. It does not call language models. See the [roadmap](08-roadmap.md) for an AI Agent challenger.
- **Not process mining.** It does not discover process models from event logs. It works on single user tasks in processes you already run on Camunda 8.
- **Not an auto-deployer.** Understudy never changes production on its own. Graduation writes files and marks the challenger graduated; a person reviews them and asks for deployment explicitly. The only automatic action is the safe one: demoting a drifting decision back to people.
- **Not a replacement for Camunda's own tools.** It complements design-time tools that propose automation with run-time evidence. See [prior art](02-prior-art.md).
- **Not for Camunda 7.** It relies on Camunda 8 global user task listeners and the Orchestration Cluster API.

## Next

- [Prior art](02-prior-art.md): what already exists and how Understudy differs.
- [Getting started](03-getting-started.md): run it locally.

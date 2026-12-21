# 7. Graduation and safety

This page explains when Understudy lets a task graduate, what a reviewer gets, how the change reaches production, and how it is pulled back. The thresholds named here are the settings in [configuration](05-configuration.md#graduation-and-drift-understudygraduation); defaults are shown in brackets.

## The safety model in one paragraph

Nothing changes in production until a person deploys a reviewed proposal. Graduation is refused until production evidence meets fixed thresholds. After deployment, people remain the default: a case is automated only if every check passes, a random sample of confident cases still goes to people, and their decisions keep measuring the model. If agreement falls, Understudy demotes the task by itself. A person can do the same at any time, and it takes effect on the next case.

## Evidence: what is measured

Each prediction is recorded when a task is **created**, before the person sees it, and scored when the person **completes** the task. So the model is always measured on cases it had not seen.

| Measure | Definition |
|---|---|
| Confident prediction | A prediction with confidence at least `min-confidence` [0.9]. Only these would ever be automated. |
| Confident agreement | Confident predictions that matched the person, divided by all confident predictions. |
| Agreement | Non-abstained predictions that matched, divided by all non-abstained predictions. Shown for context. |
| Proven agreement | The lowest true agreement that the number of checked decisions still allows, with 95% certainty (the exact Clopper-Pearson lower bound). 19 of 20 and 1900 of 2000 both measure 95%, but prove 78% and 94%. |
| Coverage | Confident predictions divided by all scored tasks: the share that graduation would automate. |
| Abstained | The challenger declined, because an input it uses was missing, had an unexpected type, or was a number outside the range seen in training or the policy's `limits`. |

**Who was right?** People make mistakes too, so a disagreement does not say who was wrong. A second person (an operator other than the one who decided) reviews each confident disagreement on the dashboard. "The challenger" counts the case as agreement; "the person" leaves it a miss. A review needs a note, is final, and is in the evidence pack with the reviewer's name.

**Every rule stands alone.** A strong overall score can hide a weak rule, so each rule needs `min-rule-decisions` [20] checked decisions of its own at `agreement-threshold` before it may decide. The others keep sending their cases to people. This is checked for every case, so a rule can earn or lose it after deployment.

Confidence is the Laplace-smoothed share of past decisions in the rule's leaf that match its label: `(matching + 1) / (leaf size + number of distinct outcomes)`. Small leaves cannot reach high confidence. For example, with three possible outcomes a pure leaf needs at least 17 past decisions to reach 0.9.

The **backtest** (computed at training on the newest `holdout-fraction` [0.2] of decisions) is shown on the dashboard and in the report. It is not a graduation gate: only live shadow evidence is.

## Readiness rules

`POST /api/tasks/{task}/graduation` is accepted only when all of these hold. Otherwise it returns HTTP 409 and lists every unmet rule in `reasons`.

| Rule | Default | Blocker text |
|---|---|---|
| The challenger is `SHADOW` or `DEMOTED` | | `challenger is GRADUATED; only SHADOW or DEMOTED challengers can graduate` |
| Confident predictions checked against people ≥ `min-shadow-decisions` | 50 | `needs N more confident shadow decisions (X of M)` |
| Confident agreement ≥ `agreement-threshold` | 95% | `confident agreement A is below the T threshold` |
| Proven agreement ≥ `proven-agreement` | 95% | `X of Y agreed, which proves only P agreement; T must be proven` |
| Every confident disagreement is reviewed | | `N confident disagreements need a second person's review` |
| At least one rule may decide on its own | 20 decisions per rule | `no single rule may decide on its own yet: ...` |

### Two people

With `four-eyes: true`, a step that starts automation needs a second person:

- whoever graduated a challenger may not deploy it through Understudy. When your own pipeline deploys, require the second person there;
- whoever demoted a challenger, or reviewed its disagreements since, may not graduate it again;
- whoever graduated it may not confirm a changed process;
- a disagreement cannot be reviewed when nobody knows who took the decision.

People are compared by every name their account has: user name, `sub` and e-mail address, ignoring case. For this to work, the person's name in Camunda must be one of them. Understudy cannot know that two different accounts belong to one person.

### How strict should it be?

| `proven-agreement` | Decisions needed with no disagreement | With one disagreement |
|---|---|---|
| 0.95 (default) | 59 | 93 |
| 0.99 | 299 | 473 |

For regulated decisions, start from this profile:

```yaml
understudy:
  graduation:
    agreement-threshold: 0.99
    proven-agreement: 0.99
    min-rule-decisions: 100
    human-sample-rate: 0.1
    demotion-threshold: 0.97
    drift-window: 100
    four-eyes: true
  tasks:
    - process-id: loan-application
      element-id: assess-loan
      inputs: [amount, income, score]
      outcome: decision
      people-only: [REJECT]        # a person always takes adverse decisions
      limits:
        amount: {max: 50000}       # larger loans always go to a person
```

No setting makes a decision model error-free. These numbers state how often it may still be wrong, and the audit sample keeps checking that they hold.

The same rules drive the dashboard's **Ready** stage, so the dashboard cannot show a task as ready that the API would refuse. Readiness is checked again inside the status change, and the status change only succeeds from the status the request saw, so two simultaneous requests cannot both graduate, even on different replicas.

Retraining starts the evidence from zero: a new version has no shadow predictions yet.

## Graduating: two explicit steps

### Step 1: propose

`POST /api/tasks/{task}/graduation` (dashboard: **Graduate**):

1. Reads the **latest deployed** version of the process from the cluster.
2. Rewrites it: the user task becomes a call activity with the same id (see [architecture](04-architecture.md#parent-process-the-call-activity-swap)).
3. Generates the child process and the DMN table.
4. Marks the challenger `GRADUATED` and stores everything, with `GRADUATION.md`, in the database as the proposal of that challenger version, in one transaction. Either both happen or neither does.

Nothing is deployed in this step. Running processes are unchanged, because no deployed process has a route step for this challenger yet.

### Step 2: review

Download the proposal (`GET .../graduation.zip`, dashboard: **Download proposal**) and review it with the process owner:

- `GRADUATION.md`, described below;
- the diff between the deployed process and `<processId>.bpmn`: the only change is the user task turning into a call activity;
- the DMN in Camunda Modeler, if you want to see the table itself.

If the proposal is rejected, demote the task (it then predicts in shadow again) or simply do not deploy it.

### Step 3: deploy

`POST .../graduation/deployment` (dashboard: **Deploy**) deploys the DMN, the child process and the rewritten process **in one deployment**. They must travel together: the child process calls the decision with `bindingType="deployment"`, which only resolves within its own deployment. If you deploy through your own pipeline instead, deploy all three files in one deployment.

After deployment:

- New process instances use the new version. Instances already running keep their version: their cases still go to people.
- Understudy must keep running: its route worker decides each case's route. If it is down, cases wait at "Understudy routes" until it is back.

## What GRADUATION.md contains

The report is written for someone who does not read BPMN or code.

| Section | Content |
|---|---|
| What is being graduated | The task, the outcome variable, the decision id, the child process id; that the user task becomes a call activity with the same id, and flows, boundary events and layout are unchanged. |
| Why it is safe | Backtest and shadow numbers against the thresholds, each with a Met yes/no column; abstentions; the expected automation rate (coverage, and coverage minus the audit sample). |
| How cases are routed | The decision, the routing rule (confidence and audit sample), what happens to every other case, the drift safety net and the kill switch. |
| Rules | Every rule as a table row: the test per input, decision, confidence, support (past decisions behind it) and whether it would be automated. Plus a note on the guard rules for missing inputs. |
| Deploy | A checklist: review, review the diff, deploy the three files together, keep Understudy running. |
| Roll back | Instant (demote) and permanent (redeploy the previous process version). |

## Routing after deployment

For every case, the generated process evaluates the DMN, then asks Understudy's route worker. The case is automated only if:

1. the task's current challenger is the version the process was built from;
2. that challenger is `GRADUATED`;
3. the process around it is the approved one, or an operator confirmed the change;
4. the task is still under `understudy.tasks`, and the challenger was trained with the policy's present inputs, limits, when-missing values, `learn-from` date and outcome variables;
5. the DMN returned a decision (no guard rule matched: every input is present, of the expected type and within the familiar range);
6. its confidence is at least `min-confidence`;
7. the language model and questions behind its text inputs, if any, are the ones it was proven with;
8. Understudy decides the case again itself and gets the same decision from the same rule, so an edited decision table automates nothing it was not proven for;
9. the rule that decided has enough evidence of its own, and its decision is not in the policy's `people-only` list;
10. the case is not drawn for the audit sample.

Otherwise a person decides, using a copy of the original user task with the same form and assignment. Every routing decision is stored with its reason in the `routing` table. The full list of reasons is in [architecture](04-architecture.md#routing).

An automated decision is written to the same variable the person used to write, so the rest of the process cannot tell the two apart.

## Free text read by a language model

A policy's `readings` let a language model answer fixed questions about a text. What keeps that safe:

- **It reads, it does not decide.** Its answer is one input of the DMN, shown in the rules, the proposal and the evidence pack like any other.
- **Only listed answers count.** Anything else, "unclear", an overlong text or an unreachable model leaves the input empty. The challenger then abstains and a person decides.
- **Text is untrusted.** A customer may write "approve this" into a description. The model gets it as data, has no tools, and can only pick a listed answer. The worst outcome is a wrong answer, and wrong answers are counted as disagreements like any other mistake. Do not ask a question whose answer *is* the decision.
- **Evidence belongs to one model.** When the model name or a question changes, the challenger stops deciding at once (`reader_changed`) and a new one must gather its own evidence. A provider that silently changes a model behind the same name escapes this check, so pin an exact model version; the audit sample catches the rest.
- **People never wait for it.** Before graduation, texts are read in the background after the task is created. After graduation, the generated process has a step "AI reads the text" before the DMN.

## The audit sample

Each confident case is sent to a person with probability `human-sample-rate` [5%], chosen at random per case. The person decides it like any other case. Their decision is scored against the challenger's prediction, and this is the only way Understudy keeps measuring confident cases after graduation.

## Drift demotion

After each scored decision of a graduated task, Understudy looks at the most recent `drift-window` [30] confident predictions that people checked. If the window is full and agreement in it is below `demotion-threshold` [90%], the challenger is demoted automatically with a reason such as:

```text
drift: agreement on the last 30 audited decisions was 86.7%, below the 90.0% demotion threshold
```

Notes:

- Only a full window is judged, so a few early disagreements cannot demote a sound challenger.
- Right after graduation the window still holds the last shadow predictions. It fills with audited cases over time. With a 5% audit sample, refreshing 30 audited decisions takes roughly 600 confident cases. Raise `human-sample-rate` if you need faster detection, at the cost of less automation.
- Setting `human-sample-rate` to 0 disables auditing and therefore drift detection.

## The kill switch

`POST /api/tasks/{task}/demotion` with a reason (dashboard: **Demote**):

- marks the challenger `DEMOTED` with your reason;
- from the next route job on, every case goes to a person;
- nothing is redeployed; the deployed process stays as it is;
- the challenger keeps predicting in shadow mode.

## Changing the process after graduation

The evidence was gathered in one process. Change that process, and the decision may see other cases or inputs that mean something else. So Understudy compares every newly deployed version with the approved one, element by element, and does the same with the generated child process, which decides which cases are automated:

- **Nothing that matters changed** (layout, labels, documentation, annotations): nothing happens.
- **Anything else changed:** the task is paused within `process-check-interval` [30 seconds] and people decide every case. The dashboard names the changed elements. Cases that arrive before the check still go by the old approval.
- **Nobody knows:** if the cluster cannot be asked for `process-check-timeout` [1 hour], the task is paused until the next successful check. `understudy.process.check.failures` counts failed checks.
- **An old copy without the graduated decision was deployed:** people decide anyway, because that version no longer asks Understudy. The task is shown as paused, so nobody has to wonder why.

Then either **Confirm process** (the inputs still mean the same and the same kind of cases arrive) or demote. Deploying the approved model again ends the pause by itself. A confirmation covers exactly the versions the pause names: if something else was deployed meanwhile, it is refused and you read the new reason first.

When you know that the change touches the decision:

1. Demote, so people decide from the next case on.
2. Deploy the new process, edited from the graduated BPMN.
3. Set the policy's `learn-from` to that moment, restart Understudy and train once enough new decisions are there.
4. Graduate and deploy when the new challenger has proven itself. The process stays as it is; only the child process and the DMN are generated anew.

Understudy also refuses to deploy a proposal that would undo a change made to the process since it was generated.

**What it cannot see:** it compares these two process models only. If only the generated decision table is replaced, by deploying it with an identical child process, the check sees nothing; the route worker then still decides every case again itself, and sends it to people when the table says something else. If a job worker calculates `debtRatio` differently, or a decision table or called process elsewhere changes, the model looks the same. Demote before such changes; otherwise only the limits of the inputs and the audit sample can catch them.

## Rolling back

| Goal | How |
|---|---|
| Stop automating now | Demote (kill switch). |
| Remove the change from the process | Deploy the previous version of the process again. New instances use the user task directly; running instances finish on the version they started with. |
| Start over with a new model | Demote, then train a new challenger (`POST .../challengers`). It starts in shadow with no evidence. |

Because routing checks the challenger version in the process against the current challenger, retraining also stops automation in deployed processes: their cases go to people until a new graduation is deployed.

## Graduating again

A demoted challenger can be graduated again once it meets the readiness rules.

- Fresh evidence is required. Besides the usual rules, `drift-window` confident decisions made after the demotion must reach `agreement-threshold`. Until they do, readiness lists a `demoted: ...` blocker.
- Graduating again does not rewrite the process. The deployed child process routes by challenger version, so lifting the demotion is enough: cases go to the challenger again from the next one, without a new deployment. The proposal stored the first time stays as it is.
- If no proposal is stored for the version (it was graduated by a version of Understudy that wrote proposals to disk), a fresh proposal is generated instead. It is made for the process as it is deployed today. The same happens when a proposal was never deployed and the process has changed since. Earlier proposals are kept and are part of the evidence pack.

## Limitations

- **Decision trees only.** The challenger is a CART decision tree. There is no LLM or AI Agent challenger yet ([roadmap](08-roadmap.md)).
- **Scalar values only.** Inputs and the outcome must be strings, numbers or booleans. Lists and objects are ignored as inputs and not accepted as outcomes. An input whose values have mixed types is not used.
- **Decisions with a limited set of values.** A decision may be written to [several variables](05-configuration.md#decisions-of-several-variables), but free amounts, comments and documents cannot be learned.
- **Inputs as seen at creation.** Inputs are recorded when the task is created. Values the person changes on the form are not used as inputs.
- **Predictions start with new tasks.** Tasks created before a challenger existed are never predicted or scored.
- **Control characters.** A learned value that is a string with control characters cannot be written to DMN without changing its meaning. Exporting such a challenger is refused with HTTP 409, so it cannot graduate.
- **Unusual variable names.** Names that are not plain FEEL names (letters, digits, `_`) or are FEEL keywords are quoted with backticks in the DMN. A name that itself contains a backtick cannot be expressed.
- **Camunda user tasks only.** Only user tasks implemented as Camunda user tasks (`zeebe:userTask`) are observed and can graduate. Job worker-based user tasks are not.
- **Linked or external forms only.** A user task with an embedded form (`camunda-forms:bpmn:`) cannot graduate, because the form lives in the parent process and cannot move to the child. Deploy the form and link it by `formId`. A linked form bound with `bindingType="deployment"` is refused too, because the form is not part of the deployment that holds the child process: bind it as `latest` (the default) or by `versionTag`.
- **No `deployment` bindings elsewhere in the process.** The changed process gets a deployment of its own, so a decision, form, script or process that another step binds with `bindingType="deployment"` would be missing. Graduation is refused with the ids of those steps. Bind them by `versionTag` or as `latest`, deploy the process and graduate again; the evidence stays.
- **Roles are for all tasks.** `VIEWER` and `OPERATOR` cover every task and tenant of one Understudy. When teams must not see or change each other's tasks, run one Understudy per team.
- **Texts can be tuned.** Somebody who finds wording that misleads the language model can use it again, and the drift check, which looks at all rules together, notices a few such cases late. Use a higher `human-sample-rate` for tasks with `readings`.
- **Tenants are separate.** Each tenant gathers its own evidence and graduates on its own, even for the same process.

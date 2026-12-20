# 13. Home loans: a complete process on real decisions

A bank's home loan process, from the application to the money in the customer's account, run with 2,533 applications that a real lender decided. It is the first time Understudy earned an approval on real decisions.

![The home loan process](images/home-loan.svg)

## The data

US lenders must report every mortgage application and what they decided, under the Home Mortgage Disclosure Act (HMDA). The government [publishes the register](https://ffiec.cfpb.gov/data-browser) without names. This run uses all 2,533 applications that EastRise Federal Credit Union decided in Vermont in 2023: 2,304 approved, 229 refused. It was chosen because it decided the most applications in that file. The project has no connection to it.

The register also lists sex, age, ethnicity and census tract. The branch never reads them, so neither the process nor Understudy can.

## The process

`understudy-bank` is a small bank service with its own tables: applications, customer accounts, letters and a double-entry ledger. It is headless. Everything happens through its API, and any front end can sit on top.

| Call | What it does |
|---|---|
| `POST /api/applications` | Apply. Safe to repeat |
| `GET /api/applications/{id}` | Where it stands, who decided and why |
| `POST /api/applications/{id}/documents` | Send missing documents |
| `GET /api/work` | Applications that wait for an underwriter |
| `POST /api/work/{taskKey}/decision` | Decide one. A refusal needs a reason |
| `POST /api/applications/{id}/offer-answer` | Take or decline the offer |
| `DELETE /api/applications/{id}/account` | Close the customer's account |
| `GET /api/books` | Applications by status and account balances |

The [BPMN](../understudy-bank/src/main/resources/bpmn/home-loan.bpmn) opens in Camunda Modeler. It uses message and timer events, parallel checks, a DMN policy that finds the review group, a reminder that does not interrupt the underwriter, and compensation: if the payout fails, the booking is reversed.

**Branch** (`POST /branch/batches?size=5`) plays the people around the bank. It sends the next applications, decides each task as the lender did and answers the offers. It only uses the API above, and what the lender decided stays with it until an underwriter is asked.

## Run it

Download the register as CSV from the [data browser](https://ffiec.cfpb.gov/data-browser): state Vermont, year 2023. Then:

```bash
docker compose -f docker/docker-compose.yaml up -d
mvn package
java -jar understudy-app/target/understudy-app-0.4.0-SNAPSHOT.jar
```

In a second terminal:

```bash
java -jar understudy-bank/target/understudy-bank-0.4.0-SNAPSHOT.jar --branch.register=state_VT.csv
```

Send five applications, as often as you like, and follow them in Operate:

```bash
curl -X POST "http://localhost:8095/branch/batches?size=5"
```

The bank's API has no login and only answers the machine it runs on.

## What happened

On 2026-12-20 all 2,533 applications went through a local Camunda 8.10.13, mostly ten at a time. Understudy ran with its default safety settings throughout.

1. **Version 1 was refused.** Trained on the first 60 decisions, it thought nearly everything is approved. About 480 confident predictions later it was right in 90.6%, below the required 95%.
2. **Version 2 earned it.** Retrained once, on 645 usable decisions, it found: debt below 52% of the income, approve. Starting again from zero, it agreed with the lender in 781 of 808 confident cases (96.7%), which proves at least 95.4%.
3. **It went live** for the 915 applications that were left.

| The last 915 applications | |
|---|---|
| Approved by the decision table, nobody involved | 739 (81%) |
| of those, also approved by the lender | 714 (96.6%) |
| of those, **refused** by the lender | 25 |
| Decided by a person | 176, with 62 of the 87 refusals |
| Refused by the decision table | 0, because only people may refuse |

The 25 are the price of this rule: loans of $4.1 million out of $102.8 million that it approved. The lender's first reason was debt in 9 cases, credit history in 8, the property in 6, and something else in 2.

At the end every application was finished, the ledger balanced and no incident was open.

### What it broke

Running a complete process found what the small demos had not:

- **Understudy proposed a change that Camunda would not deploy**, because another step was bound to its own deployment. It now refuses such a process up front and says what to change, see [limitations](07-graduation-and-safety.md).
- **A proposal that was never deployed could not be made again** from a newer version of the process. Now it can.
- The example itself had a version tag that Camunda read as a number. Ten applications stopped with an incident, were migrated to the corrected version and finished.

### How far these numbers go

- **This is not a way to approve loans.** The register has no credit score, so the rule cannot see one of the main reasons for refusals. A real lender would have it, and would have to test the rule for unequal treatment of protected groups. That was not done here.
- Approving everyone would have matched the lender in 90% of the last 915 cases. The rule did better on the cases it took (96.6%), by leaving most refusals to people.
- The applications and decisions are real; the bank is not. Its services are working code with a real database, but they stand in for a credit bureau, a core banking system and a letter service.
- The register has no dates, so the applications arrive in a shuffled order that is always the same. It gives some debt ratios only as a range; the middle is used. For these two reasons it says nothing about drift.
- A person should review every disagreement before graduation. Here a script did, and always sided with the lender, which can only count against Understudy.
- The readiness check ran after every batch, and the task graduated as soon as it passed. Looking often makes it somewhat easier to pass by luck; the 915 applications afterwards are the better measure.
- One lender, one state, one year. The other lenders in the file decide differently.
- The 1-day and 30-day timers were not waited for.

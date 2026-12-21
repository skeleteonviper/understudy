# 12. The live issue desk

The other two demo stories use invented data. This one does not. Issues that people really open on a public GitHub project run through a Camunda process, an AI agent looks into each one with real tools, and Understudy compares its predictions with what the project's maintainers really decided.

It only reads from GitHub, anonymously. It never posts anything there.

## The process

`github-issue-desk` ([BPMN](../understudy-demo/src/main/resources/bpmn/github-issue-desk.bpmn)):

1. A message starts one instance per issue. The message id makes Camunda refuse an issue it has seen.
2. **AI triage analyst**, an ad-hoc sub-process run by Camunda's AI Agent connector. The model chooses its tools: search earlier issues, or check which versions are still supported. Both are REST connector tasks. It recommends accept, redirect, duplicate or decline, with a confidence and a reason.
3. If the model fails, an error event leads on. The maintainer then sees the reason instead of a recommendation.
4. **Triage the issue**, a user task. This is the decision Understudy learns.

The `issues` story of the demo feeds it. It first goes through past issues in the order they were opened, then follows the project. A task is completed with the maintainers' decision, read from the labels they set. While they have not decided, anyone can claim the task in Tasklist and decide it.

| Labels on GitHub | Decision |
|---|---|
| `status: duplicate`, or `status: superseded` without a type | `DUPLICATE` |
| `for: external-project`, `for: stackoverflow` | `REDIRECT` |
| `status: invalid`, `status: declined` | `DECLINE` |
| any `type:` | `ACCEPT` |

The first matching row counts. The labels never enter the process, so neither the AI nor Understudy can see the answer. Issues opened by the team itself are left out.

## Run it

You need a model with an OpenAI-compatible API that supports streaming and tool calls. The process reads its address, name and key as connector secrets.

```bash
export MODEL_URL=https://your-provider.example/v1
export MODEL_NAME=your-model
export MODEL_API_KEY=...          # never commit it
docker compose -f docker/docker-compose.yaml --profile agent up -d
java -jar understudy-app/target/understudy-app-0.6.0-SNAPSHOT.jar
```

In a second terminal:

```bash
java -jar understudy-demo/target/understudy-demo-0.6.0-SNAPSHOT.jar --demo.story=issues --demo.claims=120
```

Every issue costs about two model calls and 10,000 tokens. Stop it with Ctrl+C; it continues where it stopped. All settings are in the [configuration](05-configuration.md#demo-settings).

## What a first run showed

On 2026-12-19, 108 issues of `spring-projects/spring-boot` opened since 2026-07-01 went through, with Claude Sonnet as the model. No instance raised an incident.

**The AI alone** agreed with the maintainers on 51 of 108 issues (47%).

| The AI recommended | Same as the maintainers |
|---|---|
| Accept | 32 of 77 |
| Decline | 12 of 20 |
| Redirect | 5 of 6 |
| Duplicate | 2 of 5 |

Its own confidence did not help: where it claimed 80 or more out of 100, it was right in 15 of 26 cases.

**Understudy** trained on 61 decisions and found no rule that held, so it predicted the most common decision and was confident in none of the 47 issues it then scored. It stays in shadow mode and refuses to graduate: "needs 50 more confident shadow decisions (0 of 50)".

That is the point of it. An AI that is sure of itself and wrong half of the time would have closed or accepted real people's issues. The evidence said no before anything was automated.

### How far these numbers go

- One run, one project, one prompt, one model. It says nothing about AI triage in general.
- The maintainers know things the issue does not say, such as a discussion in another issue. The AI had two tools and the issue text.
- The decisions come from labels through the table above. Another reading of the labels gives other numbers.
- Issue texts are read as they are today; a reporter may have edited one after the decision.

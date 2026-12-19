# 8. Roadmap

Understudy v0.2 covers the full loop for one kind of model (decision trees) on Self-Managed Camunda 8.10, with what production needs around it: several replicas, roles and single sign-on, metrics, audit evidence and a Helm chart. These are the next steps we consider realistic, in rough order. None of them exists yet. Ideas and pull requests are welcome; see [CONTRIBUTING.md](../CONTRIBUTING.md).

## Near term

### SaaS validation

Run the [SaaS guide](10-camunda-saas.md) end to end against a live Camunda 8.10 SaaS cluster and resolve its steps marked "Unverified" (listener creation and the exact authorizations for task listener jobs).

## Medium term

### LLM / AI Agent challenger

A second challenger type that uses Camunda's AI Agent connector instead of a decision tree, for decisions that depend on free text (emails, descriptions). It would go through exactly the same shadow, score, graduate and demote loop. The open questions are explainability (there is no rule table to review), confidence calibration and cost per prediction. The evidence requirements would stay the same.

### Multi-tenant support

Policies per tenant, observations and challengers kept per tenant, and graduation of a process deployed to a specific tenant. Today graduation refuses a process deployed to several tenants.

### Camunda Marketplace listing

Publish Understudy on the [Camunda Marketplace](https://marketplace.camunda.com/), so teams can find and install it. Status: the listing text is ready in [marketplace-listing.md](marketplace-listing.md); submission pending.

## Also considered

- Optional inputs: learning from inputs that are sometimes missing, instead of abstaining.
- A graduation pull request: open the proposal as a pull request against the repository that holds the process models, instead of a zip.

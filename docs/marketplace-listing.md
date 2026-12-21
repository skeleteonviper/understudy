# Camunda Marketplace listing

The content for the [new listing form](https://github.com/camunda/marketplace/issues/new?template=new-listing.yml) of the Camunda Marketplace, written to its [contribution guide](https://github.com/camunda/marketplace/blob/main/CONTRIBUTING.md) as of December 2026. The maintainer submits it; it is not published yet. Submitting opens a pull request in Camunda's repository, and a Camunda maintainer reviews it.

We chose the type **Blueprint**, because a community project with something to download fits it: a solution accelerator is a listing without downloads, built by a partner or by Camunda.

## Fields

| Field | Value |
|---|---|
| Title | Understudy for User Task Decisions |
| Company / Contributor | skeleteonviper |
| I am a | Community Member |
| Link to your website | https://github.com/skeleteonviper |
| Listing type | Blueprint |
| Short description | Automate proven user task decisions |
| SEO description | Learn how people decide routine user tasks, prove a DMN table agrees with them, and automate only the clear cases. Open source for Camunda. |
| Icon URL | https://raw.githubusercontent.com/skeleteonviper/understudy/main/docs/images/marketplace/icon.svg |
| Video URL | (empty; the form takes only YouTube or Vimeo) |
| Self-Managed template URL | https://github.com/skeleteonviper/understudy |
| GitHub repository | (empty; the page shows each address once, and the template is the repository) |
| Documentation | https://github.com/skeleteonviper/understudy/blob/main/docs/15-connect-your-camunda.md |
| Support | https://github.com/skeleteonviper/understudy/issues |
| Categories | Automation Services |
| Use cases | Human Task orchestration |
| Compatible Camunda versions | 8.10 |
| Availability | Open source |

All other fields stay empty.

### Gallery images

```text
https://raw.githubusercontent.com/skeleteonviper/understudy/main/docs/images/marketplace/1-dashboard.png
https://raw.githubusercontent.com/skeleteonviper/understudy/main/docs/images/marketplace/2-evidence.png
https://raw.githubusercontent.com/skeleteonviper/understudy/main/docs/images/marketplace/3-rules.png
https://raw.githubusercontent.com/skeleteonviper/understudy/main/docs/images/marketplace/4-generated-process.png
https://raw.githubusercontent.com/skeleteonviper/understudy/main/docs/images/marketplace/5-decision-table.png
```

### Resources

```text
Claim triage process | https://raw.githubusercontent.com/skeleteonviper/understudy/v0.5.0/understudy-demo/src/main/resources/bpmn/claim-triage.bpmn
Claim triage form | https://raw.githubusercontent.com/skeleteonviper/understudy/v0.5.0/understudy-demo/src/main/resources/forms/claim-triage.form
```

### Detail page content

The form removes links, images and HTML from this text.

```markdown
Many user tasks are routine decisions: triage a claim, approve a small refund, route a request. Before you automate one, you want to know whether the automation decides the way your people do. Understudy answers that with evidence from your own running processes. It runs next to Camunda, learns from the decisions people make, and predicts each new case in silence. Once the agreement is proven, a person can hand the clear cases to a DMN decision table. Unclear cases still go to people.

This blueprint contains a claim triage process to try it on, and the open-source Understudy service that you host yourself.

## Features

### Start without changing your process

A global user task listener sends user task events to Understudy. You choose the tasks to learn from and list the input variables it may store.

### Prove agreement before you automate

Understudy trains a readable decision tree and compares each prediction with the decision a person makes afterwards. Automation stays locked until the agreement you require is proven with 95% statistical certainty. The dashboard shows the measures, the rules, and recent disagreements.

### Get models that you can review

When a person graduates a task, Understudy generates a DMN decision table, a child process, a changed parent process in which a call activity replaces the user task, and an evidence report. Review them as files or as a pull request. Nothing is deployed until a person chooses to.

### Keep people in control

Uncertain cases and a random audit sample still go to people. If agreement drops, Understudy sends all cases back to people. An operator can do the same at any time, without a new deployment. You can also name decisions that only a person may make.

### Run it in your own environment

Install the service with the container image, the Helm chart, or the jar. It needs a PostgreSQL database and connects to Camunda with OIDC or basic authentication. It is tested on Self-Managed. A setup guide for SaaS is included, but that setup has not been tested on a live SaaS cluster yet.
```

## Before submitting

- [ ] Read the [terms of use for the Marketplace](https://legal.camunda.com/licensing-and-other-legal-terms#terms-of-use-camunda-marketplace); submitting accepts them.
- [ ] The guide asks open-source listings for a `LICENSE.md` that opens with Camunda's support and contact notice. The maintainer decides on that text; the repository has only the plain Apache-2.0 `LICENSE` today.
- [ ] Choose the name and website that the listing shows.
- [ ] Update the version in the two resource addresses if a newer release changed those files.

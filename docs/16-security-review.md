# 16. Security review

In December 2026 Understudy's code was reviewed for security problems, and what was found was fixed for version 0.5.

**What this review was, and what it was not.** It was done by an AI review agent, separate from the AI agent that wrote the code. Another AI agent made the fixes. It was **not** done by an accredited security firm, it is no certification, and nobody attacked a running installation. The reviewer read the code, the Helm chart, the Docker files, the GitHub workflows and the repository settings, and compared the names and versions of the dependencies with a public list of known vulnerabilities. The fixes were tested by the project's own tests, not reviewed a second time. If your organisation requires a review by accredited people or a penetration test, you still need one.

## Findings

Reviewed was commit `eb7b93d`. The reviewer found nothing critical: no way in without a login, no SQL injection and no published secret.

| Id | Severity | Finding | Status |
|---|---|---|---|
| F1 | High | `people-only` did nothing for boolean and number decisions | Fixed |
| F2 | Medium | Limits tightened after training were ignored by the trained challenger | Fixed: it stops deciding until a new one is trained |
| F3 | Medium | After a demotion one operator could switch automation back on alone, with old evidence | Fixed: only decisions made since count, and [two people](07-graduation-and-safety.md#two-people) are needed with `four-eyes` |
| F4 | Medium | Mode `basic` over plain HTTP did not stop changes started by another website | Fixed: the `Origin` is checked where the browser sends no `Sec-Fetch-Site` |
| F5 | Medium | Any process could claim to be another task and feed its evidence | Fixed for processes with another id. Who may deploy the generated process id is up to [Camunda's permissions](04-architecture.md#whose-jobs-count) |
| F6 | Medium | An edited child process went unnoticed, and the route worker trusted the result it was given | Fixed: the child process is watched, and a result must be what its rule learned |
| F7 | Medium | Slow downloads of evidence packs could block capture and routing | Fixed |
| F8 | Medium | Known default password, open to the network, no limit on guessing | Fixed: [only this machine](05-configuration.md#the-default-password) can use the default; guessing is slowed down |
| F9 | Medium | The release job ran third-party code by movable tags, with write access | Fixed: pinned to commits, build and publishing separated. Owner action: give the GitHub environment `release` a required reviewer |
| F10 | Low | Who deployed or opened a pull request was not recorded | Fixed |
| F11 | Low | When the process check failed, automation went on unwatched | Fixed: metric, and a pause after an hour |
| F12 | Low | Confirming a process could end a newer pause | Fixed |
| F13 | Low | Two tasks could share one generated process | Fixed: refused at startup |
| F14 | Low | Second-person checks compared display names only | Fixed. Two accounts of one person still count as two |
| F15 | Low | A role taken away at the identity provider kept working in an open dashboard | Fixed: sign-out and a longest session of 8 hours. A missing `audiences` setting gives a warning, not a refusal |
| F16 | Low | Inputs and user ids were kept forever | Fixed: optional [retention period](05-configuration.md#retention), off by default |
| F17 | Low | Audit records could be edited, and a proposal replaced | Fixed: proposals are kept. That the database refuses edits needs [separate database users](05-configuration.md#making-the-audit-trail-append-only), which you set up |
| F18 | Low | Values could smuggle formatting into the report people sign off | Fixed |
| F19 | Low | Training could take unlimited memory and time | Fixed: [limits](05-configuration.md#learning-understudylearning) |
| F20 | Low | Helm: settings with secrets ended up in a ConfigMap; no NetworkPolicy | Fixed; the NetworkPolicy is optional |
| F21 | Low | The local Docker Compose file opened an unprotected Camunda to the network | Fixed: this machine only |
| F22 | Low | GitHub: `main` is not protected, alerts for vulnerable dependencies are off | Owner action, in the repository settings |
| F23 | Info | A version of Guava with a known vulnerability, not reachable in Understudy | Fixed |
| F24 | Info | Smaller points | See below |

Smaller points (F24):

- **Fixed:** line breaks in a demotion reason or a review note could forge log lines; GitHub's whole error answer was shown to operators.
- **Explained:** a completion that a listener refuses after Understudy saw it would be recorded as a decision. The documented [listener settings](05-configuration.md#global-user-task-listener) let the model's own listeners run first.
- **Accepted:** the two roles cover all tasks and tenants; misleading texts can be repeated until the drift check notices ([limitations](07-graduation-and-safety.md#limitations)). The base images follow their tags, so that rebuilding picks up security updates.
- **Open:** the example bank service (`understudy-bank`) has no login. It is a demo and listens on this machine only, but a website open in a browser there could start one of its batches.

To report a new problem, use [GitHub's private vulnerability reporting](https://github.com/skeleteonviper/understudy/security) if it is offered there, or open an issue without the details that would let somebody exploit it.

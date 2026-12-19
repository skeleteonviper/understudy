# Contributing to Understudy

Thank you for helping. This page covers building, testing, code standards and pull requests. For how the system works, read [architecture](docs/04-architecture.md) first.

## Prerequisites

- Java 21
- Maven 3.9
- Docker (only to run Camunda locally; the tests do not need it)

## Build and test

Build everything and run all tests:

```bash
mvn verify
```

Build without tests:

```bash
mvn -DskipTests package
```

One module (with the parent):

```bash
mvn -pl understudy-app -am verify
```

```bash
mvn -pl understudy-demo -am verify
```

One test class:

```bash
mvn -pl understudy-app -am verify -Dtest=DmnExporterParityTest -Dsurefire.failIfNoSpecifiedTests=false
```

Separate build folders, for example when several builds run in parallel (CI shards): the parent POM reads `understudy.build.dir`. Folders named `target-*` are ignored by git.

```bash
mvn verify -Dunderstudy.build.dir=target-ci
```

The tests need no running cluster:

- Repository tests use an in-memory H2 database in PostgreSQL mode with the real Flyway migrations (`support/TestDatabase`). To run them against a real PostgreSQL 17 instead (needs Docker; Testcontainers starts and removes the container), add `-Dunderstudy.test.database=postgres`:

  ```bash
  mvn verify -Dunderstudy.test.database=postgres
  ```

  CI runs the tests both ways on every pull request.
- `DmnExporterParityTest` evaluates the generated DMN with `zeebe-dmn`, the DMN engine the Zeebe broker runs, and checks it decides exactly like the learned tree, including missing and wrongly typed inputs. Surefire opens `jdk.internal.misc` for it (see `understudy-app/pom.xml`).
- `BpmnGraduatorTest` exercises the BPMN rewrite on sample models in `src/test/resources/graduation`; every generated file passes Zeebe's BPMN model and design-time validators before it is returned.

To try changes end to end, follow [getting started](docs/03-getting-started.md).

The capture throughput test (`CaptureThroughputTest`) is skipped in normal builds; [performance](docs/11-performance.md) explains how to run it.

The Helm chart in `charts/understudy` is linted, rendered and validated in CI (job "Helm chart") and installed on a kind cluster with the image CI built. Locally, with Helm installed:

```bash
helm lint charts/understudy --strict --values charts/understudy/ci/minimal-values.yaml
helm template understudy charts/understudy --values charts/understudy/ci/full-values.yaml
```

## Code standards

- **Camunda 8 only.** Use the Camunda Java client (`io.camunda.client`) and the Orchestration Cluster API. No Camunda 7 APIs.
- **One responsibility per package.** Keep the layout in [architecture](docs/04-architecture.md#components). Threshold decisions belong in `ChallengerService`; read models in `scorecard` must ask it rather than re-implement rules.
- **Immutable data.** Prefer records and `List.copyOf` / `Map.copyOf`. Validate in compact constructors.
- **Validated configuration.** New settings go into `UnderstudyProperties` (sign-in settings into `UnderstudySecurityProperties`) with a default, a bean validation constraint and Javadoc, and into `application.yaml` with a short comment. Document them in [configuration](docs/05-configuration.md).
- **Allow-list first.** Never fetch or store a process variable that is not named in a policy.
- **Fail-open capture, fail-safe routing.** Capture must never block a user task. Routing must send a case to a person whenever anything is uncertain.
- **Idempotent writes.** Job handlers can be called more than once for the same job.
- **Plain JDBC.** Use `JdbcClient` with named parameters and portable SQL that runs on H2 and PostgreSQL. Schema changes are new Flyway migrations (`V2__...sql`); never edit a released migration.
- **The process contract is public.** Names in `ProcessContract` and the child process template are used by deployed processes. Changing them breaks graduated processes; treat that as a breaking change.
- **Errors for people.** Throw `NotFoundException` or `ConflictException` with a message a process owner understands. Never return stack traces or cluster internals from the API.
- **Comments explain why.** Javadoc on public types and on anything non-obvious; no comments that repeat the code.
- **No dead code, no duplicate logic, no new dependency without a reason** stated in the pull request.
- **Dashboard:** plain HTML, CSS and ES modules, no build step and no external resources (the Content Security Policy only allows same-origin). Insert API values as text, never as HTML.

## Tests

- Every change comes with tests. Bug fixes start with a failing test.
- Test behaviour through public methods. Use `support/Fixtures` and `learning/SyntheticData` rather than building data by hand.
- Generated BPMN and DMN must stay valid for Zeebe and in parity with the tree; extend the existing tests when you touch `dmn` or `graduation`.

## Pull requests

1. Open an issue first for anything bigger than a small fix, so the approach can be agreed.
2. Branch from `main`. Keep each pull request to one topic.
3. Run `mvn verify` locally. It must pass.
4. Update the docs in `docs/` and the README when behaviour, settings or endpoints change.
5. Describe what changed, why, and how you tested it. Mention any change to `ProcessContract`, the database schema or the API.
6. A maintainer reviews. Address comments with new commits; they are squashed on merge.

## Releasing (maintainers)

1. In one commit on `main`, set the release version (for example `0.2.0`) in all three POMs (`mvn versions:set -DnewVersion=0.2.0 -DgenerateBackupPoms=false`) and as `version` and `appVersion` in `charts/understudy/Chart.yaml`.
2. Tag that commit `v0.2.0` and push the tag. The release workflow (`.github/workflows/release.yml`) checks that the tag matches the POM and chart versions, runs `mvn verify`, pushes the image `ghcr.io/skeleteonviper/understudy:0.2.0` and `:latest` (amd64 and arm64), pushes the chart to `oci://ghcr.io/skeleteonviper/charts/understudy`, and creates a GitHub Release with generated notes, the service jar and the chart.
3. Set the next development version (`0.3.0-SNAPSHOT`) in the POMs.

The first time, make the `understudy` image and the `charts/understudy` package public in the GitHub package settings.

By contributing you agree that your contribution is licensed under the [Apache License 2.0](LICENSE).

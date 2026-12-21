# 11. Performance

Every user task event in the cluster passes through Understudy's capture worker, so its throughput is the number that matters. `CaptureThroughputTest` measures that path: each user task is created, predicted in shadow by a trained challenger, completed and scored, one transaction per event, against a real PostgreSQL 17.

## Measured

10,000 events (5,000 user tasks) on a laptop: Intel Core i7-10510U (4 cores), Windows 11, PostgreSQL in Docker Desktop with 4 GB of memory, test and database on the same machine. 19 December 2026, Understudy 0.2.0, one run each.

| Threads | Events/s | p50 | p95 | p99 | max |
|---|---|---|---|---|---|
| 1 | 217 | 4.3 ms | 7.1 ms | 9.3 ms | 29.8 ms |
| 8 | 593 | 11.3 ms | 27.2 ms | 46.5 ms | 108.7 ms |
| 16 | 920 | 15.5 ms | 30.7 ms | 47.3 ms | 186.4 ms |

A user task raises two events, so 593 events/s is roughly 300 user tasks created and completed per second.

Read these as an order of magnitude, not a promise. The test calls the capture service directly: it leaves out the network between Understudy and Camunda, job activation and the cluster itself. Measure in your own environment before sizing for a high volume.

## A long run with outages

On 21 December 2026 a build shortly before 0.5.0 ran for 75 minutes against a real Camunda 8.10.13 and PostgreSQL 17, on the laptop above, with everything on that one machine. Two processes ran at once: claims with a decision of two variables, decided by a simulated team, and the [home loans](13-home-loans.md), which are real published applications. Both decisions were learned, reviewed, graduated and deployed while the load went on. During the run Understudy was killed for about 90 seconds, PostgreSQL was stopped for about 25 seconds and Camunda was restarted.

| | |
|---|---|
| Claims started | 11,250, about 2.5 per second |
| Home loans started | all 2,533 of the register |
| Claims Understudy decided after graduation | 9,320 of 10,194 (91%); the others went to people, 498 of them as audit sample |
| Claim decisions by people, compared one by one with Understudy's records | all 1,930 recorded, none lost, none different |
| Cases routed twice | 0 |
| Incidents in Camunda at the end | 0 |
| Time to complete a user task, as the person's application sees it | p50 153 ms, p95 1.1 s, p99 2.7 s, max 7.6 s, outages included |
| Memory in use, first and last fifth of the run | 42 MB and 39 MB |

What went wrong: Camunda refused or dropped about 470 requests of the load driver, most of them around the outages, and the driver sent them again. One loan stayed open: a job of the *example bank* was lost on the busy cluster and came back only after five minutes, too late for the simulated customer's answer. The examples now use a lock of 30 seconds.

What this does not show: the laptop's Camunda (1 GB of memory, H2) refuses work from about 6 to 8 claims per second, long before Understudy is busy. So the run says that Understudy is steady over time and after outages, not how much a large cluster can take. The team was simulated, and 75 minutes are not weeks.

The same kind of load showed what to change for 0.5.0. Jobs are now pushed to Understudy instead of polled, it handles eight at once instead of one, and a lost job comes back after 30 seconds instead of five minutes. At 3 claims per second, the median time to complete a user task fell from 2.3 seconds to 0.24 seconds.

## Reproduce

This is about the capture measurement at the top.


Needs Docker; Testcontainers starts and removes PostgreSQL. The test is skipped in normal builds.

```bash
mvn -pl understudy-app -am verify -Dtest=CaptureThroughputTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dunderstudy.load.events=10000 -Dunderstudy.load.threads=8
```

The result is printed as one line starting with `Capture throughput on PostgreSQL`.

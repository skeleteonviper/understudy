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

## Reproduce

Needs Docker; Testcontainers starts and removes PostgreSQL. The test is skipped in normal builds.

```bash
mvn -pl understudy-app -am verify -Dtest=CaptureThroughputTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dunderstudy.load.events=10000 -Dunderstudy.load.threads=8
```

The result is printed as one line starting with `Capture throughput on PostgreSQL`.

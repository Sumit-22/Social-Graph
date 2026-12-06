# Performance Tuning

What is actually configured today, what made a measured difference, and what to try next.
Measured results and the test method are in [STRESS_TEST_REPORT.md](STRESS_TEST_REPORT.md).

## Changes that were measured

| Change | Where | Result |
|---|---|---|
| Redis pipelining for the fan-out (one round-trip per post instead of 2 per follower) | `FeedRankerConsumer` | 13.3 → 56 posts/s |
| `post-created` topic with 3 partitions, so `concurrency=3` actually runs 3 consumers | Kafka topic | 56 → 87 posts/s |
| Batch post hydration (`GET /post/batch`) instead of one HTTP call per post | `FeedController`, `PostController` | `GET /feed` 117 → 314 req/s, p99 527 → 210 ms |
| Index on `UserNode.username` | Neo4j | follower lookup +39% throughput, p99 128 → 78 ms |

The Neo4j index is created by the benchmark script; on a fresh database create it once:
```cypher
CREATE INDEX usernode_username IF NOT EXISTS FOR (n:UserNode) ON (n.username);
```

## Current configuration

### Services
| Setting | Value | Where |
|---|---|---|
| Tomcat threads / max connections / accept count | 200 / 10,000 / 100 | user-service only; other services use Spring Boot defaults |
| HikariCP pool | max 20, min idle 5 | user-service; feed-ingestor uses the default (10) |
| Hibernate JDBC batch / fetch size | 20 / 50 | user-service |
| Kafka producer | `acks=all`, idempotent, snappy, `max.in.flight=1`, 3 retries | feed-ingestor |
| Kafka consumer | concurrency 3, `max.poll.records=100`, batch offset commits | feed-ranker |
| Feed size | newest 100 posts per user (no TTL) | feed-ranker |
| Rate limit | 100 requests/minute per client | user-service |

### Infrastructure (`docker-compose.yml`)
| Component | Settings |
|---|---|
| PostgreSQL | `max_connections=200`, `shared_buffers=256MB`, `effective_cache_size=1GB`, `work_mem=4MB` |
| Redis | `maxmemory 2gb`, `allkeys-lru`, AOF on |
| Neo4j | heap 512 MB–1 GB, page cache 512 MB |
| Kafka | single broker, topics auto-created (1 partition by default) |

## Next things to try

- Create `post-created` with ≥3 partitions in code (a `NewTopic` bean) instead of relying on auto-create.
- Size the feed-ingestor Hikari pool explicitly for write load.
- Use a pooled HTTP client (Apache HttpClient 5 or JDK `HttpClient`) with timeouts in feed-api and feed-ranker instead of the default `RestTemplate` factory.
- Cache the JWT signing key and parse each token once per request (it is currently parsed twice).
- Move the per-event INFO logs in feed-ranker to DEBUG.
- Cache follower lists for very active authors, or switch them to pull-on-read (see the roadmap in the README).

## How to measure

```bash
cd backend/socialgraph
bash load-tests/simple/run-benchmark.sh               # full stack, all scenarios
java load-tests/simple/LoadGen.java GET "http://localhost:8081/feed?userId=u{r}&limit=10" 20 30 "" "Authorization:Bearer <TOKEN>"
```

`{r}` is replaced with a random number below `RANGE` (env var, default 1000). LoadGen prints throughput, error rate
and p50/p90/p95/p99/max latency; it runs a 5-second warm-up first (`WARMUP` env var).

Watch for: p99 latency, error rate, Kafka consumer lag (`kafka-consumer-groups.sh --describe --group feed-ranker-group`),
Redis memory (`redis-cli info memory`), and Hikari pool usage (`/actuator/metrics/hikaricp.connections.active`).

A Gatling simulation is also in `load-tests/` (`mvn gatling:test`).

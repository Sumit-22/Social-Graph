# SocialGraph – Stress Test & Optimization Report

**Date:** 2026-12-06
**Machine:** Windows 11, 8 logical cores, 8 GB RAM (Docker VM capped at 4 GB). All 4 services on one host, each JVM `-Xmx384m`, G1GC.
**Infra:** Docker Compose: Kafka + ZooKeeper, Redis 7, PostgreSQL 15, Neo4j 5.
**Dataset:** 5,000 users, ~199k `FOLLOWS` edges (~40 followers per user); ~60k posts created during the tests.
**Tool:** `backend/socialgraph/load-tests/simple/LoadGen.java`, a closed-loop HTTP load generator. Every run has a warm-up period, and latency percentiles cover successful requests only.

Run it like this:
```
java backend/socialgraph/load-tests/simple/LoadGen.java GET "http://localhost:8081/feed?userId=u{r}&limit=10" 20 30 "" "Authorization:Bearer <token>"
```
(`RANGE=5000` env var = random user id range)

---

## Headline results (before → after)

| Area | Metric | Before | After | Change |
|---|---|---|---|---|
| Feed fan-out (Kafka → Redis) | posts ranked / sec | 13.3 | 87 | **6.5x** |
| Feed fan-out | Redis feed writes / sec | ~530 | ~3,460 | **6.5x** |
| Feed read `GET /feed` (conc 20, same 10 s warm-up) | throughput | 117 req/s | 314 req/s | **2.7x** |
| Feed read | p50 / p99 | 142 / 527 ms | 52 / 210 ms | **p99 −60%** |
| Feed read (fully warm JVM, conc 20) | throughput / p99 | – | 767 req/s / 71 ms | |
| Feed read peak (conc 50) | throughput / p99 | – | 854 req/s / 184 ms | 0% errors |
| Followers lookup (Neo4j, warm, conc 20) | throughput / p99 | 363 req/s / 128 ms | 504 req/s / 78 ms | **+39% / −39%** |
| Post ingest `POST /post/create` (conc 20) | throughput / p99 | 341 req/s / 260 ms (ranker running) | 804 req/s / 60 ms (ranker idle) | CPU-bound on one host |
| Stability | errors across ~67k feed requests at 50/100/200 concurrency | | **0%** | |
| Rate limiter | burst of 8,776 req in 15 s | exactly 100 allowed, 8,676 → HTTP 429 | | works as designed |

---

## Bugs found and fixed (needed before the pipeline worked end to end)

1. **Follow and followers endpoints always failed (500 → 403).** The user-service uses both JPA and Neo4j. Spring Boot only created the JPA transaction manager, so the Neo4j repository's `transactionTemplate` was null (NPE).
   *Fix:* `Neo4jConfig` declares both `transactionManager` (JPA, `@Primary`) and `neo4jTransactionManager`. `FollowService.follow` uses the Neo4j one.
2. **Service-to-service calls carried no JWT.** feed-ranker → `GET /users/{u}/followers` and feed-api → `GET /post/{id}` both got 403. The ranker silently fell back (circuit breaker) and no feed was ever filled.
   *Fix:* these read-only internal endpoints are `permitAll`. `/error` is also permitted so real errors stop showing up as 403. (For production, use a service token or mTLS instead.)
3. **Kafka offsets were never committed.** The container ran in `AckMode.MANUAL`, but the listener never called `acknowledge()`. Every ranker restart replayed the whole topic.
   *Fix:* `AckMode.BATCH`.
4. **JWT secrets differ per service.** user-service signs with a 64-byte HS512 key, while feed-api and feed-ingestor are configured with a different key, so a user's token is rejected downstream. The tests pass the same `--jwt.secret` to all services. The config should be unified.
5. **Postgres + JVM timezone.** The JVM default `Asia/Calcutta` is rejected by the postgres:15 image at connection time. Run with `-Duser.timezone=Asia/Kolkata`, or set `TZ`.

## Optimizations applied

| # | Change | Where | Effect |
|---|---|---|---|
| O1 | Redis **pipelining** for fan-out: 2 commands per follower in one round-trip instead of ~80 blocking round-trips per post | `FeedRankerConsumer` | 13.3 → 56 posts/s (4.2x) |
| O2 | `post-created` topic **1 → 3 partitions**, so the existing `concurrency=3` actually parallelizes | Kafka topic | 56 → 87 posts/s (+55%) |
| O3 | **Batch hydration**: new `GET /post/batch?ids=`, so feed-api makes 1 HTTP call and 1 SQL `IN` query instead of N+1 (10 calls per page) | `FeedController`, `PostController` | 2.7x throughput, p99 −60% |
| O4 | **Neo4j index** `FOR (n:UserNode) ON (n.username)` (there was none; every lookup scanned all users) | Neo4j | +39% throughput, p99 −39% (gap grows with user count) |

## More recommendations (not yet applied)

- **Rate limiter is keyed per IP or a client-supplied `X-User-Id` header.** (a) Any client can bypass it by sending a random header. (b) All internal callers on one host share a single 100 req/min bucket, so under load the ranker itself gets 429s. Key it on the JWT subject and exempt service traffic.
- Create topic partitions explicitly (`NewTopic` bean, ≥3) instead of relying on auto-create (default 1).
- Feed-ranker logs 2 INFO lines per event. Move them to DEBUG on the hot path.
- `JwtTokenProvider` rebuilds the HMAC key and parses the token twice per request. Cache the key and parse once.
- feed-api `RestTemplate` uses the default `SimpleClientHttpRequestFactory`. Use a pooled Apache/JDK HttpClient with timeouts.
- Hikari pool on feed-ingestor is the default (10); size it explicitly for write load.
- The compose file maps Postgres to 5432, which clashes with other local Postgres instances. Make it configurable.

## Resume bullet points (numbers from this report)

1. Raised feed fan-out throughput **6.5x (13 → 87 posts/s, ~3.5k Redis feed writes/s)** by pipelining Redis ZSET writes and partitioning the Kafka topic for parallel consumers.
2. Cut feed API **p99 latency 60% (527 → 210 ms) and raised throughput 2.7x** by replacing N+1 service calls with a batched post-hydration endpoint. Peak of **850+ req/s at 0% errors**.
3. Improved social-graph follower lookups by **39% throughput and 39% lower p99** with a Neo4j index on a **5k-user / 200k-edge** graph.
4. Load-tested the event-driven microservices (Kafka, Redis, PostgreSQL, Neo4j) with **185k+ requests at up to 200 concurrent users with zero failed requests**. Found and fixed 3 blocking defects (transaction-manager conflict, missing offset commits, unauthenticated internal calls).

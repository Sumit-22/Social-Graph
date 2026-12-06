# SocialGraph – Real-Time Social Feed Engine

[![CI](https://github.com/Sumit-22/Social-Graph/actions/workflows/ci.yml/badge.svg)](https://github.com/Sumit-22/Social-Graph/actions/workflows/ci.yml) [![Docker](https://github.com/Sumit-22/Social-Graph/actions/workflows/docker.yml/badge.svg)](https://github.com/Sumit-22/Social-Graph/actions/workflows/docker.yml) [![Security](https://github.com/Sumit-22/Social-Graph/actions/workflows/security.yml/badge.svg)](https://github.com/Sumit-22/Social-Graph/actions/workflows/security.yml) [![Benchmark](https://github.com/Sumit-22/Social-Graph/actions/workflows/benchmark.yml/badge.svg)](https://github.com/Sumit-22/Social-Graph/actions/workflows/benchmark.yml)

An event-driven backend for a social feed, built as four Spring Boot microservices.
Users follow each other (graph in **Neo4j**), publish posts (stored in **PostgreSQL**, announced on **Kafka**),
and a ranker fans each post out into every follower's feed (a **Redis** sorted set), which the feed API serves.

## 🎥 Demo Video

📺 **Project Walkthrough & Live Demo** – [▶️ Watch on YouTube](https://youtu.be/zzM7nepLgx4)

---

## Architecture

Clients call each service directly (there is no API gateway).

```mermaid
graph LR
    Client -->|register / login / follow| US["user-service :8080"]
    Client -->|create post| FI["feed-ingestor :8090"]
    Client -->|read feed| FA["feed-api :8081"]

    US --> PG[(PostgreSQL<br/>users)]
    US --> N4J[(Neo4j<br/>follow graph)]

    FI --> PG2[(PostgreSQL<br/>posts)]
    FI -->|PostCreatedEvent| K{{Kafka<br/>post-created}}

    K --> FR["feed-ranker :8100"]
    FR -->|GET followers| US
    FR -->|ZADD feed:user| R[(Redis<br/>sorted sets)]

    FA -->|ZREVRANGE feed:user| R
    FA -->|GET /post/batch| FI
```

| Service | Responsibility | Storage |
|---|---|---|
| **user-service** | Register/login (JWT, BCrypt), follow, follower/following lookups, per-client rate limiting | PostgreSQL (users), Neo4j (`FOLLOWS` graph) |
| **feed-ingestor** | Create posts, publish `PostCreatedEvent` to Kafka, batch post lookup | PostgreSQL (posts) |
| **feed-ranker** | Consume events; for normal authors, score the post per follower and write it into each follower's feed; for big authors, store it once for pull on read | Redis |
| **feed-api** | Read a user's ranked post IDs from Redis, merge in posts from big authors they follow, hydrate them with one batch call, return a paginated feed | – |

### Post → feed flow

```mermaid
sequenceDiagram
    participant C as Client
    participant FI as feed-ingestor
    participant K as Kafka
    participant FR as feed-ranker
    participant US as user-service
    participant R as Redis
    participant FA as feed-api

    C->>FI: POST /post/create
    FI->>FI: save post (PostgreSQL)
    FI->>K: PostCreatedEvent
    K->>FR: consume (one consumer thread per partition, up to 3)
    FR->>US: GET /users/{author}/followers/count
    alt followers <= threshold (push)
        FR->>US: GET /users/{author}/followers/affinity (Neo4j)
        FR->>R: pipelined ZADD feed:{follower} (per-follower score) + trim
    else followers > threshold (pull)
        FR->>R: ZADD posts:{author} + SADD celebrities
    end
    C->>FA: GET /feed?userId=bob
    FA->>R: ZREVRANGE feed:bob (+ posts:{big author} for big authors bob follows)
    FA->>FI: GET /post/batch?ids=...
    FA-->>C: ranked posts
```

### Ranking

```
score    = post time in hours + 12 × affinity
affinity = 0.5 × (author follows the reader back)
         + 0.5 × min(1, accounts both follow / 10)
```

Each follower gets their own score. Affinity comes from the follow graph: user-service returns it for all
of an author's followers in one Cypher query (`GET /users/{author}/followers/affinity`).

- Feeds stay **newest-first**; a post from a close connection (affinity 1.0) ranks as if it were 12 hours newer.
- The score uses the post time, not "now", so a stored score never has to be recomputed.
- Both numbers are configurable: `RANKING_AFFINITY_BOOST_HOURS` (12) and `RANKING_SHARED_FOLLOWING_SATURATION` (10).

Each feed keeps its **100** highest-scored entries (`ZREMRANGEBYRANK`). Re-adding the same post is idempotent (ZSET member).

### Hybrid fan-out (big authors)

Pushing a post into every follower's feed costs one write per follower. For an author with millions of
followers that is too slow, so feed-ranker switches mode by follower count:

| Author | On post (feed-ranker) | On read (feed-api) |
|---|---|---|
| ≤ `FANOUT_CELEBRITY_THRESHOLD` followers (default 10,000) | **Push:** write into each follower's `feed:{follower}` | read `feed:{reader}` |
| > threshold | **Pull:** write once into `posts:{author}`, add author to `celebrities` | also read `posts:{author}` for each big author the reader follows, merge by score |

- Writes per post for a big author drop from O(followers) to **O(1)**.
- If the reader follows no big author (or none exist), a read is still a single `ZREVRANGE`.
- The reader's following list is cached in Redis for `FEED_FOLLOWING_CACHE_SECONDS` (60s). If user-service is down, feed-api serves the push feed only.
- Pulled posts get no affinity boost, because one score is shared by all followers.

---

## Performance

Measured with the bundled load generator ([`load-tests/simple/LoadGen.java`](backend/socialgraph/load-tests/simple/LoadGen.java))
on one laptop (8 cores, 8 GB RAM, every service and database on the same machine), against a seeded graph of
**5,000 users / ~199k follow edges**. Full method and raw numbers: [STRESS_TEST_REPORT.md](STRESS_TEST_REPORT.md).

| Area | Before | After | Change | What changed |
|---|---|---|---|---|
| Feed fan-out (Kafka → Redis) | 13.3 posts/s | **87 posts/s** (~3.5k feed writes/s) | **6.5×** | Redis pipelining + 3 Kafka partitions |
| `GET /feed` throughput (20 users) | 117 req/s | **314 req/s** | **2.7×** | Batch post hydration instead of N+1 HTTP calls |
| `GET /feed` p99 latency | 527 ms | **210 ms** | **−60%** | same |
| Follower lookup (Neo4j) | 363 req/s, p99 128 ms | **504 req/s, p99 78 ms** | +39% / −39% | Index on `UserNode.username` |
| Feed peak (50 users) | – | **854 req/s**, p99 184 ms | 0% errors | |
| Overall | 185k+ requests, up to 200 concurrent users | | **0 failed requests** | |

The same benchmark runs in CI on every push to `main` ([benchmark.yml](.github/workflows/benchmark.yml));
each run publishes its results table in the GitHub Actions job summary.

---

## Reliability

- **Kafka retries + dead-letter topic:** `@RetryableTopic` makes up to 3 attempts per event with exponential backoff, then routes it to `post-created-dlt`.
- **Circuit breaker + retry** (Resilience4j) around the follower lookup from feed-ranker to user-service.
- **Offset commits** after each processed batch, so a restart resumes instead of replaying the topic.
- **Bounded feeds:** each feed is capped at 100 entries, so Redis memory per user is bounded.

## Security

- JWT (HS512) on all non-public endpoints; passwords hashed with BCrypt.
- Rate limiting in user-service: 100 requests/minute per client (Bucket4j).
- Read-only endpoints used between services (`GET /users/*/followers`, `GET /post/*`) are open; see limitations.

## Observability

- Spring Boot Actuator health and metrics on every service.
- Prometheus metrics endpoint (`/actuator/prometheus`) on user-service and feed-ranker; `monitoring/prometheus.yml` has scrape targets.
- Prometheus and Grafana containers are in `docker-compose.yml`; no Grafana dashboards are bundled yet.

## CI/CD (GitHub Actions)

| Workflow | What it does |
|---|---|
| [CI – Build & Test](.github/workflows/ci.yml) | Builds and tests the 4 services in parallel on Linux, then builds on Windows and macOS |
| [Docker Images](.github/workflows/docker.yml) | Builds 4 images; pushes to GitHub Container Registry from `main` |
| [Security Scan](.github/workflows/security.yml) | Trivy dependency scan + CodeQL, on push and weekly |
| [Performance Benchmark](.github/workflows/benchmark.yml) | Starts the full stack on the runner, seeds the graph, runs the load tests |

---

## Run it locally

Requirements: Docker, Java 17, Maven.

```bash
cd backend/socialgraph

# 1. Infrastructure
docker compose up -d zookeeper kafka redis postgres neo4j

# 2. Build
for s in user-service feed-ingestor feed-ranker feed-api; do (cd $s && mvn -q -DskipTests package); done

# 3. Start the services (one shared JWT secret, at least 64 bytes; services refuse to start without it)
export JWT_SECRET=$(openssl rand -base64 64 | tr -d '\n')
for s in user-service feed-ingestor feed-ranker feed-api; do
  java -jar $s/target/$s-0.0.1.jar &
done
```

Or run the full benchmark end to end: `bash load-tests/simple/run-benchmark.sh`.

### Tests

```bash
cd backend/socialgraph/feed-ranker && mvn test   # same for each service
```

| Kind | Where | What it checks |
|---|---|---|
| Unit | all services | JWT, auth and post controllers, ranking formula, feed merge logic |
| Integration ([Testcontainers](https://testcontainers.com/)) | `feed-ranker` `PostToFeedIntegrationTest` | A post event on a **real Kafka** reaches **real Redis**: pushed into each follower's feed with their own affinity score, or stored once for a big author |
| Integration (Testcontainers) | `feed-api` `FeedServiceRedisIntegrationTest` | Reading a feed from **real Redis**: score order, pagination, merging big-author posts, following-list cache |

Integration tests need Docker; without it they are skipped. CI runs them on every push.

### Configuration

All settings come from environment variables; see [`backend/socialgraph/.env.example`](backend/socialgraph/.env.example).
Only `JWT_SECRET` is required. The rest default to the local Docker setup above.

| Variable | Used by | Default |
|---|---|---|
| `JWT_SECRET` | user-service, feed-ingestor, feed-api | **required**, ≥ 64 bytes |
| `POSTGRES_URL`, `POSTGRES_USER`, `POSTGRES_PASSWORD` | user-service, feed-ingestor | `jdbc:postgresql://localhost:5432/socialdb`, `pguser`, `pgpass` |
| `NEO4J_URI`, `NEO4J_USER`, `NEO4J_PASSWORD` | user-service | `bolt://localhost:7687`, `neo4j`, `neo4jpass` |
| `KAFKA_BOOTSTRAP_SERVERS` | feed-ingestor, feed-ranker | `localhost:9092` |
| `REDIS_HOST`, `REDIS_PORT` | feed-ranker, feed-api | `localhost`, `6379` |
| `USER_SERVICE_URL` | feed-ranker, feed-api | `http://localhost:8080` |
| `RANKING_AFFINITY_BOOST_HOURS`, `RANKING_SHARED_FOLLOWING_SATURATION` | feed-ranker | `12`, `10` |
| `FANOUT_CELEBRITY_THRESHOLD` | feed-ranker | `10000` |
| `FEED_FOLLOWING_CACHE_SECONDS` | feed-api | `60` |
| `FEED_INGESTOR_URL` | feed-api | `http://localhost:8090` |
| `CORS_ALLOWED_ORIGINS` | user-service, feed-ingestor, feed-api | `http://localhost:3000,http://localhost:8080` |

### API

| Method | Endpoint | Service | Auth |
|---|---|---|---|
| POST | `/auth/register`, `/auth/login` | user-service | – |
| POST | `/users/{from}/follow/{to}` | user-service | JWT |
| GET | `/users/{username}/followers`, `/following` | user-service | – |
| GET | `/users/{username}/followers/affinity`, `/followers/count` (used by feed-ranker) | user-service | – |
| POST | `/post/create` | feed-ingestor | JWT |
| GET | `/post/{id}`, `/post/batch?ids=1,2,3` | feed-ingestor | – |
| GET | `/feed?userId={username}&page=1&limit=10` | feed-api | JWT |

Swagger UI: `http://localhost:8080/swagger-ui.html` (user-service), `http://localhost:8081/swagger-ui.html` (feed-api).

---

## Known limitations & roadmap

- [x] **Affinity score:** per-follower, from the follow graph (mutual follow + shared following).
- [ ] **Interaction signals:** add likes/replies to affinity once the app records them.
- [x] **Celebrity problem:** hybrid fan-out; authors above a follower threshold are pulled on read instead of pushed.
- [x] **Configuration:** service URLs, credentials and the JWT secret come from environment variables; one shared secret, checked at startup.
- [ ] **Service-to-service auth:** internal read endpoints are open; replace with a service token or mTLS.
- [ ] **Rate limiter** keys on client IP or the `X-User-Id` header, which a client can set; key it on the JWT subject instead.
- [ ] **Feed access:** feed-api checks that the caller is authenticated, but not that `userId` is the caller.
- [x] **Tests:** Testcontainers integration tests for the post → feed flow (real Kafka + Redis).
- [ ] **Observability:** no API gateway, distributed tracing, or log aggregation yet.

## Repository layout

```
backend/socialgraph/
  user-service/  feed-ingestor/  feed-ranker/  feed-api/   Spring Boot services
  load-tests/simple/      LoadGen.java + run-benchmark.sh
  load-tests/             Gatling simulation
  monitoring/             Prometheus config
  docker-compose.yml      Kafka, ZooKeeper, Redis, PostgreSQL, Neo4j, Prometheus, Grafana
app/, lib/, scripts/      Next.js helper page and sample-data generator (public/data)
STRESS_TEST_REPORT.md     Load-test method, results and findings
```

## Tech stack

Java 17 · Spring Boot 3.3 · Spring Kafka · Spring Data JPA / Neo4j / Redis · Resilience4j · Bucket4j · JJWT ·
Kafka · Redis 7 · PostgreSQL 15 · Neo4j 5 · Docker Compose · GitHub Actions · Prometheus

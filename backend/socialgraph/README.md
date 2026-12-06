# SocialGraph backend

Four Spring Boot services plus the infrastructure they need:

| Service | Port | Role | Storage |
|---|---|---|---|
| user-service | 8080 | Auth (JWT), follow graph, follower lookups | PostgreSQL, Neo4j |
| feed-ingestor | 8090 | Create posts, publish to Kafka, batch post lookup | PostgreSQL |
| feed-ranker | 8100 | Consume post events, fan out into followers' feeds (big authors: stored once, pulled on read) | Redis |
| feed-api | 8081 | Serve ranked feeds from Redis, hydrated from feed-ingestor | – |

## Quick start (from this folder)

```bash
docker compose up -d zookeeper kafka redis postgres neo4j
for s in user-service feed-ingestor feed-ranker feed-api; do (cd $s && mvn -q -DskipTests package); done

export JWT_SECRET=$(openssl rand -base64 64 | tr -d '\n')   # required, shared by all services
for s in user-service feed-ingestor feed-ranker feed-api; do java -jar $s/target/$s-0.0.1.jar & done
```

All other settings (database, Kafka, Redis, service URLs, CORS) default to the Docker setup and can be
overridden with the environment variables in [.env.example](.env.example).

Flow: register → `POST /users/{follower}/follow/{author}` → `POST /post/create` → `GET /feed?userId={follower}`.

- Step-by-step guide with example requests: [../../COMPLETE_SETUP_GUIDE.md](../../COMPLETE_SETUP_GUIDE.md)
- Docker details and troubleshooting: [../../DOCKER_SETUP.md](../../DOCKER_SETUP.md)
- Load testing: `bash load-tests/simple/run-benchmark.sh`; results in [../../STRESS_TEST_REPORT.md](../../STRESS_TEST_REPORT.md)

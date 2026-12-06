# Docker Setup & Troubleshooting Guide

The 4 Spring Boot services run on the host (`java -jar`); Docker Compose runs the infrastructure.
All commands below run from `backend/socialgraph`. For the full walkthrough see [COMPLETE_SETUP_GUIDE.md](COMPLETE_SETUP_GUIDE.md).

## What's in `docker-compose.yml`

| Container | Port(s) | Needed by the services? | Notes |
|---|---|---|---|
| zookeeper | 2181 | yes (Kafka) | |
| kafka | 9092 | yes | Advertises `localhost:9092`, so services on the host connect to `localhost:9092` |
| redis | 6379 | yes | `maxmemory 2gb`, `allkeys-lru`, AOF on |
| postgres | 5432 | yes | `pguser` / `pgpass`, database `socialdb` |
| neo4j | 7474 (browser), 7687 (bolt) | yes | `neo4j` / `neo4jpass` |
| prometheus | 9090 | no | Scrape config in `monitoring/prometheus.yml` |
| grafana | 3001 | no | `admin` / `admin`, no dashboards bundled |
| jaeger | 16686 | no | Services do not export traces yet |
| elasticsearch, kibana | 9200, 5601 | no | Services do not ship logs yet |

## Quick start

```bash
# Infrastructure the services need
docker compose up -d zookeeper kafka redis postgres neo4j

# Or everything, including the optional observability containers
bash scripts/startup.sh

# Check
bash scripts/health-check.sh
```

Then start the services with one shared JWT secret (required, at least 64 bytes). Every other setting
defaults to this Docker setup; see `.env.example` for the full list.

```bash
export JWT_SECRET=$(openssl rand -base64 64 | tr -d '\n')
for s in user-service feed-ingestor feed-ranker feed-api; do
  java -jar $s/target/$s-0.0.1.jar &
done
```

## Ports reference

| Service | Port | URL |
|---|---|---|
| user-service | 8080 | http://localhost:8080/swagger-ui.html |
| feed-api | 8081 | http://localhost:8081/swagger-ui.html |
| feed-ingestor | 8090 | http://localhost:8090/actuator/health |
| feed-ranker | 8100 | http://localhost:8100/actuator/health |
| Neo4j Browser | 7474 | http://localhost:7474 |
| Prometheus | 9090 | http://localhost:9090 |
| Grafana | 3001 | http://localhost:3001 |

---

## Troubleshooting

### Kafka exits right after start ("still starting up, cannot shut down")
ZooKeeper wasn't ready yet. Restart them in order:
```bash
docker compose up -d zookeeper
docker compose logs -f zookeeper      # wait until it's serving
docker compose up -d kafka
```

### "Connection refused" to Kafka from a service
Services run on the host, and the broker advertises `localhost:9092`, so `spring.kafka.bootstrap-servers: localhost:9092`
(the default in every `application.yml`) is correct. Use `kafka:9092` only if you run the services inside the compose network.

### Port already allocated (5432, 6379, ...)
Another container or a local install is using it.
```bash
docker ps --format '{{.Names}} {{.Ports}}'   # find the container
# Windows: netstat -ano | findstr :5432      macOS/Linux: lsof -i :5432
```
Stop the other one, or remap the port in `docker-compose.yml` (e.g. `"5440:5432"`) and set
`POSTGRES_URL=jdbc:postgresql://127.0.0.1:5440/socialdb` for user-service and feed-ingestor.

### `FATAL: invalid value for parameter "TimeZone": "Asia/Calcutta"`
The JVM's default zone ID is rejected by the postgres:15 image. Run Java with `-Duser.timezone=Asia/Kolkata`
(or set `JAVA_TOOL_OPTIONS=-Duser.timezone=Asia/Kolkata`).

### Postgres / Redis / Neo4j checks
```bash
docker compose exec postgres psql -U pguser -d socialdb -c "select count(*) from posts"
docker compose exec redis redis-cli ping
docker compose exec neo4j cypher-shell -u neo4j -p neo4jpass "MATCH (n:UserNode) RETURN count(n)"
```

### Prometheus shows targets as DOWN
`monitoring/prometheus.yml` points at `localhost:808x`, which inside the Prometheus container is the container itself.
For services running on the host, change the targets to `host.docker.internal:8080` etc. Only user-service and
feed-ranker include the Prometheus registry, so only they expose `/actuator/prometheus`.

### Docker Desktop (Windows) fails with "Inference manager ... dockerInference: The file cannot be accessed by the system"
Quit Docker Desktop, rename `%LOCALAPPDATA%\Docker\run` to `run.old`, start Docker again. No factory reset needed.

### Out of memory
Docker Desktop → Settings → Resources → give it at least 4 GB (Neo4j alone is configured for up to 1.5 GB).

---

## Useful commands

```bash
docker compose ps                                  # status
docker compose logs -f kafka                       # follow one container's logs
docker compose restart kafka                       # restart one container
docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --describe --topic post-created
docker compose exec kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --describe --group feed-ranker-group
docker stats                                       # resource usage
docker compose down                                # stop
docker compose down -v                             # stop and delete all data
```

The `post-created` topic is auto-created with **1 partition**, which limits feed-ranker to one consumer.
Create it with 3 partitions before the first post for parallel ranking:
```bash
docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 \
  --create --if-not-exists --topic post-created --partitions 3 --replication-factor 1
```

#!/usr/bin/env bash
# End-to-end performance benchmark for SocialGraph.
# Run from backend/socialgraph. Needs Docker, Java 17 and Maven.
#   DURATION  seconds per scenario (default 30)
#   CONC      concurrent virtual users (default 20)
#   USERS     seeded users in the graph (default 5000)
#   FOLLOWS   follows per user (default 40)
set -euo pipefail

DURATION=${DURATION:-30}
CONC=${CONC:-20}
USERS=${USERS:-5000}
FOLLOWS=${FOLLOWS:-40}
OUT=bench-out
SECRET=benchmark-secret-key-that-is-long-enough-for-hs512-signing-0123456789abcdef
mkdir -p "$OUT/logs"
RESULTS="$OUT/results.txt"
: > "$RESULTS"
SUMMARY=${GITHUB_STEP_SUMMARY:-$OUT/summary.md}

log() { echo "[$(date +%H:%M:%S)] $*"; }
now_ms() { date +%s%3N; }
cypher() { docker compose exec -T neo4j cypher-shell -u neo4j -p neo4jpass "$1"; }
wait_http() { # url timeout_s
  for _ in $(seq 1 "$2"); do curl -sf -o /dev/null "$1" && return 0; sleep 1; done
  echo "timeout waiting for $1" >&2; return 1
}

# ---------------------------------------------------------------- infra
log "Starting infrastructure"
docker compose up -d zookeeper kafka redis postgres neo4j

log "Building services"
for s in user-service feed-ingestor feed-ranker feed-api; do
  (cd "$s" && mvn -B -q -ntp -DskipTests package)
done
javac -d "$OUT" load-tests/simple/LoadGen.java

log "Waiting for Postgres / Neo4j / Kafka"
for _ in $(seq 1 90); do docker compose exec -T postgres pg_isready -U pguser >/dev/null 2>&1 && break; sleep 2; done
for _ in $(seq 1 90); do cypher "RETURN 1;" >/dev/null 2>&1 && break; sleep 2; done
for _ in $(seq 1 60); do
  docker compose exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 \
    --create --if-not-exists --topic post-created --partitions 3 --replication-factor 1 >/dev/null 2>&1 && break
  sleep 2
done

# ---------------------------------------------------------------- services
COMMON="--jwt.secret=$SECRET --spring.data.redis.host=localhost --management.tracing.enabled=false --rate-limit.requests-per-minute=100000000"
start() { # service port
  nohup java -Xms256m -Xmx512m -XX:+UseG1GC -jar "$1/target/$1-0.0.1.jar" $COMMON \
    > "$OUT/logs/$1.log" 2>&1 &
}
log "Starting services"
start user-service; start feed-ingestor; start feed-ranker; start feed-api
for p in 8080 8090 8100 8081; do wait_http "http://localhost:$p/actuator/health" 240; done
log "All services healthy"

# ---------------------------------------------------------------- seed
log "Seeding graph: $USERS users x $FOLLOWS follows"
cypher "CREATE INDEX usernode_username IF NOT EXISTS FOR (n:UserNode) ON (n.username);"
cypher "UNWIND range(0,$((USERS-1))) AS i MERGE (:UserNode {username:'u'+i});"
cypher "MATCH (n:UserNode) WHERE n.username STARTS WITH 'u' WITH collect(n) AS ns
        UNWIND ns AS a WITH a, ns UNWIND range(1,$FOLLOWS) AS j
        WITH a, ns[toInteger(rand()*size(ns))] AS b WHERE a <> b MERGE (a)-[:FOLLOWS]->(b);"
EDGES=$(cypher "MATCH ()-[r:FOLLOWS]->() RETURN count(r);" | tail -1)

CREDS='{"username":"bench-user","password":"password123"}'
# Register on a fresh DB, fall back to login when the user already exists.
RESP=$(curl -sf -X POST localhost:8080/auth/register -H 'Content-Type: application/json' -d "$CREDS" \
  || curl -sf -X POST localhost:8080/auth/login -H 'Content-Type: application/json' -d "$CREDS")
TOKEN=$(echo "$RESP" | sed -E 's/.*"token":"([^"]+)".*/\1/')
AUTH="Authorization:Bearer $TOKEN"

run() { # label args...
  log "Scenario: $1"; local label=$1; shift
  RANGE=$USERS java -cp "$OUT" LoadGen "$@" | sed "s/^RESULT/RESULT scenario=$label/" | tee -a "$RESULTS"
}

# ---------------------------------------------------------------- scenarios
run followers GET "http://localhost:8080/users/u{r}/followers" "$CONC" "$DURATION"

# Ingest, then measure how long the ranker needs to fan everything out.
before=$(grep -c 'Processing post event' "$OUT/logs/feed-ranker.log" || true)
posts_before=$(docker compose exec -T postgres psql -U pguser -d socialdb -tAc 'select count(*) from posts' | tr -d '[:space:]')
t0=$(now_ms)
run ingest POST "http://localhost:8090/post/create" "$CONC" "$DURATION" \
  '{"authorId":"u{r}","content":"bench post {u}"}' "$AUTH"
POSTS=$(( $(docker compose exec -T postgres psql -U pguser -d socialdb -tAc 'select count(*) from posts' | tr -d '[:space:]') - posts_before ))
for _ in $(seq 1 600); do
  done_n=$(( $(grep -c 'Processing post event' "$OUT/logs/feed-ranker.log" || true) - before ))
  [ "$done_n" -ge "$POSTS" ] && break; sleep 1
done
t1=$(now_ms)
FANOUT_RATE=$(awk -v n="$done_n" -v ms="$((t1 - t0))" 'BEGIN{printf "%.1f", n/(ms/1000)}')
echo "RESULT scenario=fanout posts=$POSTS processed=$done_n seconds=$(( (t1-t0)/1000 )) posts_per_sec=$FANOUT_RATE" | tee -a "$RESULTS"

run feed GET "http://localhost:8081/feed?userId=u{r}&limit=10" "$CONC" "$DURATION" "" "$AUTH"
run feed_peak GET "http://localhost:8081/feed?userId=u{r}&limit=10" $((CONC * 5 / 2)) "$DURATION" "" "$AUTH"
run login POST "http://localhost:8080/auth/login" "$CONC" "$DURATION" \
  '{"username":"bench-user","password":"password123"}'

# ---------------------------------------------------------------- summary
field() { grep "scenario=$1 " "$RESULTS" | sed -E "s/.* $2=([^ ]+).*/\1/"; }
{
  echo "## SocialGraph performance benchmark"
  echo
  echo "Graph: **$USERS users, $EDGES follow edges** · $CONC virtual users · ${DURATION}s per scenario · commit \`${GITHUB_SHA:-local}\`"
  echo
  echo "| Scenario | Concurrency | Throughput (req/s) | p50 | p95 | p99 | Error rate |"
  echo "|---|---|---|---|---|---|---|"
  for s in followers ingest feed feed_peak login; do
    echo "| $s | $(field $s conc) | $(field $s rps) | $(field $s p50) | $(field $s p95) | $(field $s p99) | $(field $s errRate) |"
  done
  echo
  echo "**Kafka → Redis fan-out:** $done_n / $POSTS posts ranked in $(( (t1-t0)/1000 ))s → **$FANOUT_RATE posts/s**"
} >> "$SUMMARY"
cat "$SUMMARY"

# Fail the job if any scenario returned errors.
if grep -E 'scenario=(followers|ingest|feed|feed_peak|login) ' "$RESULTS" | grep -vq 'errRate=0.00%'; then
  log "Errors detected"; exit 1
fi

# SocialGraph – Complete Step-by-Step Setup Guide

Ye guide local machine pe pura stack chalane ke liye hai: infrastructure Docker mein, 4 Spring Boot services seedhe Java se.
Short version chahiye to [README](README.md#run-it-locally) dekho.

---

## Prerequisites

| Tool | Version | Check |
|---|---|---|
| Docker Desktop (Compose v2) | 20.10+ | `docker --version` aur `docker compose version` |
| Java (JDK) | 17 | `java -version` |
| Maven | 3.8+ | `mvn --version` |
| Git | any | `git --version` |

Docker Desktop ko kam se kam **4 GB memory** do (Settings → Resources).

---

## Step 1: Code clone karo

```bash
git clone https://github.com/Sumit-22/Social-Graph.git
cd Social-Graph/backend/socialgraph
```

Aage ke saare commands `backend/socialgraph` folder se chalenge.

---

## Step 2: Infrastructure start karo (2–3 minutes)

Services ko sirf ye 5 containers chahiye:

```bash
docker compose up -d zookeeper kafka redis postgres neo4j
docker compose ps
```

Ya script use karo (ye Prometheus, Grafana, Jaeger, Elasticsearch, Kibana bhi start karti hai, jo optional hain):

```bash
bash scripts/startup.sh
```

Neo4j ko healthy hone mein ~30–60 seconds lagte hain. Check karo:

```bash
bash scripts/health-check.sh
```

---

## Step 3: Services build karo

```bash
for s in user-service feed-ingestor feed-ranker feed-api; do (cd $s && mvn -q -DskipTests package); done
```

---

## Step 4: Services start karo

### Ek zaroori baat: JWT_SECRET

Saari settings environment variables se aati hain (list: `backend/socialgraph/.env.example`).
Local Docker setup ke liye sirf **ek** variable zaroori hai: `JWT_SECRET`. Teeno services (user-service,
feed-ingestor, feed-api) isi ek secret se token sign/verify karti hain, isliye har terminal mein **same** value set karo.
Ye set nahi hai to service start hi nahi hogi.

**Mac/Linux (bash):**
```bash
export JWT_SECRET=change-me-to-a-random-string-of-at-least-64-characters-for-hs512-signing!!
```

**Windows (PowerShell):**
```powershell
$env:JWT_SECRET = "change-me-to-a-random-string-of-at-least-64-characters-for-hs512-signing!!"
```

> Secret kam se kam **64 bytes** ka hona chahiye (HS512). Asli deployment mein random value use karo:
> `openssl rand -base64 64`.

### 4 terminals, har ek mein ek service

| Terminal | Command | Port |
|---|---|---|
| 1 | `java -jar user-service/target/user-service-0.0.1.jar` | 8080 |
| 2 | `java -jar feed-ingestor/target/feed-ingestor-0.0.1.jar` | 8090 |
| 3 | `java -jar feed-ranker/target/feed-ranker-0.0.1.jar` | 8100 |
| 4 | `java -jar feed-api/target/feed-api-0.0.1.jar` | 8081 |

(IDE se chalana ho to har run configuration mein upar wale 2 environment variables daal do.)

Har service ready hone pe log mein `Started ...Application in N seconds` aata hai. Check:

```bash
for p in 8080 8090 8100 8081; do curl -s localhost:$p/actuator/health; echo; done
```

Sabka jawab `{"status":"UP"}` hona chahiye.

---

## Step 5: End-to-end flow test karo

### 5.1 Do users register karo
```bash
curl -s -X POST localhost:8080/auth/register -H "Content-Type: application/json" \
  -d '{"username":"alice","password":"password123"}'

curl -s -X POST localhost:8080/auth/register -H "Content-Type: application/json" \
  -d '{"username":"bob","password":"password123"}'
```

Response (dono ke liye):
```json
{"token":"eyJhbGciOiJIUzUxMiJ9...","refreshToken":"eyJ...","userId":"9f1c...","username":"alice"}
```

`token` save karo. Password kam se kam 6 characters ka hona chahiye. Same username dobara register karoge to `409` aayega,
tab `/auth/login` use karo (same body).

### 5.2 Bob, Alice ko follow kare
```bash
curl -s -X POST localhost:8080/users/bob/follow/alice -H "Authorization: Bearer <TOKEN>"
```
```json
{"status":"success","message":"Successfully followed alice"}
```

Check karo: `curl -s localhost:8080/users/alice/followers` → `["bob"]`

### 5.3 Alice post kare
`authorId` body mein dena zaroori hai (warna `400`):
```bash
curl -s -X POST localhost:8090/post/create -H "Authorization: Bearer <TOKEN>" \
  -H "Content-Type: application/json" -d '{"authorId":"alice","content":"Hello World!"}'
```
```json
{"id":1,"authorId":"alice","content":"Hello World!","timestamp":1796497299656}
```

### 5.4 1–2 second ruko, phir Bob ki feed dekho
```bash
curl -s "localhost:8081/feed?userId=bob&limit=10" -H "Authorization: Bearer <TOKEN>"
```
```json
[{"id":1,"authorId":"alice","content":"Hello World!","timestamp":1796497299656}]
```

Ye mila to Kafka → ranker → Redis → feed-api pura chain kaam kar raha hai. 🎉

Redis mein seedha dekhna ho:
```bash
docker compose exec redis redis-cli zrange feed:bob 0 -1 withscores
```

Score = post ka time (hours mein) + affinity boost (max 12 hours). Agar alice bhi bob ko follow karti hai
(mutual follow) ya dono same logon ko follow karte hain, to alice ki posts bob ki feed mein upar aayengi.
Dekhna ho: `curl localhost:8080/users/alice/followers/affinity`

**Bade authors (celebrity):** jinke followers `FANOUT_CELEBRITY_THRESHOLD` (default 10000) se zyada hain,
unki post har follower ki feed mein nahi likhi jaati. Post ek hi baar `posts:{author}` mein jaati hai, aur
feed-api padhte waqt use feed mein mila deta hai. Local test ke liye feed-ranker ko chhota threshold do:
`export FANOUT_CELEBRITY_THRESHOLD=2`

---

## Step 6: Useful UIs

| UI | URL | Login |
|---|---|---|
| Swagger – user-service | http://localhost:8080/swagger-ui.html | – |
| Swagger – feed-api | http://localhost:8081/swagger-ui.html | – |
| Neo4j Browser (follow graph) | http://localhost:7474 | neo4j / neo4jpass |
| Prometheus | http://localhost:9090 | – |
| Grafana | http://localhost:3001 | admin / admin |

Note:
- Prometheus metrics abhi sirf user-service aur feed-ranker expose karte hain. `monitoring/prometheus.yml` ke targets `localhost` pe hain;
  Prometheus Docker ke andar chal raha hai, isliye host pe chal rahi services scrape karne ke liye target ko `host.docker.internal` karna padega.
- Grafana mein koi dashboard bundled nahi hai; Prometheus data source (`http://prometheus:9090`) khud add karo.
- Jaeger aur Kibana containers compose mein hain, lekin services abhi traces ya logs wahan nahi bhejti.

---

## Step 7: Load test / benchmark (optional)

Pura stack start karke 5,000 users ka graph seed karta hai aur saare load tests chalata hai:

```bash
bash load-tests/simple/run-benchmark.sh
```

Settings env vars se: `DURATION` (default 30s), `CONC` (20 users), `USERS` (5000), `FOLLOWS` (40).
Results `bench-out/results.txt` aur `bench-out/summary.md` mein aate hain. Pehle se chal rahi services band kar do (port clash).

Ek endpoint pe manual load:
```bash
java load-tests/simple/LoadGen.java GET "http://localhost:8081/feed?userId=bob&limit=10" 20 30 "" "Authorization:Bearer <TOKEN>"
# args: METHOD URL concurrency durationSeconds [body] [Header:value ...]
```

Results aur optimizations ki detail: [STRESS_TEST_REPORT.md](STRESS_TEST_REPORT.md).

---

## Troubleshooting

### `FATAL: invalid value for parameter "TimeZone": "Asia/Calcutta"`
JVM ka default timezone naam Postgres 15 image accept nahi karti. Service ko ye option ke saath chalao:
```bash
java -Duser.timezone=Asia/Kolkata -jar user-service/target/user-service-0.0.1.jar
```
Ya ek baar `JAVA_TOOL_OPTIONS=-Duser.timezone=Asia/Kolkata` set kar do.

### Port 5432 already in use
Koi aur Postgres (local install ya doosra container) 5432 pe hai. Ya to use band karo, ya compose mein port badlo
(`"5440:5432"`) aur services ko batao:
```bash
export POSTGRES_URL=jdbc:postgresql://127.0.0.1:5440/socialdb
```

### Service start hote hi `JWT_SECRET must be set to at least 64 bytes` error
Us terminal mein `JWT_SECRET` set nahi hai ya 64 bytes se chhota hai. Step 4 dekho.

### Login kaam karta hai par feed-ingestor / feed-api `403` deta hai
Terminals mein `JWT_SECRET` ki value alag-alag hai. Har terminal mein **same** value set karo.

### Feed khaali `[]` aati hai
- Follow sahi direction mein kiya? `/users/{follower}/follow/{author}`.
- feed-ranker chal raha hai? Uske log mein `Processing post event` dikhna chahiye.
- Redis kisi aur host pe hai? To feed-ranker aur feed-api dono ko `REDIS_HOST` do.

### user-service `429 Too Many Requests`
Rate limit 100 requests/minute per client hai. Testing ke liye badhao:
```bash
java -jar user-service/target/user-service-0.0.1.jar --rate-limit.requests-per-minute=100000
```

### Kafka connection refused
Services host pe chalti hain aur Kafka `localhost:9092` advertise karta hai, isliye `localhost:9092` hi sahi hai.
Kafka kabhi ZooKeeper se pehle start ho ke gir jaata hai:
```bash
docker compose restart zookeeper kafka
```

### Docker Desktop: "Inference manager ... dockerInference: The file cannot be accessed by the system"
Docker band karo, `%LOCALAPPDATA%\Docker\run` folder ka naam badal do (`run.old`), Docker dubara start karo.
Factory reset ki zaroorat nahi.

### Saaf shuruaat (saara data delete)
```bash
docker compose down -v
```

---
name: deploy-rocketmq
description: "Deploy RocketMQ Studio and open-source RocketMQ. Trigger when the user asks to deploy Studio, deploy Studio to a remote/test machine, update a remote Studio, deploy a standalone open-source RocketMQ cluster, deploy RocketMQ test clients, or set up a Studio test cluster. Three modes share one pipeline: pack the source locally, copy it to the target host, build images and start services there."
---

# Deploy RocketMQ Studio / open-source RocketMQ

Three deployment modes, all following the same pipeline:

> **Pack the source into a tar.gz locally -> copy it to the target host -> build images
> and start services on the target host.** Builds always run on the target host and
> reuse its local caches (Maven `~/.m2`, docker layer cache); no image relay.

| Mode | Scenario |
|------|----------|
| A. Studio on a target host | Deploy this project (server + web + mysql) to a remote Linux machine, access via browser |
| B. Standalone open-source RocketMQ | Deploy a clean open-source cluster (nameserver + two brokers + proxy) on the target host, no test clients |
| C. RocketMQ test clients | Mode B cluster + producer/consumer containers sending/receiving at 1 TPS with trace, for Studio debugging |

> Mode A can be run end-to-end with `deploy/deploy.sh`; modes B/C follow the manual steps below.

## Prerequisites (target host)

- `docker` with `docker compose` installed.
- SSH key/certificate access to the target host (passwordless login; verify with
  `ssh -o BatchMode=yes <user>@<host> whoami`). Confirm the login method with the user
  when it is not set up.
- Target host locale must be `en_US.UTF-8`: `export LANG=en_US.UTF-8`. Temporary within
  an SSH session; append to `~/.bashrc` or `/etc/profile.d/` to persist. Verify with
  `ssh <user>@<host> 'echo $LANG'`.
- Open the required ports: mode A needs the web port (default 6789); modes B/C need
  9876, 10909, 10911, 10912, 20909, 20911, 20912, 8080, 8081 for cross-host access.

### Mainland China network notes (optional)

Hosts in mainland China often cannot reach Docker Hub / Maven Central / npmjs directly:

- Install docker from the Aliyun mirror:
  `dnf config-manager --add-repo=https://mirrors.aliyun.com/docker-ce/linux/centos/docker-ce.repo`;
  on Alibaba Cloud Linux 3 run `sed -i 's#$releasever#8#g' /etc/yum.repos.d/docker-ce.repo`
  first (releasever=3 has no matching directory).
- Configure `registry-mirrors` in `/etc/docker/daemon.json` (any working mirror site),
  then `systemctl enable --now docker`. Required for pulling base images such as
  mysql:8.0 / dragonwell.
- Maven mirror: see mode A step 2. npm mirror: the web Dockerfile already uses
  `registry.npmmirror.com`.

---

## Mode A: deploy Studio to a target host

> One-shot script: `deploy/deploy.sh [all|server|web]` implements this whole mode
> (pack -> transfer -> build on target -> compose up -> actuator/health verification);
> configure `REMOTE_HOST` etc. in `deploy/.env`. Prefer the script for repeat deploys;
> the manual steps below are for first-time initialization and troubleshooting.

### Core principles

- **Compile the backend on the target host**: reuse the host's `~/.m2/repository` cache
  for fast incremental builds.
- **Check the Maven mirror first on hosts in mainland China** (step 2), otherwise
  dependency downloads are extremely slow or fail.
- Default `STUDIO_AUTH_LOGIN_REQUIRED=false` (login-free) for convenience; set `true`
  and configure the admin account, then rebuild the server, to enable login.

### 1. Initialize the deploy directory and .env (first time only)

```bash
SSH="ssh <user>@<host>"
$SSH bash -s <<'EOF'
mkdir -p /opt/rocketmq-studio
docker network inspect rocketmq_net >/dev/null 2>&1 || docker network create rocketmq_net
cat > /opt/rocketmq-studio/.env <<'ENV'
TZ=Asia/Shanghai
MYSQL_ROOT_PASSWORD=rocketmq
STUDIO_AUTH_LOGIN_REQUIRED=false
STUDIO_AUTH_ADMIN_USERNAME=admin
STUDIO_AUTH_ADMIN_PASSWORD=rocketmq
RMQ_LLM_TOKEN=
RMQ_ANTHROPIC_BASE_URL=
ENV
chmod 600 /opt/rocketmq-studio/.env
EOF
```

- `MYSQL_ROOT_PASSWORD` is used by compose for both mysql and the server's
  `SPRING_DATASOURCE_PASSWORD`; keep them consistent.
- compose declares the `rocketmq` network as external (name `rocketmq_net`); `up` fails
  if it does not exist, so create it first.

### 2. Check and configure the Maven Aliyun mirror (mainland China hosts)

The backend JAR is compiled in a maven container mounting the host's `~/.m2`; the
mirror configuration comes from the host's `~/.m2/settings.xml`. Check first:

```bash
$SSH 'grep -q "maven.aliyun.com" ~/.m2/settings.xml 2>/dev/null && echo OK || echo MISSING'
```

On `MISSING`, write it on the target host (if a settings.xml already exists, merge the
mirror into `<mirrors>` instead of overwriting the whole file):

```bash
$SSH 'mkdir -p ~/.m2 && cat > ~/.m2/settings.xml <<'"'"'XML'"'"'
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">
  <mirrors>
    <mirror>
      <id>aliyun</id>
      <mirrorOf>central</mirrorOf>
      <url>https://maven.aliyun.com/repository/public</url>
    </mirror>
  </mirrors>
</settings>
XML'
```

### 3. Pack the source locally and copy it to the target host

```bash
cd <repo root>
# rmqctl, LICENSE and NOTICE have to travel with the package: the server image is built with the
# repository root as its context, and the rmqctl stage of server/Dockerfile copies all three.
# deploy/.env is per-environment and rmqctl/bin is a local build artifact, so both stay out.
tar czf /tmp/src.tar.gz \
  --exclude='web/node_modules' --exclude='web/dist' --exclude='server/target' \
  --exclude='deploy/.env' --exclude='rmqctl/bin' \
  LICENSE NOTICE server web deploy rmqctl
scp /tmp/src.tar.gz <user>@<host>:/opt/rocketmq-studio/
$SSH 'cd /opt/rocketmq-studio && rm -rf server web deploy rmqctl LICENSE NOTICE && tar xzf src.tar.gz && rm src.tar.gz'
```

### 4. Compile the backend and build images on the target host

Compile the JAR reusing the host's `~/.m2` cache, then build the image with the
Dockerfile's `runtime-prebuilt` target (do not use the default multi-stage build
target — it downloads dependencies from scratch inside Docker and cannot use the host
cache). **The build context is the repository root, not `server/`**: the rmqctl stage
of the Dockerfile needs `COPY rmqctl/` and the root `LICENSE NOTICE`, so the image
ships `/usr/local/bin/rmqctl` (the AI backend starts the MCP server via `rmqctl mcp stdio`):

```bash
$SSH 'cd /opt/rocketmq-studio && \
  docker run --rm -e HOME=/tmp \
    -v $PWD/server:/app -v $HOME/.m2:/maven-cache -w /app \
    maven:3.9.16-eclipse-temurin-21 \
    mvn -B -ntp -s /maven-cache/settings.xml -Dmaven.repo.local=/maven-cache/repository package -DskipTests && \
  docker build --target runtime-prebuilt -f server/Dockerfile -t rocketmq-server:latest .'
```

- If the target host has no `~/.m2/settings.xml` (overseas hosts usually need no
  mirror), drop `-s /maven-cache/settings.xml`.
- The maven base image itself must be pulled too; mainland China hosts rely on the
  registry-mirrors from the prerequisites.

Build the web image (the footer "build <short-commit>" is injected via `VITE_GIT_COMMIT`;
take the current git short commit first):

```bash
$SSH 'cd /opt/rocketmq-studio && \
  docker build --build-arg VITE_GIT_COMMIT=$(git rev-parse --short HEAD 2>/dev/null || echo dev) -t rocketmq-web:latest web/'
```

### 5. Start and verify

```bash
$SSH 'cd /opt/rocketmq-studio && docker compose --env-file .env -f deploy/docker-compose.yml up -d'

# Success when all three containers are healthy
$SSH 'docker ps'
$SSH 'docker exec rocketmq-server curl -fsS http://localhost:8888/actuator/health'
curl -s -o /dev/null -w 'web %{http_code}\n' http://<host>:6789/
```

### 6. Redeploy after code changes

Repeat steps 3 -> 5. Notes:

- mysql data lives in the separate `mysql-data` volume; rebuilding server/web does not
  touch it. **Never `down -v`.**
- Server-only changes: recompile the server (first half of step 4) and
  `docker compose ... up -d rocketmq-server`.

### Optional: inject demo data

`deploy/mysql/upgrade-demo-instance.sql` / `upgrade-demo-acl.sql` inject demo
instances / ACL. After importing, backfill the vendor column or `/api/instances`
returns 500 (the demo SQL predates the vendor feature):

```bash
$SSH 'docker exec rocketmq-studio-mysql mysql -uroot -procketmq rocketmq \
  -e "UPDATE rmq_instance SET vendor=\"APACHE\" WHERE vendor IS NULL OR vendor=\"\";"'
```

---

## Mode B: standalone open-source RocketMQ (clean cluster)

Deploy an open-source RocketMQ cluster on the target host (NameServer + two Brokers +
Proxy, cluster name `rocketmq-studio`, message trace enabled on the brokers), without
producer/consumer test clients, for any client or Studio to connect. The deployment
assets live in the repository's `deploy/rocketmq/` directory.

### 1. Pack locally and copy to the target host

```bash
SSH="ssh <user>@<host>"
tar czf /tmp/rocketmq-deploy.tar.gz -C deploy rocketmq
scp /tmp/rocketmq-deploy.tar.gz <user>@<host>:/tmp/
$SSH 'mkdir -p /opt/rocketmq && rm -rf /opt/rocketmq/rocketmq && \
  tar xzf /tmp/rocketmq-deploy.tar.gz -C /opt/rocketmq && rm /tmp/rocketmq-deploy.tar.gz'
```

### 2. Build images on the target host

```bash
$SSH 'cd /opt/rocketmq/rocketmq && ./build.sh'
```

- `build.sh` detects the location automatically: mainland China switches to Aliyun
  apt/Maven mirrors, elsewhere the default sources are used.
- The Dockerfile is multi-stage: the builder stage runs
  `git clone --depth 1 -b rocketmq-all-5.5.0 https://github.com/apache/rocketmq.git`
  then `mvn -Prelease-all -DskipTests clean install`; the runtime stage keeps only the
  `bin/ conf/ lib/` artifacts, on the `alibabadragonwell/dragonwell:17-anolis` base
  image (yum-based, fast to pull in mainland China).
- The build stage needs access to github.com; if the clone is slow or fails on
  mainland China hosts, switch the source with `--build-arg ROCKETMQ_REPO=<mirror repo>`.
- First build takes 10-20 minutes. The default pins the released tag (aligned with
  `rocketmq.version` in `server/pom.xml`); to change the version use
  `./build.sh --build-arg ROCKETMQ_BRANCH=rocketmq-all-5.5.1` and update the image tag
  in `docker-compose.yml` accordingly. An unreleased branch can be used with
  `ROCKETMQ_BRANCH=develop` (local troubleshooting only — do not pin develop back into
  the repository).

### 3. Start (core services only)

```bash
$SSH 'docker network inspect rocketmq_net >/dev/null 2>&1 || docker network create rocketmq_net'
$SSH 'cd /opt/rocketmq/rocketmq && docker compose up -d nameserver broker-0 broker-1 proxy'
```

- broker-0 listens on 10909/10911/10912; broker-1 sets `listenPort=20911` in
  broker-1.conf and listens on 20909/20911/20912 directly (fast/ha ports derive as
  -2/+1); container and host ports map 1:1.
- Heap size is controlled via the `JAVA_OPT_EXT` environment variable (the open-source
  startup scripts append it to the JVM arguments, overriding the built-in large-heap
  defaults) — suitable for small-memory hosts.

### 4. Verify

```bash
$SSH 'cd /opt/rocketmq/rocketmq && docker compose ps'
$SSH 'cd /opt/rocketmq/rocketmq && \
  docker compose exec -T nameserver sh bin/mqadmin clusterList -n rmq-nameserver:9876'
```

Pass criterion: clusterList shows both `rocketmq-studio-0` and `rocketmq-studio-1`
under the `rocketmq-studio` cluster with `#ACTIVATED=true`.

### 5. Network access

- **Same host as Studio**: both sides share the `rocketmq_net` network; the Studio
  server container connects via `rmq-nameserver:9876` (compose default
  `STUDIO_ROCKETMQ_NAMESRV_ADDR=rmq-nameserver:9876`, overridable in `.env`).
- **Cross-host access**: `brokerIP1=broker-{0,1}` is only reachable inside the container
  network; for host/other-machine access set `brokerIP1=<target host IP>` in
  `conf/broker-{0,1}.conf` and restart the brokers, and open ports
  9876, 10909, 10911, 10912, 20909, 20911, 20912, 8080, 8081.
- The proxy exposes remoting 8080 / gRPC 8081 endpoints, with topic message-type
  validation disabled (`enableTopicMessageTypeCheck=false`, so auto-created topics of
  type UNSPECIFIED do not reject sends).

---

## Mode C: RocketMQ test clients

Deploy the mode B cluster plus Producer / Consumer containers that continuously
send/receive at 1 TPS and report traces, for RocketMQ Studio debugging.

### 1. Prepare and build

Same as mode B steps 1 -> 3, but start all services (including producer/consumer):

```bash
$SSH 'cd /opt/rocketmq/rocketmq && docker compose up -d'
```

Producer / consumer services (container names carry the `rmq-` prefix):

| Service | Description |
|---------|-------------|
| producer | Compiles and runs `clients/TraceProducer.java`, sends to `StudioTest` at 1 TPS (key `studio-key-<n>`), `enableMsgTrace=true`, straight to `rmq-nameserver:9876` |
| consumer | Compiles and runs `clients/TraceConsumer.java`, push-consumes `StudioTest`, `enableMsgTrace=true`, straight to `rmq-nameserver:9876` |

Producer / consumer compile on the fly with the JDK + `lib/*` dependencies shipped in
the runtime image; no extra build needed.

### 2. Verify

```bash
# Send/receive logs: producer logs one SEND_OK per second, consumer consumes accordingly
$SSH 'docker logs -f --tail 50 rmq-producer'

# Traces are persisted (data in RMQ_SYS_TRACE_TOPIC means the trace chain works)
$SSH 'cd /opt/rocketmq/rocketmq && docker compose exec -T broker-0 \
  sh bin/mqadmin consumeMessage -n rmq-nameserver:9876 -t RMQ_SYS_TRACE_TOPIC -c 5'
```

Pass criteria: on top of mode B's clusterList criterion, the producer keeps logging
`SEND_OK` and trace data can be consumed from `RMQ_SYS_TRACE_TOPIC`.

### 3. Cleanup

```bash
$SSH 'cd /opt/rocketmq/rocketmq && docker compose down -v'
```

---

## Enabling ACL 2.0 on the demo cluster

Recipe for the `apache/rocketmq:5.5.0` image (verified):

- Besides `authenticationEnabled=true` and `authorizationEnabled=true`, broker.conf must
  explicitly set the four provider class names: `authenticationProvider` /
  `authenticationMetadataProvider` / `authorizationProvider` /
  `authorizationMetadataProvider`. The image defaults them to empty; flipping only the
  two switches fails with `The authenticationMetadataProvider is not configured` — even
  mqadmin cannot create the first user.
- Seed the first Super account with
  `initAuthenticationUser={"username":...,"password":...,"userType":"Super"}` (a **User
  object as JSON**). Use the same AK/SK pair as Studio's admin credentials (in
  `/opt/rocketmq-studio/.env`, `SPRING_APPLICATION_JSON` ->
  `studio.cluster.admin.credentials.<adminCredentialRef>`), otherwise Studio's own admin
  channel is rejected as soon as ACL is enabled. Remove these lines and restart to
  revert after verification.
- ACL 2.0 resources must carry the type prefix: `Topic:<name>` / `Group:<name>`, with
  `*` for the cluster domain. A bare name parses as a null resource and the whole
  account write fails with `CODE: 16 The resource is null`.

---

## Common mqadmin queries

All commands below are verified; run them inside any cluster container (examples use
the nameserver). For remote execution wrap them in
`ssh <user>@<host> 'cd /opt/rocketmq/rocketmq && docker compose exec -T ...'`.
msgId / key can be taken from the producer log: `send #16 SEND_OK <msgId> key=studio-key-16`.

### Cluster status: clusterList

```bash
docker compose exec nameserver sh bin/mqadmin clusterList -n rmq-nameserver:9876
```

Shows each broker's address, version, InTPS/OutTPS (~1.0 steady state with the 1 TPS
test clients), disk watermark, etc. `#ACTIVATED=true` means the broker heartbeat is normal.

### Exact message lookup by msgId: queryMsgByUniqueKey

```bash
docker compose exec nameserver sh bin/mqadmin queryMsgByUniqueKey \
  -n rmq-nameserver:9876 -t StudioTest -i <msgId>
```

- `-i` takes the client msgId (the UNIQ_KEY, the one in the producer log).
- Prints Topic, Tags, Keys, Queue, Born/Store time and host, Properties (including
  `TRACE_ON=true`); the body is written to `/tmp/rocketmq/msgbodys/` for inspection.

### Message trace: queryMsgTraceById

```bash
docker compose exec nameserver sh bin/mqadmin queryMsgTraceById \
  -n rmq-nameserver:9876 -i <msgId>
```

- Retrieves the message's trace from `RMQ_SYS_TRACE_TOPIC`: Pub (send) and Sub
  (consume) records with consumer group, client address, duration, success.
- Traces are reported asynchronously in batches by the client; wait a few seconds
  after sending. Pub without Sub means the consume trace has not been reported yet or
  consumption has not happened.

### Message lookup by business key: queryMsgByKey

```bash
docker compose exec nameserver sh bin/mqadmin queryMsgByKey \
  -n rmq-nameserver:9876 -t StudioTest -k studio-key-16
```

- Relies on the index built by `msg.setKeys(...)` at send time (the test producer sets
  `studio-key-<n>`); returns matching msgId, Queue, Offset.
- With the msgId, dig further via `queryMsgByUniqueKey` / `queryMsgTraceById`.

## Known pitfalls / FAQ

- **Producer logs route-not-found / type-validation failures right after startup**
  (mode C): broker registration and topic auto-creation take a few seconds; the send
  loop plus `restart: on-failure` retries automatically — just wait.
- **Host clients cannot reach the brokers**: `brokerIP1=broker-{0,1}` is only reachable
  inside the container network; for direct access change `brokerIP1` in
  `conf/broker-{0,1}.conf` (`127.0.0.1` for the same host, the machine IP across hosts)
  and restart. If the Studio backend runs in another compose network, share the same
  docker network (`rocketmq_net`).
- **Slow or failing clone during the build**: confirm github.com is reachable, or switch
  the source with `--build-arg ROCKETMQ_REPO=<mirror repo>`; for slow Maven use
  `./build.sh`, which switches to the Aliyun mirror automatically.
- **compose reports the external network missing**: run `docker network create rocketmq_net` first.
- **clusterList shows only some brokers (nameserver name-resolution ambiguity)**:
  symptom — clusterList shows `rocketmq-studio-0` but not `-1`, while the missing
  broker's own log keeps printing `Registering current broker to name server completed.
  TargetHost=nameserver:9876` and the nameserver has no registration record for it.
  Root cause: `rocketmq_net` is an **external shared network**; if another stack on the
  same host attaches to it with a compose service also named `nameserver`, Docker DNS
  resolves `nameserver` to **multiple A records**, and which nameserver each broker
  registers with depends on resolution order — brokers appear missing at random.
  Diagnose:
  ```bash
  docker exec rmq-broker-1 getent hosts nameserver     # two lines means this pitfall
  docker network inspect rocketmq_net --format '{{range .Containers}}{{.Name}}={{.IPv4Address}} {{end}}'
  ```
  Fix: always use the **unique container name `rmq-nameserver:9876`** in configuration,
  never the service name `nameserver:9876` (4 files, 7 places: the 4 `NAMESRV_ADDR`
  entries in `docker-compose.yml` — broker-0 / broker-1 / producer / consumer — plus
  `namesrvAddr` in `conf/broker-0.conf`, `conf/broker-1.conf` and `conf/rmq-proxy.json`);
  then `docker compose up -d --force-recreate nameserver broker-0 broker-1 proxy`.
  Side effect: the other nameserver's route table temporarily **lists your brokers**
  (cross-pollution); no action needed — entries expire ~120s after heartbeats stop.
- **Base-image pull timeouts / 403 on the target host**: configure registry-mirrors in
  `/etc/docker/daemon.json` and restart docker.
- **Public Docker Hub mirrors all unavailable**: the dragonwell base image can be
  pulled from the vendor registry instead:
  `docker pull dragonwell-registry.cn-hangzhou.cr.aliyuncs.com/dragonwell/dragonwell:17-anolis`
  (then `docker tag` it to the name the Dockerfile expects). If
  `maven:3.9.16-eclipse-temurin-21` cannot be pulled, install Maven inside a dragonwell
  container and compile there:
  ```bash
  docker run --rm -e HOME=/tmp -v $PWD/server:/app -v $HOME/.m2:/maven-cache -w /app \
    alibabadragonwell/dragonwell:21 sh -c '
      export JAVA_HOME=$(dirname $(dirname $(readlink -f $(command -v java))))
      curl -fsSL https://mirrors.aliyun.com/apache/maven/maven-3/3.9.16/binaries/apache-maven-3.9.16-bin.tar.gz | tar xz -C /opt
      export PATH=/opt/apache-maven-3.9.16/bin:$PATH
      mvn -B -ntp -s /maven-cache/settings.xml -Dmaven.repo.local=/maven-cache/repository package -DskipTests'
  ```
  Alternatively build a wrapper image from a local dragonwell image + a host Maven
  distribution (`FROM alibabadragonwell/dragonwell:21` + `COPY apache-maven-* /opt/maven`
  + symlink `mvn`), and set `MAVEN_IMAGE=<wrapper image>` in `deploy/.env` for deploy.sh.
- **Maven container artifacts owned by root**: the maven container runs as root by
  default, so `server/target/` files belong to root and a later `rm -rf` fails with
  Permission denied. deploy.sh already passes `--user $(id -u):$(id -g)`; pass the same
  when running maven containers manually.
- **Web build `npm ci` hangs / `tsc: not found`**: hosts in mainland China cannot reach
  `registry.npmjs.org`; the web Dockerfile already uses
  `npm ci --registry=https://registry.npmmirror.com` — add the flag manually on older
  Dockerfiles.
- **Slow Maven distribution download**: `archive.apache.org` is often only a few KB/s
  in mainland China; download from
  `https://mirrors.aliyun.com/apache/maven/maven-3/<version>/binaries/apache-maven-<version>-bin.tar.gz`
  instead.
- **Target host already has images with the same name** (e.g. `apache-rocketmq:5.5.0`,
  `mysql:8.0` left by a previous deploy): skip the build and `docker compose up -d`
  directly; check with `docker images` first.
- **Broker storage on emptyDir**: if the broker store volume is emptyDir (no PVC, as in
  some Helm chart setups), restarting a broker Pod wipes all messages and topic /
  subscription configuration. Recreate the configuration through Studio
  (`POST /api/topics/create`, `POST /api/groups/create` write it back to the broker)
  before resuming tests.
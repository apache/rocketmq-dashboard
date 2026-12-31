#!/usr/bin/env bash
# Licensed to the Apache Software Foundation (ASF) under one or more
# contributor license agreements.  See the NOTICE file distributed with
# this work for additional information regarding copyright ownership.
# The ASF licenses this file to You under the Apache License, Version 2.0
# (the "License"); you may not use this file except in compliance with
# the License.  You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

# Full dead-letter chain regression: create topic/group -> send 3 messages via Studio
# -> an always-failing consumer retries them into the DLQ -> visible through the Studio
# DLQ API -> resend -> cleanup. Names carry a timestamp; a trap guarantees cleanup.
# Requires a deploy-rocketmq mode B/C cluster on the target host (container network
# rocketmq_net + image apache-rocketmq:5.5.0).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SKILL_DIR="$(dirname "$SCRIPT_DIR")"
E2E_DIR="${E2E_DIR:-$SCRIPT_DIR/../../../../e2e-tests}"
: "${SSH_TARGET:?need: export SSH_TARGET=<user>@<host> before running}"
SSH="ssh -o BatchMode=yes $SSH_TARGET"
NAMESRV="${NAMESRV:-rmq-nameserver:9876}"
RMQ_IMAGE="${RMQ_IMAGE:-apache-rocketmq:5.5.0}"
REMOTE_DIR="${REMOTE_DIR:-/opt/e2e-dlq}"

cd "$E2E_DIR"
[[ -f .env ]] || { echo "FAIL missing $E2E_DIR/.env"; exit 1; }
set -a; source .env; set +a
export E2E_DIR

TS="$(date +%s)"
export TOPIC="E2EDlq_$TS" GROUP="E2EDlqGid_$TS" CONTAINER="rmq-e2e-failing-$TS"

api() {  # python snippets on stdin can use session / BASE / INSTANCE (already logged in)
  python3 "$SCRIPT_DIR/_studio_client.py"
}

cleanup() {
  echo "-- cleanup --"
  $SSH "docker rm -f $CONTAINER >/dev/null 2>&1" || true
  api <<'PY' || true
import os
for path, key in (("/api/groups/delete", "name"), ("/api/topics/delete", "name")):
    name = os.environ["GROUP"] if "groups" in path else os.environ["TOPIC"]
    body = session.post(f"{BASE}{path}", json={"instanceId": INSTANCE, key: name}, timeout=30).json()
    print(f"  delete {name} -> {body.get('code')}")
PY
}
trap cleanup EXIT

echo "== 1. create topic/group and send 3 messages =="
api <<'PY'
import os
topic, group = os.environ["TOPIC"], os.environ["GROUP"]
body = session.post(f"{BASE}/api/topics/create", json={
    "instanceId": INSTANCE, "name": topic, "type": "NORMAL", "remark": "dlq regression"}, timeout=30).json()
assert body.get("code") == 200, f"create topic: {body}"
body = session.post(f"{BASE}/api/groups/create", json={
    "instanceId": INSTANCE, "name": group, "consumeType": "CLUSTERING",
    "subscriptionMode": "Push"}, timeout=30).json()
assert body.get("code") == 200, f"create group: {body}"
ids = []
for i in range(3):
    sent = session.post(f"{BASE}/api/topics/send", json={
        "instanceId": INSTANCE, "topic": topic, "tag": "dlq", "key": f"dlq-key-{i}",
        "body": f"dlq regression {i}"}, timeout=30).json()
    assert sent.get("code") == 200, f"send {i}: {sent}"
    ids.append(sent["data"]["msgId"])
print(f"  topic={topic} group={group} msgIds={ids}")
PY

echo "== 2. start the always-failing consumer (maxReconsumeTimes=2, ~40s to DLQ) =="
$SSH "mkdir -p $REMOTE_DIR"
scp -q "$SKILL_DIR/assets/FailingConsumer.java" "$SSH_TARGET:$REMOTE_DIR/"
$SSH "docker run -d --name $CONTAINER --network rocketmq_net -v $REMOTE_DIR:/clients:ro \
  -e NAMESRV_ADDR=$NAMESRV -e TOPIC=$TOPIC -e GROUP=$GROUP -e MAX_RECONSUME_TIMES=2 \
  $RMQ_IMAGE sh -c 'javac -encoding UTF-8 -cp \"lib/*\" -d /tmp/fc /clients/FailingConsumer.java && java -cp \"lib/*:/tmp/fc\" FailingConsumer'" >/dev/null
sleep 5
$SSH "docker logs $CONTAINER 2>&1 | tail -2"

echo "== 3. wait for 3 messages in the DLQ (up to 240s) =="
api <<'PY'
import os, time
group = os.environ["GROUP"]
deadline = time.time() + 240
count = 0
while time.time() < deadline:
    page = session.get(f"{BASE}/api/dlq", params={
        "instanceId": INSTANCE, "search": group, "page": 1, "pageSize": 20}, timeout=30).json()
    items = (page.get("data") or {}).get("items") or []
    hit = next((x for x in items if x.get("groupName") == group), None)
    if hit and hit.get("messageCount", 0) >= 3:
        count = hit["messageCount"]
        print(f"  DLQ group={group} messageCount={count} retryCount={hit.get('retryCount')} status={hit.get('status')}")
        break
    time.sleep(10)
assert count >= 3, f"DLQ did not accumulate 3 messages within 240s (last count={count})"
PY

echo "== 4. resend and confirm the consumer receives again =="
before=$($SSH "docker logs $CONTAINER 2>&1 | grep -c fail-consume" || true)
api <<'PY'
import os, time
now = int(time.time() * 1000)
body = session.post(f"{BASE}/api/dlq/resend", json={
    "instanceId": INSTANCE, "groupName": os.environ["GROUP"],
    "startTime": now - 3600_000, "endTime": now + 3600_000}, timeout=60).json()
assert body.get("code") == 200, f"resend: {body}"
result = body.get("data") or {}
print(f"  resend -> {result}")
# A 200 only means the request was accepted: PARTIAL and scanIncomplete also return
# 200, and even SUCCESS may describe fewer than the 3 messages this round sent.
# Only a complete resend of all 3 counts as a pass.
expected = {"outcome": "SUCCESS", "matched": 3, "resent": 3, "failed": 0}
actual = {key: result.get(key) for key in expected}
scan_incomplete = bool(result.get("scanIncomplete", False))
failed_queues = result.get("failedQueueCount", 0) or 0
if actual != expected or scan_incomplete or failed_queues:
    raise SystemExit(
        f"FAIL resend incomplete: {actual}, scanIncomplete={scan_incomplete}, "
        f"failedQueueCount={failed_queues}")
PY
sleep 15
after=$($SSH "docker logs $CONTAINER 2>&1 | grep -c fail-consume" || true)
echo "  fail-consume count $before -> $after"
[[ "$after" -gt "$before" ]] || { echo "FAIL consumer did not receive the resent messages"; exit 1; }

echo "PASS dead-letter chain: send -> retry -> DLQ -> resend all verified"
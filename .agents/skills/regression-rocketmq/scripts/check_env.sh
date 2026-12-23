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

# Regression environment check: Studio reachable and login works, docker open-source
# cluster, Kubernetes cluster (only when kubectl is configured), e2e dependencies.
# Read-only; missing items are only reported, see SKILL.md for how to fix them.
set -uo pipefail

: "${SSH_TARGET:?need: export SSH_TARGET=<user>@<host> before running}"
SSH="ssh -o BatchMode=yes -o ConnectTimeout=8 $SSH_TARGET"
: "${STUDIO_URL:?need: export STUDIO_URL=http://<host>:6789 before running}"
K8S_NS="${K8S_NS:-rocketmq}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
E2E_DIR="${E2E_DIR:-$SCRIPT_DIR/../../../../e2e-tests}"

echo "== studio =="
echo "web HTTP $(curl -s -o /dev/null -w '%{http_code}' --max-time 10 "$STUDIO_URL/" 2>/dev/null || echo 000)"
if [[ -n "${STUDIO_USERNAME:-}" && -n "${STUDIO_PASSWORD:-}" ]]; then
  curl -s --max-time 10 -X POST "$STUDIO_URL/api/auth/login" -H 'Content-Type: application/json' \
    -d "{\"username\":\"$STUDIO_USERNAME\",\"password\":\"$STUDIO_PASSWORD\"}" \
    | head -c 120 | sed 's/^/login: /' ; echo
else
  echo "login: STUDIO_USERNAME/STUDIO_PASSWORD not set (export them from e2e-tests/.env first)"
fi

echo "== docker open-source cluster (deploy-rocketmq mode B/C) =="
$SSH 'docker ps --format "{{.Names}}\t{{.Status}}" | grep "^rmq-" || echo "(no rmq-* containers: start a cluster with deploy-rocketmq mode C)"' 2>/dev/null

echo "== kubernetes cluster (only checked when kubectl is configured) =="
if command -v kubectl >/dev/null 2>&1 && kubectl config current-context >/dev/null 2>&1; then
  echo "context: $(kubectl config current-context)"
  kubectl -n "$K8S_NS" get pods 2>/dev/null \
    || echo "(namespace $K8S_NS not found: deploy a RocketMQ cluster with the community Helm chart, or skip)"
else
  echo "no kubectl or no usable context: skipping the kubernetes cluster, this round covers the docker cluster only"
fi

echo "== e2e dependencies =="
echo "e2e dir: $E2E_DIR"
[[ -f "$E2E_DIR/.env" ]] && echo ".env: present" || echo ".env: missing (cp env.example .env and fill in values)"
python3 -c 'import pytest, requests, dotenv; print("python deps: ok")' 2>/dev/null \
  || echo "python deps: missing (pip install -r requirements.txt)"
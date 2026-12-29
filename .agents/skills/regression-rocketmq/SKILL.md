---
name: regression-rocketmq
description: "Real-environment regression for RocketMQ Studio. Trigger when the user asks to regress Studio, run the full Studio functional tests, verify dead-letter / send-receive / trace, validate before a release, or says regression-rocketmq. Flow: environment check -> start or verify an open-source cluster with deploy-rocketmq (optionally a Kubernetes cluster when kubectl is configured) -> clean leftovers -> run the e2e suite -> full dead-letter chain -> send/receive and trace spot checks -> write a report."
---

# RocketMQ Studio real-environment regression

Functional regression against a **real deployment** of Studio plus a real RocketMQ
cluster: the API layer runs the in-repo `e2e-tests/` suite, dead-letter / send-receive /
trace go through the real broker-side chain, and a report is written at the end.
No mocks.

## Flow

1. **Environment check**: `set -a; source e2e-tests/.env; set +a` (repo root), then run
   `scripts/check_env.sh`. Fix what it reports:
   - Studio unreachable / login fails -> check the `.env` credentials, or redeploy with
     deploy-rocketmq mode A;
   - no `rmq-*` containers -> start a cluster with **deploy-rocketmq mode C** (share the
     `rocketmq_net` network when Studio runs on the same host);
   - `kubectl` has a context but the `K8S_NS` namespace is missing -> deploy a RocketMQ
     cluster with the community Helm chart and register it in Studio, or skip the
     Kubernetes part and note that in the report. No kubectl configured -> skip.
2. **Clean leftovers**: `scripts/clean_leftovers.py` (a crashed earlier round leaves
   alert rules / topics / groups behind, making this round's create cases return 409).
   `run_e2e.sh` already includes this step.
3. **e2e suite**: `scripts/run_e2e.sh` (default `-m "not cloud"`; pass `'-m cloud'` for
   cloud instances, `''` for everything). When a case fails, run it alone first and read
   the message: 409 / "id is required" usually means leftovers or the suite lagging the
   API (compare the server controller DTOs); 404 usually means a renamed route (grep
   `@RequestMapping`). Only failures outside these two classes are product regressions.
4. **Full dead-letter chain**: `scripts/dlq_check.sh`, about 2 minutes (concurrent-consume
   retry ladder 10s/30s, `MAX_RECONSUME_TIMES=2`). It creates its own topic/group, sends
   3 messages, starts an always-failing consumer, waits for 3 messages in the DLQ,
   resends and confirms the consumer receives again, and a trap deletes the topic/group
   at the end. `scripts/dlq_check_test.sh` verifies the resend verdict logic with stubs
   (no broker or remote host needed).
5. **Send/receive and trace spot checks**: the API side is covered by e2e
   `test_messages.py` (send, msgId/key/time query, trace); on the broker side check
   `mqadmin clusterList` (both brokers `#ACTIVATED=true`, In/Out TPS ~ the load rate)
   and `queryMsgTraceById` (both Pub and Sub present) — commands in the deploy-rocketmq
   skill, "Common mqadmin queries".
6. **Browser spot check (optional)**: sweep the key pages with a headless browser — no
   `GMT` suffix, no zero-width progress bars, time cells not truncated, filter bars not
   wrapping. **Before measuring widths, confirm the headless environment has CJK fonts**
   (`fc-list :lang=zh`); tofu glyphs measure narrower than real Chinese text, and column
   widths derived from them clip in a real browser.
7. **Report**: write `report-<YYYYmmdd-HHMMSS>.md` locally, covering: environment
   (Studio commit / cluster shape), e2e pass count, dead-letter verdict, broker spot
   checks, open issues.

## Pass criteria

- e2e `not cloud` all green;
- `dlq_check.sh` prints `PASS dead-letter chain...`;
- `clusterList` shows both brokers ACTIVATED, and in mode C the producer keeps logging
  `SEND_OK`;
- no failing items in the browser spot check (only required when it was run).

## Known pitfalls

- When the deployment enables login (`STUDIO_AUTH_LOGIN_REQUIRED=true`), e2e logs in
  with `STUDIO_USERNAME` / `STUDIO_PASSWORD` from `.env` and keeps the session cookie;
  leave both empty for login-free deployments.
- The alert-rule delete API takes an **id** (`DeleteAlertRuleDTO`); deleting by name
  returns 400 and old tests did not assert it, so cleanup fails silently and the next
  round's create returns 409 "same evaluation conditions already exists".
- `/api/dashboard/overview` and `/api/dashboard/metrics` do not exist; the real routes
  are `GET /api/dashboard?instanceId=` and `GET /api/metrics/grafana/dashboards`.
- The dead-letter chain needs a **push consumer connected straight to the nameserver**
  plus `RECONSUME_LATER` plus `setMaxReconsumeTimes`; pop consumption through the proxy
  does not produce `%RETRY%` topics and its DLQ behavior differs.
- Cleanup must delete the group before the topic: a leftover `%DLQ%<group>` pollutes
  the next round's DLQ list and count assertions.

## Resources

- `scripts/check_env.sh` — environment check (read-only)
- `scripts/clean_leftovers.py` — clean leftover e2e / regression resources
- `scripts/run_e2e.sh` — clean leftovers + run the pytest suite
- `scripts/dlq_check.sh` — full dead-letter chain (with cleanup)
- `scripts/dlq_check_test.sh` — stubbed tests for the resend verdict
- `assets/FailingConsumer.java` — always-failing push consumer, compiled and run on the
  target host with the cluster image
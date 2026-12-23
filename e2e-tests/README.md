# RocketMQ Studio E2E API Tests

Pure API-level end-to-end tests (pytest + requests) that run against a real Studio
deployment and verify backend behavior over HTTP. No browser required.

## Quick start

```bash
cd e2e-tests

# Install dependencies
pip install -r requirements.txt

# Configure the target environment
cp env.example .env
# Edit .env: STUDIO_URL, instance IDs, optional login credentials

# Run all tests
pytest

# Critical path only (fast health check of a deployment)
pytest -m smoke

# Open-source instance only (skip cloud cases)
pytest -m "not cloud"

# Cloud instance only
pytest -m cloud
```

## Layout

```
e2e-tests/
├── pytest.ini              # pytest config and marker definitions
├── conftest.py             # shared fixtures (client, instances, temp resources)
├── test_instances.py       # instance list, import, delete
├── test_topics.py          # topic CRUD, route, consumers
├── test_groups.py          # group CRUD, consumer progress, subscriptions
├── test_messages.py        # send, query by msgId/key/time, trace
├── test_alerts.py          # alert rules, notification channels, dashboard
├── test_resource_model.py  # uniqueness domain, slot ownership, binding immutability
├── env.example             # configuration template
└── requirements.txt        # Python dependencies
```

## Coverage

| Module | Cases | What is verified |
|--------|-------|------------------|
| Instances | 6 | list, field validation, sort order, cloud import idempotency, region names, delete validation |
| Topics | 8 | create, list/search, duplicate create, delete verification, missing fields, route, consumers, cloud instance |
| Groups | 7 | create, list/search, delete verification, missing fields, consumer progress, subscriptions, cloud instance |
| Messages | 7 | send, msgId query, key query, time-range query, trace, missing fields, invalid instance |
| Alerts | 6 | rule list, create/delete, notification channels, dashboard overview/metrics |
| Resource model | 6 | cross-domain same-name coexistence, foreign-instance slot rejection, slot release after delete, owner re-create upsert, nameserver required, binding immutability |

## Markers

| Marker | Meaning |
|--------|---------|
| `smoke` | critical path, fast check that a deployment is healthy |
| `opensource` | targets the open-source RocketMQ instance only |
| `cloud` | targets a cloud instance only (auto-skipped when `CLOUD_INSTANCE_ID` is unset) |

## Design principles

1. **Pure API tests**: everything is verified over the HTTP REST API, no browser.
2. **Automatic cleanup**: fixture teardown deletes temporary topics/groups/rules.
3. **Idempotent**: repeated runs leave no dirty data behind.
4. **Environment-agnostic**: the target deployment is configured through `.env`;
   the same suite runs against any deployment.
5. **Graceful skips**: cloud and second-instance cases skip when not configured.

The `regression-rocketmq` skill in `.agents/skills/` drives this suite as part of a
full real-environment regression (environment check, leftovers cleanup, dead-letter
chain, trace spot checks).
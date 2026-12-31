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

"""Shared fixtures for RocketMQ Studio E2E API tests."""

import os
import time
from pathlib import Path

import pytest
import requests
from dotenv import load_dotenv

# Load .env from this directory
_env_path = Path(__file__).parent / ".env"
if _env_path.exists():
    load_dotenv(_env_path)


# --- Configuration ---

STUDIO_URL = os.getenv("STUDIO_URL", "http://localhost:6789")
OPEN_SOURCE_INSTANCE_ID = os.getenv("OPEN_SOURCE_INSTANCE_ID", "open-source-local")
OPEN_SOURCE_TOPIC = os.getenv("OPEN_SOURCE_TOPIC", "StudioTest")
CLOUD_INSTANCE_ID = os.getenv("CLOUD_INSTANCE_ID", "")
TEST_TOPIC_PREFIX = os.getenv("TEST_TOPIC_PREFIX", "E2ETest")
TEST_GROUP_PREFIX = os.getenv("TEST_GROUP_PREFIX", "E2ETestGid")
SECOND_INSTANCE_ID = os.getenv("SECOND_INSTANCE_ID", "")
STUDIO_USERNAME = os.getenv("STUDIO_USERNAME", "")
STUDIO_PASSWORD = os.getenv("STUDIO_PASSWORD", "")


# --- API Client ---

class StudioClient:
    """Thin HTTP client wrapping Studio REST API with JSON assertions."""

    def __init__(self, base_url: str):
        self.base_url = base_url.rstrip("/")
        self.session = requests.Session()
        self.session.headers["Content-Type"] = "application/json"

    def get(self, path: str, params: dict | None = None) -> dict:
        resp = self.session.get(f"{self.base_url}{path}", params=params, timeout=30)
        return self._parse(resp)

    def post(self, path: str, body: dict) -> dict:
        resp = self.session.post(f"{self.base_url}{path}", json=body, timeout=30)
        return self._parse(resp)

    def login(self, username: str, password: str) -> None:
        """Authenticate against deployments with STUDIO_AUTH_LOGIN_REQUIRED=true.

        The login response carries no token; the session cookie is what authorizes the
        following calls, so it has to be taken by the same requests.Session.
        """
        resp = self.session.post(
            f"{self.base_url}/api/auth/login",
            json={"username": username, "password": password},
            timeout=30,
        )
        body = self._parse(resp)
        assert body.get("code") == 200, f"Studio login failed: {body.get('message')}"

    def _parse(self, resp) -> dict:
        """Parse JSON response regardless of HTTP status (Studio returns JSON on 4xx/5xx)."""
        try:
            return resp.json()
        except Exception:
            return {"code": resp.status_code, "message": resp.text[:200], "data": None}

    # --- Convenience ---

    def assert_ok(self, result: dict):
        """Assert API returned code=200."""
        assert result["code"] == 200, f"Expected code=200, got {result['code']}: {result.get('message')}"
        return result.get("data")

    def assert_error(self, result: dict):
        """Assert API returned non-200 code."""
        assert result["code"] != 200, f"Expected error, got code=200"
        return result


# --- Fixtures ---

@pytest.fixture(scope="session")
def client() -> StudioClient:
    """Session-scoped Studio API client; logs in when STUDIO_USERNAME is configured."""
    client = StudioClient(STUDIO_URL)
    if STUDIO_USERNAME:
        client.login(STUDIO_USERNAME, STUDIO_PASSWORD)
    return client


@pytest.fixture(scope="session")
def opensource_instance(client: StudioClient) -> str:
    """Verify open-source instance exists, return its ID."""
    result = client.get("/api/instances")
    instances = client.assert_ok(result)
    ids = [i["name"] for i in instances]
    assert OPEN_SOURCE_INSTANCE_ID in ids, f"Open-source instance '{OPEN_SOURCE_INSTANCE_ID}' not found in {ids}"
    return OPEN_SOURCE_INSTANCE_ID


@pytest.fixture(scope="session")
def cloud_instance(client: StudioClient) -> str:
    """Verify cloud instance exists, return its ID. Skip if not configured."""
    if not CLOUD_INSTANCE_ID:
        pytest.skip("CLOUD_INSTANCE_ID not configured")
    result = client.get("/api/instances")
    instances = client.assert_ok(result)
    ids = [i["name"] for i in instances]
    assert CLOUD_INSTANCE_ID in ids, f"Cloud instance '{CLOUD_INSTANCE_ID}' not found in {ids}"
    return CLOUD_INSTANCE_ID


@pytest.fixture(scope="session")
def second_instance(client: StudioClient) -> str:
    """A second registered instance for cross-domain tests. Skip if not configured."""
    if not SECOND_INSTANCE_ID:
        pytest.skip("SECOND_INSTANCE_ID not configured")
    result = client.get("/api/instances")
    ids = [i["name"] for i in client.assert_ok(result)]
    if SECOND_INSTANCE_ID not in ids:
        pytest.skip(f"Second instance '{SECOND_INSTANCE_ID}' not registered")
    return SECOND_INSTANCE_ID


@pytest.fixture
def instance_endpoint(client: StudioClient, opensource_instance: str) -> str:
    result = client.get("/api/instances")
    instances = {i["name"]: i for i in client.assert_ok(result)}
    return instances[opensource_instance]["endpoint"]


@pytest.fixture
def shadow_instance(client: StudioClient, opensource_instance: str) -> str:
    """A throwaway instance bound to the same nameserver domain as the open-source one."""
    result = client.get("/api/instances")
    instances = {i["name"]: i for i in client.assert_ok(result)}
    base = instances[opensource_instance]
    name = f"{TEST_TOPIC_PREFIX}_shadow_{int(time.time())}"
    client.assert_ok(client.post("/api/instances/create", {
        "name": name,
        "type": base.get("type") or "DIRECT",
        "endpoint": base["endpoint"],
        "nameserverId": base["nameserverId"],
        "adminCredentialRef": base.get("adminCredentialRef"),
    }))
    yield name
    client.post("/api/instances/delete", {"id": name})


@pytest.fixture
def other_nameserver_id(client: StudioClient, opensource_instance: str) -> int:
    result = client.get("/api/instances")
    instances = {i["name"]: i for i in client.assert_ok(result)}
    bound = instances[opensource_instance]["nameserverId"]
    nameservers = client.assert_ok(client.get("/api/nameservers"))
    candidates = [n["id"] for n in nameservers if n["id"] != bound]
    assert candidates, "need a second registered nameserver to prove the binding is immutable"
    return candidates[0]


@pytest.fixture
def temp_topic(client: StudioClient, opensource_instance: str):
    """Create a temporary topic, yield its name, then delete it."""
    name = f"{TEST_TOPIC_PREFIX}_{int(time.time())}"
    result = client.post("/api/topics/create", {
        "name": name,
        "instanceId": opensource_instance,
        "type": "NORMAL",
        "remark": "e2e auto test",
    })
    client.assert_ok(result)
    yield name
    client.post("/api/topics/delete", {"name": name, "instanceId": opensource_instance})


@pytest.fixture
def temp_group(client: StudioClient, opensource_instance: str):
    """Create a temporary group, yield its name, then delete it."""
    name = f"{TEST_GROUP_PREFIX}_{int(time.time())}"
    result = client.post("/api/groups/create", {
        "name": name,
        "instanceId": opensource_instance,
        "consumeType": "CLUSTERING",
        "subscriptionMode": "Push",
    })
    client.assert_ok(result)
    yield name
    client.post("/api/groups/delete", {"name": name, "instanceId": opensource_instance})

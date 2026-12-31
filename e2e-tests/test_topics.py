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

"""E2E tests for Topic CRUD and routing API."""

import time

import pytest

from conftest import StudioClient, TEST_TOPIC_PREFIX


@pytest.mark.smoke
@pytest.mark.opensource
class TestTopicCRUD:
    """Topic create, list, delete lifecycle."""

    def create_normal_topic_test(self, client: StudioClient, opensource_instance: str):
        """Create a NORMAL topic and verify response."""
        name = f"{TEST_TOPIC_PREFIX}_create_{int(time.time())}"
        try:
            result = client.post("/api/topics/create", {
                "name": name,
                "instanceId": opensource_instance,
                "type": "NORMAL",
                "remark": "e2e auto test",
            })
            data = client.assert_ok(result)
            assert data["name"] == name
        finally:
            client.post("/api/topics/delete", {"name": name, "instanceId": opensource_instance})

    def topic_appears_in_list_test(self, client: StudioClient, opensource_instance: str):
        """Created topic should appear in search results."""
        name = f"{TEST_TOPIC_PREFIX}_list_{int(time.time())}"
        try:
            result = client.post("/api/topics/create", {
                "name": name, "instanceId": opensource_instance, "type": "NORMAL",
            })
            client.assert_ok(result)

            result = client.get("/api/topics", params={
                "instanceId": opensource_instance, "search": name,
            })
            data = client.assert_ok(result)
            names = [t["name"] for t in data]
            assert name in names
        finally:
            client.post("/api/topics/delete", {"name": name, "instanceId": opensource_instance})

    def duplicate_create_test(self, client: StudioClient, opensource_instance: str):
        """Creating a topic with the same name should be rejected or idempotent."""
        name = f"{TEST_TOPIC_PREFIX}_dup_{int(time.time())}"
        try:
            client.post("/api/topics/create", {
                "name": name, "instanceId": opensource_instance, "type": "NORMAL",
            })
            # Second create
            result = client.post("/api/topics/create", {
                "name": name, "instanceId": opensource_instance, "type": "NORMAL",
            })
            # Either rejected (non-200) or idempotent (200) — both acceptable
            assert result["code"] in (200, 400, 409)
        finally:
            client.post("/api/topics/delete", {"name": name, "instanceId": opensource_instance})

    def delete_and_verify_test(self, client: StudioClient, opensource_instance: str):
        """Deleted topic should disappear from list."""
        name = f"{TEST_TOPIC_PREFIX}_del_{int(time.time())}"
        client.post("/api/topics/create", {
            "name": name, "instanceId": opensource_instance, "type": "NORMAL",
        })

        result = client.post("/api/topics/delete", {"name": name, "instanceId": opensource_instance})
        client.assert_ok(result)

        time.sleep(1)
        result = client.get("/api/topics", params={"instanceId": opensource_instance, "search": name})
        data = client.assert_ok(result)
        assert len(data) == 0, f"Topic still found after delete: {data}"

    def create_missing_name_test(self, client: StudioClient, opensource_instance: str):
        """Creating topic without name should be rejected."""
        result = client.post("/api/topics/create", {
            "instanceId": opensource_instance, "type": "NORMAL",
        })
        client.assert_error(result)


@pytest.mark.opensource
class TestTopicRoutes:
    """Topic route and consumer queries."""

    def routes_test(self, client: StudioClient, opensource_instance: str):
        """Existing topic should return route info."""
        from conftest import OPEN_SOURCE_TOPIC
        result = client.get(f"/api/topics/{OPEN_SOURCE_TOPIC}/routes", params={
            "instanceId": opensource_instance,
        })
        data = client.assert_ok(result)
        assert data is not None

    def consumers_test(self, client: StudioClient, opensource_instance: str):
        """Topic consumers endpoint should respond (may be empty)."""
        from conftest import OPEN_SOURCE_TOPIC
        result = client.get(f"/api/topics/{OPEN_SOURCE_TOPIC}/consumers", params={
            "instanceId": opensource_instance,
        })
        # May return 200 with empty list or non-200 if no consumers
        assert result["code"] in (200, 400)


@pytest.mark.cloud
class TestCloudTopic:
    """Cloud instance topic operations."""

    def cloud_topic_crud_test(self, client: StudioClient, cloud_instance: str):
        """Topic CRUD works on cloud instance."""
        name = f"{TEST_TOPIC_PREFIX}_CL_{int(time.time())}"
        try:
            result = client.post("/api/topics/create", {
                "name": name, "instanceId": cloud_instance, "type": "NORMAL",
            })
            client.assert_ok(result)

            time.sleep(2)
            result = client.post("/api/topics/delete", {"name": name, "instanceId": cloud_instance})
            client.assert_ok(result)
        except AssertionError:
            # Cleanup on failure
            client.post("/api/topics/delete", {"name": name, "instanceId": cloud_instance})
            raise

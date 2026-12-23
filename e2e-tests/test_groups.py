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

"""E2E tests for ConsumerGroup CRUD and progress API."""

import time

import pytest

from conftest import StudioClient, TEST_GROUP_PREFIX


@pytest.mark.smoke
@pytest.mark.opensource
class TestGroupCRUD:
    """Group create, list, delete lifecycle."""

    def create_clustering_group_test(self, client: StudioClient, opensource_instance: str):
        """Create a CLUSTERING group and verify response."""
        name = f"{TEST_GROUP_PREFIX}_create_{int(time.time())}"
        try:
            result = client.post("/api/groups/create", {
                "name": name,
                "instanceId": opensource_instance,
                "consumeType": "CLUSTERING",
                "subscriptionMode": "Push",
            })
            data = client.assert_ok(result)
            assert data["name"] == name
        finally:
            client.post("/api/groups/delete", {"name": name, "instanceId": opensource_instance})

    def group_appears_in_list_test(self, client: StudioClient, opensource_instance: str):
        """Created group should appear in search results."""
        name = f"{TEST_GROUP_PREFIX}_list_{int(time.time())}"
        try:
            result = client.post("/api/groups/create", {
                "name": name, "instanceId": opensource_instance,
                "consumeType": "CLUSTERING", "subscriptionMode": "Push",
            })
            client.assert_ok(result)

            result = client.get("/api/groups", params={
                "instanceId": opensource_instance, "search": name,
            })
            data = client.assert_ok(result)
            names = [g["name"] for g in data]
            assert name in names
        finally:
            client.post("/api/groups/delete", {"name": name, "instanceId": opensource_instance})

    def delete_and_verify_test(self, client: StudioClient, opensource_instance: str):
        """Deleted group should disappear from list."""
        name = f"{TEST_GROUP_PREFIX}_del_{int(time.time())}"
        client.post("/api/groups/create", {
            "name": name, "instanceId": opensource_instance,
            "consumeType": "CLUSTERING", "subscriptionMode": "Push",
        })

        result = client.post("/api/groups/delete", {"name": name, "instanceId": opensource_instance})
        client.assert_ok(result)

        time.sleep(1)
        result = client.get("/api/groups", params={"instanceId": opensource_instance, "search": name})
        data = client.assert_ok(result)
        assert len(data) == 0, f"Group still found after delete: {data}"

    def create_missing_name_test(self, client: StudioClient, opensource_instance: str):
        """Creating group without name should be rejected."""
        result = client.post("/api/groups/create", {
            "instanceId": opensource_instance, "consumeType": "CLUSTERING",
        })
        client.assert_error(result)


@pytest.mark.opensource
class TestGroupProgress:
    """Group consumption progress and subscriptions."""

    def progress_endpoint_test(self, client: StudioClient, opensource_instance: str):
        """Progress endpoint should respond for existing group."""
        # Use any existing group on the instance
        result = client.get("/api/groups", params={"instanceId": opensource_instance})
        data = client.assert_ok(result)
        if not data:
            pytest.skip("No groups available on open-source instance")

        group_name = data[0]["name"]
        result = client.get(f"/api/groups/{group_name}/progress", params={
            "instanceId": opensource_instance,
        })
        # Progress may be empty if no consumers online — both 200 and business error OK
        assert result["code"] in (200, 400)

    def subscriptions_endpoint_test(self, client: StudioClient, opensource_instance: str):
        """Subscriptions endpoint should respond."""
        result = client.get("/api/groups", params={"instanceId": opensource_instance})
        data = client.assert_ok(result)
        if not data:
            pytest.skip("No groups available on open-source instance")

        group_name = data[0]["name"]
        result = client.get(f"/api/groups/{group_name}/subscriptions", params={
            "instanceId": opensource_instance,
        })
        assert result["code"] in (200, 400)


@pytest.mark.cloud
class TestCloudGroup:
    """Cloud instance group operations."""

    def cloud_group_crud_test(self, client: StudioClient, cloud_instance: str):
        """Group CRUD works on cloud instance."""
        name = f"{TEST_GROUP_PREFIX}_CL_{int(time.time())}"
        try:
            result = client.post("/api/groups/create", {
                "name": name, "instanceId": cloud_instance,
                "consumeType": "CLUSTERING", "subscriptionMode": "Push",
            })
            client.assert_ok(result)

            time.sleep(2)
            result = client.post("/api/groups/delete", {"name": name, "instanceId": cloud_instance})
            client.assert_ok(result)
        except AssertionError:
            client.post("/api/groups/delete", {"name": name, "instanceId": cloud_instance})
            raise

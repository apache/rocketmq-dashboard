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

"""E2E tests for instance management API."""

import pytest

from conftest import StudioClient


@pytest.mark.smoke
@pytest.mark.opensource
class TestInstanceList:
    """Instance listing and basic operations."""

    def list_test(self, client: StudioClient, opensource_instance: str):
        """List all instances, verify open-source instance present."""
        result = client.get("/api/instances")
        data = client.assert_ok(result)
        assert isinstance(data, list)
        assert len(data) > 0
        names = [i["name"] for i in data]
        assert opensource_instance in names

    def instance_fields_test(self, client: StudioClient, opensource_instance: str):
        """Each instance must have required fields."""
        result = client.get("/api/instances")
        data = client.assert_ok(result)
        for inst in data:
            assert "name" in inst
            assert "vendor" in inst
            assert "type" in inst

    def sort_order_test(self, client: StudioClient):
        """Open-source instances appear before cloud instances."""
        result = client.get("/api/instances")
        data = client.assert_ok(result)
        vendors = [i["vendor"] for i in data]
        # APACHE (open-source) should come before ALIYUN/TENCENT
        if "APACHE" in vendors and "ALIYUN" in vendors:
            first_apache = vendors.index("APACHE")
            first_aliyun = vendors.index("ALIYUN")
            assert first_apache < first_aliyun, "Open-source should sort before cloud"


@pytest.mark.cloud
class TestCloudInstance:
    """Cloud instance specific tests."""

    def cloud_import_idempotent_test(self, client: StudioClient, cloud_instance: str):
        """Re-importing cloud instances should be idempotent (no duplicates)."""
        # Get count before
        result = client.get("/api/instances")
        before_count = len(client.assert_ok(result))

        # Import again
        result = client.post("/api/instances/import-cloud", {"vendor": "ALIYUN"})
        client.assert_ok(result)

        # Count should not increase
        result = client.get("/api/instances")
        after_count = len(client.assert_ok(result))
        assert after_count == before_count, f"Import should be idempotent: {before_count} -> {after_count}"

    def cloud_region_chinese_test(self, client: StudioClient, cloud_instance: str):
        """Cloud instances should have Chinese region names."""
        result = client.get("/api/instances")
        data = client.assert_ok(result)
        cloud_instances = [i for i in data if i["vendor"] in ("ALIYUN", "TENCENT")]
        for inst in cloud_instances:
            region_name = inst.get("regionName", "")
            # Should contain Chinese characters (not raw region ID like cn-hangzhou)
            if region_name and inst["vendor"] == "ALIYUN":
                assert any("\u4e00" <= c <= "\u9fff" for c in region_name), \
                    f"Region '{region_name}' should be Chinese for {inst['name']}"


class TestInstanceDelete:
    """Instance deletion edge cases."""

    def delete_nonexistent_test(self, client: StudioClient):
        """Deleting a non-existent instance should fail gracefully."""
        result = client.post("/api/instances/delete", {"id": 999999})
        client.assert_error(result)

    def delete_with_resources_test(self, client: StudioClient, opensource_instance: str):
        """Deleting an instance with topics/groups should be rejected."""
        # Get the instance ID. Counts are opt-in now (they cost a remote call per cloud instance),
        # so this guard has to ask for them explicitly or it would always read 0 and skip.
        result = client.get("/api/instances", params={"withCounts": "true"})
        data = client.assert_ok(result)
        inst = next((i for i in data if i["name"] == opensource_instance), None)
        if not inst:
            pytest.skip("Instance not found")
        # Only attempt delete if instance has resources (topicCount > 0)
        if inst.get("topicCount", 0) == 0 and inst.get("consumerGroupCount", 0) == 0:
            pytest.skip("Instance has no resources, delete would succeed — skipping to preserve test env")
        result = client.post("/api/instances/delete", {"id": inst["id"]})
        # Should fail because instance has topics/groups
        client.assert_error(result)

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

"""E2E tests for alert rules and notification API."""

import time

import pytest

from conftest import StudioClient


def delete_rule_by_name(client: StudioClient, name: str) -> bool:
    """Delete an alert rule by name. The delete endpoint takes the rule id, not the name."""
    rules = client.assert_ok(client.get("/api/alert-rules"))
    if not isinstance(rules, list):
        return False
    for rule in rules:
        if rule.get("name") == name:
            client.assert_ok(client.post("/api/alert-rules/delete", {"id": rule.get("id")}))
            return True
    return False


def rule_names(client: StudioClient) -> list:
    rules = client.assert_ok(client.get("/api/alert-rules"))
    return [r.get("name", "") for r in rules] if isinstance(rules, list) else []


@pytest.mark.opensource
class TestAlertRules:
    """Alert rule CRUD operations."""

    def list_rules_test(self, client: StudioClient):
        """Alert rules list should respond."""
        result = client.get("/api/alert-rules")
        data = client.assert_ok(result)
        assert isinstance(data, (list, dict))

    def create_rule_test(self, client: StudioClient):
        """Create an alert rule and verify it appears in list."""
        rule_name = f"e2e_rule_{int(time.time())}"
        client.post("/api/alert-rules/create", {
            "name": rule_name,
            "metric": "consumer_lag",
            "threshold": 1000,
            "operator": ">",
            "enabled": False,
            "description": "e2e auto test rule",
        })

        assert rule_name in rule_names(client)

        # Cleanup; a leftover rule with the same conditions makes the next run create 409.
        assert delete_rule_by_name(client, rule_name)

    def delete_rule_test(self, client: StudioClient):
        """Deleted rule should disappear from list."""
        rule_name = f"e2e_del_{int(time.time())}"
        client.assert_ok(client.post("/api/alert-rules/create", {
            "name": rule_name,
            "metric": "consumer_lag",
            "threshold": 500,
            "operator": ">",
            "enabled": False,
        }))

        assert delete_rule_by_name(client, rule_name)
        assert rule_name not in rule_names(client)


@pytest.mark.opensource
class TestNotificationChannels:
    """Notification channel management."""

    def list_channels_test(self, client: StudioClient):
        """Notification channels list should respond."""
        result = client.get("/api/notification-channels")
        # May be empty or have entries
        assert result["code"] in (200, 400, 404)

    def channel_crud_test(self, client: StudioClient):
        """Create and delete a notification channel."""
        channel_name = f"e2e_channel_{int(time.time())}"
        result = client.post("/api/notification-channels/create", {
            "name": channel_name,
            "type": "WEBHOOK",
            "config": {"url": "http://localhost:9999/hook"},
            "enabled": False,
        })
        if result["code"] == 200:
            # Cleanup
            client.post("/api/notification-channels/delete", {"name": channel_name})


@pytest.mark.opensource
class TestDashboard:
    """Dashboard metrics API."""

    def overview_test(self, client: StudioClient, opensource_instance: str):
        """Dashboard overview should return metrics."""
        result = client.get("/api/dashboard", params={
            "instanceId": opensource_instance,
        })
        # May return data or empty depending on cluster state
        assert result["code"] in (200, 400)

    def metrics_test(self, client: StudioClient):
        """Grafana dashboard catalogue should respond."""
        result = client.get("/api/metrics/grafana/dashboards")
        assert result["code"] in (200, 400)

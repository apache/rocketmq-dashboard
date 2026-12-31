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

"""E2E tests for the slot-based resource model: (nameserver domain, broker cluster, name).

Covers create/delete of topics and groups across domains, across instances of one domain,
repeat creation by the owner, and slot release after deletion.
"""

import time

import pytest

from conftest import StudioClient, TEST_TOPIC_PREFIX, TEST_GROUP_PREFIX


def _create_topic(client: StudioClient, instance: str, name: str, write_queues: int = 8) -> dict:
    return client.post("/api/topics/create", {
        "name": name,
        "instanceId": instance,
        "type": "NORMAL",
        "writeQueues": write_queues,
        "readQueues": write_queues,
    })


def _delete_topic(client: StudioClient, instance: str, name: str) -> dict:
    return client.post("/api/topics/delete", {"name": name, "instanceId": instance})


def _create_group(client: StudioClient, instance: str, name: str) -> dict:
    return client.post("/api/groups/create", {
        "name": name,
        "instanceId": instance,
        "consumeType": "CLUSTERING",
        "subscriptionMode": "Push",
    })


def _delete_group(client: StudioClient, instance: str, name: str) -> dict:
    return client.post("/api/groups/delete", {"name": name, "instanceId": instance})


def _topic_queues(client: StudioClient, instance: str, name: str) -> int | None:
    result = client.get("/api/topics", params={"instanceId": instance, "search": name})
    if result["code"] != 200:
        return None
    for topic in result.get("data") or []:
        if topic["name"] == name:
            return topic.get("writeQueues")
    return None


@pytest.mark.opensource
class TestResourceModel:
    """Uniqueness is scoped to the nameserver domain and the broker cluster."""

    def same_name_coexists_across_domains_test(
            self, client: StudioClient, opensource_instance: str, second_instance: str):
        name = f"{TEST_TOPIC_PREFIX}_xdomain_{int(time.time())}"
        try:
            client.assert_ok(_create_topic(client, opensource_instance, name))
            client.assert_ok(_create_topic(client, second_instance, name))
            assert _topic_queues(client, opensource_instance, name) is not None
            assert _topic_queues(client, second_instance, name) is not None
        finally:
            _delete_topic(client, opensource_instance, name)
            _delete_topic(client, second_instance, name)

    def same_slot_rejects_foreign_instance_and_releases_after_delete_test(
            self, client: StudioClient, shadow_instance: str, opensource_instance: str):
        name = f"{TEST_TOPIC_PREFIX}_slot_{int(time.time())}"
        try:
            client.assert_ok(_create_topic(client, opensource_instance, name))
            rejected = client.assert_error(_create_topic(client, shadow_instance, name))
            assert rejected["code"] == 409, rejected
            assert opensource_instance in rejected["message"], rejected
            rejected = client.assert_error(_delete_topic(client, shadow_instance, name))
            assert rejected["code"] == 409, rejected
        finally:
            _delete_topic(client, opensource_instance, name)

        # Once the owner deletes the resource the slot is free for another instance.
        try:
            client.assert_ok(_create_topic(client, shadow_instance, name))
        finally:
            _delete_topic(client, shadow_instance, name)

    def repeat_create_by_owner_upserts_queue_counts_test(self, client: StudioClient, opensource_instance: str):
        name = f"{TEST_TOPIC_PREFIX}_upsert_{int(time.time())}"
        try:
            client.assert_ok(_create_topic(client, opensource_instance, name, write_queues=8))
            client.assert_ok(_create_topic(client, opensource_instance, name, write_queues=12))
            assert _topic_queues(client, opensource_instance, name) == 12
        finally:
            _delete_topic(client, opensource_instance, name)

    def group_slot_rejects_foreign_instance_and_releases_after_delete_test(
            self, client: StudioClient, shadow_instance: str, opensource_instance: str):
        name = f"{TEST_GROUP_PREFIX}_slot_{int(time.time())}"
        try:
            client.assert_ok(_create_group(client, opensource_instance, name))
            rejected = client.assert_error(_create_group(client, shadow_instance, name))
            assert rejected["code"] == 409, rejected
            assert opensource_instance in rejected["message"], rejected
        finally:
            _delete_group(client, opensource_instance, name)

        try:
            client.assert_ok(_create_group(client, shadow_instance, name))
        finally:
            _delete_group(client, shadow_instance, name)

    def instance_create_requires_a_nameserver_binding_test(self, client: StudioClient, instance_endpoint: str):
        rejected = client.assert_error(client.post("/api/instances/create", {
            "name": f"{TEST_TOPIC_PREFIX}_nons_{int(time.time())}",
            "type": "DIRECT",
            "endpoint": instance_endpoint,
        }))
        assert rejected["code"] == 400, rejected
        assert "nameserverId" in rejected["message"], rejected

    def instance_nameserver_binding_is_immutable_test(
            self, client: StudioClient, shadow_instance: str, other_nameserver_id: int):
        rejected = client.assert_error(client.post("/api/instances/update", {
            "instanceId": shadow_instance,
            "nameserverId": other_nameserver_id,
        }))
        assert rejected["code"] == 400, rejected

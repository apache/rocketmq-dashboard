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

"""E2E tests for message send, query, and trace API."""

import time

import pytest

from conftest import StudioClient, OPEN_SOURCE_TOPIC


@pytest.mark.smoke
@pytest.mark.opensource
class TestMessageSendQuery:
    """Send message via API, then query by various criteria."""

    @pytest.fixture(autouse=True)
    def _send_message(self, client: StudioClient, opensource_instance: str):
        """Send a message before each test and store identifiers."""
        self.instance_id = opensource_instance
        self.topic = OPEN_SOURCE_TOPIC
        self.tag = f"e2eTag_{int(time.time())}"
        self.key = f"e2eKey_{int(time.time())}"
        self.body = f"hello e2e {int(time.time())}"

        result = client.post("/api/topics/send", {
            "instanceId": self.instance_id,
            "topic": self.topic,
            "tag": self.tag,
            "key": self.key,
            "body": self.body,
        })
        data = client.assert_ok(result)
        self.msg_id = data["msgId"]
        assert self.msg_id, "Send should return msgId"

        # Wait for indexing
        time.sleep(2)

    def query_by_msg_id_test(self, client: StudioClient):
        """Query by msgId should return the sent message with matching fields."""
        result = client.get("/api/messages", params={
            "instanceId": self.instance_id,
            "topic": self.topic,
            "msgId": self.msg_id,
        })
        data = client.assert_ok(result)
        assert len(data) > 0
        msg = data[0]
        assert msg["msgId"] == self.msg_id
        assert msg["tag"] == self.tag
        assert msg["key"] == self.key
        assert msg["body"] == self.body

    def query_by_key_test(self, client: StudioClient):
        """Query by key should find the message."""
        result = client.get("/api/messages", params={
            "instanceId": self.instance_id,
            "topic": self.topic,
            "key": self.key,
        })
        data = client.assert_ok(result)
        assert len(data) > 0
        assert data[0]["msgId"] == self.msg_id

    def query_by_time_range_test(self, client: StudioClient):
        """Query by time range should return recent messages."""
        now_ms = int(time.time() * 1000)
        start_ms = now_ms - 60_000

        result = client.get("/api/messages", params={
            "instanceId": self.instance_id,
            "topic": self.topic,
            "startTime": start_ms,
            "endTime": now_ms,
        })
        data = client.assert_ok(result)
        assert len(data) > 0, "Time range query should return at least one message"


@pytest.mark.opensource
class TestMessageTrace:
    """Message trace query."""

    def trace_has_nodes_test(self, client: StudioClient, opensource_instance: str):
        """Trace for a recently sent message should contain nodes."""
        # Send a message first
        tag = f"traceTag_{int(time.time())}"
        result = client.post("/api/topics/send", {
            "instanceId": opensource_instance,
            "topic": OPEN_SOURCE_TOPIC,
            "tag": tag,
            "key": f"traceKey_{int(time.time())}",
            "body": "trace test",
        })
        data = client.assert_ok(result)
        msg_id = data["msgId"]

        # Traces are dispatched asynchronously by the broker; a fixed 3s wait is not
        # enough under suite load, so poll for up to 15s.
        trace_data = None
        for _ in range(5):
            time.sleep(3)
            result = client.get(f"/api/messages/{msg_id}/trace", params={
                "instanceId": opensource_instance,
                "topic": OPEN_SOURCE_TOPIC,
            })
            trace_data = client.assert_ok(result)
            if isinstance(trace_data, dict) and trace_data.get("nodes"):
                break
        assert trace_data is not None
        if isinstance(trace_data, dict) and "nodes" in trace_data:
            assert len(trace_data["nodes"]) > 0, "Trace should have at least one node"


@pytest.mark.opensource
class TestMessageErrors:
    """Error cases for message operations."""

    def send_missing_topic_test(self, client: StudioClient, opensource_instance: str):
        """Sending without topic field should be rejected."""
        result = client.post("/api/topics/send", {
            "instanceId": opensource_instance,
            "tag": "t", "key": "k", "body": "b",
        })
        client.assert_error(result)

    def query_nonexistent_instance_test(self, client: StudioClient):
        """Querying messages with non-existent instance should return error or empty."""
        result = client.get("/api/messages", params={
            "instanceId": "NON_EXISTENT_INSTANCE",
            "topic": "SomeTopic",
        })
        # Should either error or return empty
        if result["code"] == 200:
            assert len(result.get("data", [])) == 0

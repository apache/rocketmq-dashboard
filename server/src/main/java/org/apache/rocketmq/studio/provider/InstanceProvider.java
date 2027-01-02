/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.rocketmq.studio.provider;

import org.apache.rocketmq.studio.common.domain.PageResult;
import org.apache.rocketmq.studio.common.domain.enums.InstanceVendor;
import org.apache.rocketmq.studio.common.exception.BusinessException;
import org.apache.rocketmq.studio.common.util.Pagination;
import org.apache.rocketmq.studio.instance.group.ConsumerGroupVO;
import org.apache.rocketmq.studio.instance.group.QueueProgressVO;
import org.apache.rocketmq.studio.instance.group.ResetConsumerOffsetPreviewVO;
import org.apache.rocketmq.studio.instance.group.ResetConsumerOffsetQueuePreviewVO;
import org.apache.rocketmq.studio.instance.group.SubscriptionEntryVO;
import org.apache.rocketmq.studio.instance.message.MessageRecordVO;
import org.apache.rocketmq.studio.instance.message.DirectConsumeMessageDTO;
import org.apache.rocketmq.studio.instance.message.DirectConsumeMessageResultVO;
import org.apache.rocketmq.studio.instance.message.MessageQueryResult;
import org.apache.rocketmq.studio.instance.message.QueueOffsetVO;
import org.apache.rocketmq.studio.instance.message.TraceRecordVO;
import org.apache.rocketmq.studio.instance.topic.SendMessageDTO;
import org.apache.rocketmq.studio.instance.topic.SendMessageVO;
import org.apache.rocketmq.studio.instance.topic.TopicConsumerVO;
import org.apache.rocketmq.studio.instance.topic.TopicConsumerPageVO;
import org.apache.rocketmq.studio.instance.topic.TopicVO;

import java.util.List;
import java.util.Set;
import java.util.ArrayList;

/**
 * Unified instance-scoped operations SPI. Every method takes the Studio instance id as its
 * first argument; implementations resolve the target cluster / cloud instance themselves.
 * Unsupported operations throw {@link UnsupportedOperationException} (mapped to HTTP 501).
 */
public interface InstanceProvider {

    InstanceVendor vendor();

    default Set<InstanceCapability> capabilities() {
        return Set.of();
    }

    int countTopics(String instanceId);

    int countGroups(String instanceId);

    List<TopicVO> listTopics(String instanceId, String type, String search);

    default PageResult<TopicVO> listTopicsPage(String instanceId, String type, String search,
            int page, int pageSize) {
        List<TopicVO> topics = listTopics(instanceId, type, search);
        int total = topics.size();
        long offset = Pagination.pageOffset(page, pageSize);
        int from = (int) Math.min(offset, total);
        int to = from + (int) Math.min(pageSize, total - from);
        return PageResult.of(topics.subList(from, to), total, page, pageSize);
    }

    /**
     * Instance-scoped topic pagination with an optional physical cluster filter. Providers that
     * do not support physical cluster scoping retain the existing instance-wide fallback.
     */
    default PageResult<TopicVO> listTopicsPage(String instanceId, String clusterId, String type,
            String search, int page, int pageSize) {
        return listTopicsPage(instanceId, type, search, page, pageSize);
    }

    TopicVO createTopic(String instanceId, TopicVO topic);

    /** Imports an existing topic; defaults to creation, providers may override to compare configurations. */
    default TopicVO importTopic(String instanceId, TopicVO topic) {
        return createTopic(instanceId, topic);
    }

    TopicVO updateTopic(String instanceId, TopicVO topic);

    void deleteTopic(String instanceId, String topicName);

    List<TopicConsumerVO> getTopicConsumers(String instanceId, String topicName);

    default TopicConsumerPageVO getTopicConsumersPage(String instanceId, String topicName, int page, int pageSize) {
        List<TopicConsumerVO> consumers = getTopicConsumers(instanceId, topicName);
        int total = consumers.size();
        long offset = Pagination.pageOffset(page, pageSize);
        int from = (int) Math.min(offset, total);
        int to = from + (int) Math.min(pageSize, total - from);
        return TopicConsumerPageVO.builder()
                .items(consumers.subList(from, to))
                .total(total)
                .page(page)
                .pageSize(pageSize)
                .build();
    }

    List<ConsumerGroupVO> listConsumerGroups(String instanceId, String search);

    default PageResult<ConsumerGroupVO> listConsumerGroupsPage(String instanceId, String search,
            int page, int pageSize) {
        List<ConsumerGroupVO> groups = listConsumerGroups(instanceId, search);
        int total = groups.size();
        long offset = Pagination.pageOffset(page, pageSize);
        int from = (int) Math.min(offset, total);
        int to = from + (int) Math.min(pageSize, total - from);
        return PageResult.of(groups.subList(from, to), total, page, pageSize);
    }

    /**
     * Instance-scoped consumer-group pagination with an optional physical cluster filter.
     * Providers without physical cluster scoping retain the existing instance-wide fallback.
     */
    default PageResult<ConsumerGroupVO> listConsumerGroupsPage(String instanceId, String clusterId,
            String search, int page, int pageSize) {
        return listConsumerGroupsPage(instanceId, search, page, pageSize);
    }

    /**
     * Instance-scoped consumer-group pagination with an optional subscription-mode filter
     * ("Push" / "Pop"; blank or "ALL" means no restriction). Providers without a mode-aware
     * store filter their full inventory before paginating, so the page and its total describe
     * the filtered result set instead of one filtered page of an unfiltered count.
     */
    default PageResult<ConsumerGroupVO> listConsumerGroupsPage(String instanceId, String clusterId,
            String search, String subscriptionMode, int page, int pageSize) {
        if (subscriptionMode == null || subscriptionMode.isBlank() || "ALL".equals(subscriptionMode)) {
            return listConsumerGroupsPage(instanceId, clusterId, search, page, pageSize);
        }
        List<ConsumerGroupVO> groups = listConsumerGroups(instanceId, search).stream()
                .filter(group -> group.getSubscriptionMode() != null
                        && subscriptionMode.equals(group.getSubscriptionMode().name()))
                .toList();
        int total = groups.size();
        long offset = Pagination.pageOffset(page, pageSize);
        int from = (int) Math.min(offset, total);
        int to = from + (int) Math.min(pageSize, total - from);
        return PageResult.of(groups.subList(from, to), total, page, pageSize);
    }

    ConsumerGroupVO createConsumerGroup(String instanceId, ConsumerGroupVO group);

    /** Imports an existing consumer group; defaults to creation, providers may override to compare configurations. */
    default ConsumerGroupVO importConsumerGroup(String instanceId, ConsumerGroupVO group) {
        return createConsumerGroup(instanceId, group);
    }

    /**
     * Updates an existing consumer group in place. A provider that cannot update a group must reject the
     * request rather than fall back to creation: answering an update with the vendor's create call either
     * fails on the group that already exists or reports success without applying the requested change.
     */
    default ConsumerGroupVO updateConsumerGroup(String instanceId, ConsumerGroupVO group) {
        throw new BusinessException(501, "Updating an existing consumer group is not supported by this provider");
    }

    void deleteConsumerGroup(String instanceId, String groupName);

    List<QueueProgressVO> getGroupProgress(String instanceId, String groupName);

    List<SubscriptionEntryVO> getGroupSubscriptions(String instanceId, String groupName);

    default ResetConsumerOffsetPreviewVO previewResetOffset(String instanceId, String groupName,
                                                            long timestamp, String topic) {
        List<QueueProgressVO> progressRows = getGroupProgress(instanceId, groupName);
        List<ResetConsumerOffsetQueuePreviewVO> queues = new ArrayList<>();
        for (QueueProgressVO progress : progressRows) {
            if (progress == null || !topic.equals(progress.getTopic())) {
                continue;
            }
            queues.add(ResetConsumerOffsetQueuePreviewVO.builder()
                    .topic(progress.getTopic())
                    .broker(progress.getBroker())
                    .queueId(progress.getQueueId())
                    .minOffset(-1L)
                    .maxOffset(-1L)
                    .brokerOffset(progress.getBrokerOffset())
                    .consumerOffset(progress.getConsumerOffset())
                    .targetOffset(-1L)
                    .currentLag(progress.getDiffTotal())
                    .projectedLag(-1L)
                    .offsetDelta(0L)
                    .riskLevel("WARNING")
                    .message("Provider does not expose target offset preview; current lag is shown before reset")
                    .build());
        }
        List<String> warnings = List.of(
                "Provider does not expose per-queue target offset preview; confirm with current lag only");
        return ResetConsumerOffsetPreviewVO.builder()
                .instanceId(instanceId)
                .groupName(groupName)
                .topic(topic)
                .timestamp(timestamp)
                .complete(false)
                .allowReset(!queues.isEmpty())
                .queueCount(queues.size())
                .warningCount(warnings.size())
                .rewindQueueCount(0)
                .fastForwardQueueCount(0)
                .currentTotalLag(queues.stream().mapToLong(ResetConsumerOffsetQueuePreviewVO::getCurrentLag).sum())
                .projectedTotalLag(-1L)
                .totalOffsetDelta(0L)
                .warnings(warnings)
                .queues(queues)
                .build();
    }

    void resetOffset(String instanceId, String groupName, long timestamp, String topic);

    List<MessageRecordVO> queryMessages(String instanceId, String topic, String msgId,
                                        String tag, String key, Long startTime, Long endTime);

    /**
     * Message query with an explicit provider truncation signal. Providers that page remote APIs
     * should return a bounded result and set {@code mayBeTruncated} when a result or scan budget
     * is reached, or when a queue scan cannot finish.
     */
    default MessageQueryResult queryMessagesDetailed(String instanceId, String topic, String msgId,
                                                      String tag, String key, Long startTime, Long endTime) {
        return MessageQueryResult.complete(queryMessages(instanceId, topic, msgId, tag, key,
                startTime, endTime));
    }

    TraceRecordVO getMessageTrace(String instanceId, String msgId, String topic);

    /**
     * Lookup by the client-generated unique key (UNIQ_KEY index).
     */
    default List<MessageRecordVO> queryMessageByUniqueKey(String instanceId, String topic, String uniqueKey,
                                                          Long startTime, Long endTime) {
        throw new UnsupportedOperationException("Unique-key message lookup is not supported");
    }

    /**
     * Lists the read queues available for the topic.
     */
    default List<QueueOffsetVO> getQueueOffsets(String instanceId, String topic) {
        throw new UnsupportedOperationException("Queue browsing is not supported");
    }

    /**
     * Pulls one message from a broker queue at an exact offset.
     */
    default MessageRecordVO pullMessageAtOffset(String instanceId, String topic, String brokerName,
                                                int queueId, long offset) {
        throw new UnsupportedOperationException("Offset message browsing is not supported");
    }

    default SendMessageVO sendMessage(SendMessageDTO request) {
        throw new UnsupportedOperationException("Message sending is not supported");
    }

    /** Redelivers with a source topic resolved and checked by the service, never from the send DTO. */
    default SendMessageVO redeliverMessage(SendMessageDTO request, String sourceTopic) {
        return sendMessage(request);
    }

    default DirectConsumeMessageResultVO consumeMessageDirectly(DirectConsumeMessageDTO request) {
        throw new UnsupportedOperationException("Direct message consumption is not supported");
    }

    /**
     * Message trace lookup against a custom trace topic. When {@code traceTopic} is blank, the
     * provider falls back to its default trace topic (RMQ_SYS_TRACE_TOPIC).
     */
    default TraceRecordVO getMessageTrace(String instanceId, String msgId, String topic, String traceTopic) {
        throw new BusinessException(501, "Custom trace topic is not supported by this provider");
    }

    /**
     * Message trace lookup by business key, optionally against a custom trace topic.
     */
    default TraceRecordVO getMessageTraceByKey(String instanceId, String key, String topic, String traceTopic) {
        throw new BusinessException(501, "Message trace by key is not supported by this provider");
    }
}

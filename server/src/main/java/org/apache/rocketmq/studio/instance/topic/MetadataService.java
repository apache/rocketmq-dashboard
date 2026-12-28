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
package org.apache.rocketmq.studio.instance.topic;

import org.apache.rocketmq.client.Validators;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.common.MixAll;
import org.apache.rocketmq.common.message.MessageConst;
import org.apache.rocketmq.common.message.MessageQueue;
import org.apache.rocketmq.remoting.protocol.ResponseCode;
import org.apache.rocketmq.remoting.protocol.admin.TopicOffset;
import org.apache.rocketmq.remoting.protocol.admin.TopicStatsTable;
import org.apache.rocketmq.studio.audit.OperationAuditConstants.Operation;
import org.apache.rocketmq.studio.audit.OperationAuditConstants.ResourceType;
import org.apache.rocketmq.studio.audit.OperationAuditConstants.Result;
import org.apache.rocketmq.studio.audit.OperationAuditService;
import org.apache.rocketmq.studio.cluster.broker.RuntimeAdminClientResolver;
import org.apache.rocketmq.studio.common.util.MqResponseCodes;
import org.apache.rocketmq.studio.instance.InstanceResolver;
import org.apache.rocketmq.studio.instance.InstanceVO;
import org.apache.rocketmq.studio.instance.ResourceOwnershipGuard;
import org.apache.rocketmq.studio.instance.ResourceOwnershipGuard.Kind;
import org.apache.rocketmq.studio.instance.ResourceOwnershipGuard.Resource;
import org.apache.rocketmq.studio.provider.apache.AdminClient;
import org.apache.rocketmq.studio.provider.apache.ConsumerLagResolver;
import org.apache.rocketmq.studio.provider.apache.MetadataProvider;
import org.apache.rocketmq.studio.common.domain.PageResult;
import org.apache.rocketmq.studio.common.domain.enums.InstanceVendor;
import org.apache.rocketmq.studio.common.domain.enums.SubscriptionMode;
import org.apache.rocketmq.studio.common.domain.enums.TopicType;
import org.apache.rocketmq.studio.common.exception.BusinessException;
import org.apache.rocketmq.studio.common.util.CsvUtil;
import org.apache.rocketmq.studio.common.util.MessagePropertyDisplay;
import org.apache.rocketmq.studio.common.util.Pagination;
import org.apache.rocketmq.studio.common.util.SystemTopicFilter;
import org.apache.rocketmq.studio.common.util.TextBounds;
import org.apache.rocketmq.studio.instance.group.CreateConsumerGroupDTO;
import org.apache.rocketmq.studio.instance.group.ImportConsumerGroupsResultVO;
import org.springframework.util.StringUtils;
import org.apache.rocketmq.studio.instance.group.ConsumerGroupVO;
import org.apache.rocketmq.studio.instance.group.ConsumerGroupSettingsCommand;
import org.apache.rocketmq.studio.instance.group.ConsumerGroupSettingsVO;
import org.apache.rocketmq.studio.instance.group.QueueProgressVO;
import org.apache.rocketmq.studio.instance.group.ResetConsumerOffsetPreviewVO;
import org.apache.rocketmq.studio.instance.group.SubscriptionEntryVO;
import org.apache.rocketmq.studio.instance.message.MessageRecordVO;
import org.apache.rocketmq.studio.instance.message.MessageService;
import org.apache.rocketmq.studio.provider.InstanceProvider;
import org.apache.rocketmq.studio.provider.InstanceProviderRegistry;
import org.apache.rocketmq.studio.provider.LiteTopicProvider;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Supplier;

@Slf4j
@Service
@RequiredArgsConstructor
public class MetadataService {

    private static final int MAX_PAGE_SIZE = 100;

    /**
     * Widths of the registration columns the topic and group write paths store their text in:
     * {@code rmq_instance_topic.name}, {@code rmq_instance_topic.remark} and
     * {@code rmq_instance_group.name} are all {@code VARCHAR(255)}.
     */
    static final int MAX_REGISTRATION_NAME_CODE_POINTS = 255;
    static final int MAX_TOPIC_REMARK_CODE_POINTS = 255;

    private final MetadataProvider metadataProvider;
    private final AdminClient adminClient;
    private final InstanceProviderRegistry providerRegistry;
    private final InstanceResolver instanceResolver;
    private final OperationAuditService operationAuditService;
    private final MessageService messageService;
    private final RuntimeAdminClientResolver runtimeAdminClientResolver;
    private final ResourceOwnershipGuard ownershipGuard;
    private final LiteTopicProvider liteTopicProvider;

    /**
     * Canonicalizes registered instance names and legacy numeric IDs, while preserving physical
     * names from the configured connection. Metadata providers apply the corresponding storage
     * scope separately; unresolved identifiers retain the downstream 404/empty semantics.
     */
    String normalizeInstanceId(String instanceId) {
        if (!StringUtils.hasText(instanceId)) {
            return instanceId;
        }
        return instanceResolver.findByIdentifier(instanceId)
                .map(org.apache.rocketmq.studio.instance.InstanceVO::getName)
                .orElse(instanceId);
    }

    // ── TopicVO ───────────────────────────────────────────────────────


    public List<TopicVO> listTopics(String clusterId, String type, String search) {
        return listTopics(null, clusterId, type, search);
    }

    public List<TopicVO> listTopics(String instanceId, String clusterId, String type, String search) {
        instanceId = normalizeInstanceId(instanceId);
        if (!StringUtils.hasText(instanceId) && StringUtils.hasText(clusterId)) {
            // legacy cluster-scoped read kept for AI tool handlers
            return metadataProvider.listTopics(
                    normalizeFilter(clusterId), normalizeFilter(type), normalizeFilter(search));
        }
        return resolve(instanceId).listTopics(instanceId, normalizeFilter(type), normalizeFilter(search)).stream()
                .filter(topic -> !StringUtils.hasText(clusterId) || clusterId.equals(topic.getClusterId())).toList();
    }

    public Optional<TopicVO> findTopic(
            String instanceId, String clusterId, String name) {
        String topicName = requireName(name, "topic name");
        return unique(listTopics(instanceId, clusterId, null, topicName).stream()
                .filter(topic -> topicName.equals(topic.getName())).toList(), "Topic " + topicName);
    }

    public TopicVO getTopic(String instanceId, String clusterId, String name) {
        String topicName = requireName(name, "topic name");
        return findTopic(instanceId, clusterId, topicName)
                .orElseThrow(() -> new BusinessException(404, "Topic not found: " + topicName));
    }

    public PageResult<TopicVO> listTopicsPage(String instanceId, String clusterId, String type,
            String search, int page, int pageSize) {
        if (page < 1) {
            throw new BusinessException(400, "page must be greater than zero");
        }
        if (pageSize < 1 || pageSize > 100) {
            throw new BusinessException(400, "pageSize must be between 1 and 100");
        }
        instanceId = normalizeInstanceId(instanceId);
        if (!StringUtils.hasText(instanceId) && StringUtils.hasText(clusterId)) {
            return metadataProvider.listTopicsPage(normalizeFilter(clusterId),
                    normalizeFilter(type), normalizeFilter(search), page, pageSize);
        }
        return resolve(instanceId).listTopicsPage(instanceId, normalizeFilter(clusterId),
                normalizeFilter(type), normalizeFilter(search), page, pageSize);
    }


    public TopicVO createTopic(TopicVO topic) {
        return createTopic(topic == null ? null : topic.getInstanceId(), topic);
    }

    public TopicVO createTopic(String instanceId, TopicVO topic) {
        return saveTopic(instanceId, topic, false);
    }

    private TopicVO saveTopic(String instanceId, TopicVO topic, boolean importing) {
        requireTopic(topic);
        if (SystemTopicFilter.isSystem(topic.getName())) {
            throw new BusinessException(400, "System topics cannot be created: " + topic.getName());
        }
        String target = requireWriteInstance(instanceId, new Resource(Kind.TOPIC, topic.getName()), false);
        topic.setInstanceId(target);
        guardLiteCreate(target, topic);
        InstanceProvider provider = resolve(target);
        return executeWithAudit(provider, Operation.CREATE_TOPIC, ResourceType.TOPIC, topic.getName(),
                target, topicDetail(topic), () -> importing
                                        ? provider.importTopic(target, topic) : provider.createTopic(target, topic));
    }

    public TopicVO updateTopic(TopicVO topic) {
        return updateTopic(topic == null ? null : topic.getInstanceId(), topic);
    }

    public TopicVO updateTopic(String instanceId, TopicVO topic) {
        requireTopic(topic);
        if (topic.getLiteTtlMinutes() != null) {
            throw new BusinessException(400,
                    "liteTtlMinutes is create-only; use the LiteTopic TTL extension to change it");
        }
        String target = requireWriteInstance(instanceId, new Resource(Kind.TOPIC, topic.getName()), false);
        topic.setInstanceId(target);
        guardImmutableType(target, topic);
        InstanceProvider provider = resolve(target);
        return executeWithAudit(provider, Operation.UPDATE_TOPIC, ResourceType.TOPIC, topic.getName(),
                target, topicDetail(topic), () -> provider.updateTopic(target, topic));
    }

    /** The registered message type of an existing topic is immutable (creation-only attribute). */
    private void guardImmutableType(String instanceId, TopicVO topic) {
        if (topic.getType() == null) {
            return;
        }
        findTopic(instanceId, null, topic.getName()).ifPresent(existing -> {
            if (topic.getType() != existing.getType()) {
                throw new BusinessException(400, "topic message type is immutable");
            }
        });
    }

    /**
     * A Lite parent topic is created through the generic topic dialog. Its TTL is the create-time
     * {@code lite.topic.expiration} attribute in minutes, the {@code '$'} name separator is
     * reserved for the implicit {@code %LMQ%$parent$liteTopic} children, and the write needs an
     * Apache-vendor instance on a lite-capable cluster.
     *
     * <p>The instance gate mirrors {@link LiteTopicService#extendTTL}. A cloud OpenAPI has no
     * {@code lite.topic.expiration} equivalent, so a LITE parent created there would keep the
     * broker's own {@code -1} (never expire) default and stay outside that vendor's control plane.
     *
     * <p>{@code instanceId} is the canonical name resolved by {@code requireWriteInstance}, so the
     * guard sees the same instance the write is about to target.
     */
    private void guardLiteCreate(String instanceId, TopicVO topic) {
        if (topic.getLiteTtlMinutes() != null && topic.getType() != TopicType.LITE) {
            throw new BusinessException(400, "liteTtlMinutes is only accepted when type is LITE");
        }
        if (topic.getLiteTtlMinutes() != null
                && (topic.getLiteTtlMinutes() < 1
                        || topic.getLiteTtlMinutes() > LiteTopicProvider.MAX_LITE_TTL_MINUTES)) {
            throw new BusinessException(400, "liteTtlMinutes must be between 1 and 43200");
        }
        if (topic.getType() != TopicType.LITE) {
            return;
        }
        if (topic.getName().contains("$")) {
            throw new BusinessException(400,
                    "Lite parent topic name must not contain '$': '$' separates the parent topic from its lite topics");
        }
        InstanceVO instance = ownershipGuard.requireInstance(instanceId);
        ownershipGuard.requireSupportedProvider(instance);
        if (!liteTopicProvider.isSupported()) {
            throw new BusinessException(LiteTopicProvider.NOT_IMPLEMENTED, LiteTopicProvider.UNSUPPORTED);
        }
        if (topic.getLiteTtlMinutes() == null) {
            // The broker treats a missing or non-positive lite.topic.expiration as "never expire",
            // so an omitted TTL is filled with the console default rather than forwarded as-is.
            topic.setLiteTtlMinutes(LiteTopicProvider.DEFAULT_LITE_TTL_MINUTES);
        }
    }

    public void deleteTopic(String name) {
        deleteTopic(null, name);
    }

    public void deleteTopic(String instanceId, String name) {
        String topicName = requireName(name, "topic name");
        String target = requireWriteInstance(instanceId, ownershipGuard.topicResource(topicName), true);
        InstanceProvider provider = resolve(target);
        executeWithAudit(provider, Operation.DELETE_TOPIC, ResourceType.TOPIC,
                topicName, target, null, () -> provider.deleteTopic(target, topicName));
    }

    public List<BrokerRouteVO> getTopicRoutes(String name) {
        return getTopicRoutes(null, name);
    }

    public List<BrokerRouteVO> getTopicRoutes(String instanceId, String name) {
        instanceId = normalizeInstanceId(instanceId);
        String topicName = requireName(name, "topic name");
        if (resolve(instanceId).vendor() != InstanceVendor.APACHE) {
            // broker routing does not apply to serverless cloud instances
            return List.of();
        }
        return metadataProvider.getTopicRoutes(instanceId, topicName);
    }

    /**
     * Per-queue offset stats (≈ admin topicStatus) read through the pooled admin client.
     * A missing topic route is an empty business state, not an RPC error; other failures
     * surface as 502 so callers can decide whether to degrade.
     */
    public List<TopicQueueStatsVO> getTopicStats(String instanceId, String name) {
        String target = normalizeInstanceId(instanceId);
        String topicName = requireName(name, "topic name");
        TopicStatsTable statsTable = runtimeAdminClientResolver.execute(target, admin -> {
            try {
                return admin.examineTopicStats(topicName);
            } catch (Exception e) {
                if (MqResponseCodes.hasResponseCode(e, ResponseCode.TOPIC_NOT_EXIST)) {
                    log.info("Topic {} has no broker route yet; returning empty queue stats: {}",
                            topicName, e.getMessage());
                    return null;
                }
                throw e;
            }
        });
        if (statsTable == null || statsTable.getOffsetTable() == null) {
            return List.of();
        }
        return statsTable.getOffsetTable().entrySet().stream()
                .filter(entry -> entry.getKey() != null && entry.getValue() != null)
                .map(entry -> toQueueStats(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparing(TopicQueueStatsVO::getBrokerName,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparingInt(TopicQueueStatsVO::getQueueId))
                .toList();
    }

    private static TopicQueueStatsVO toQueueStats(MessageQueue queue, TopicOffset offset) {
        return TopicQueueStatsVO.builder()
                .brokerName(queue.getBrokerName())
                .queueId(queue.getQueueId())
                .minOffset(offset.getMinOffset())
                .maxOffset(offset.getMaxOffset())
                .lastUpdateTimestamp(offset.getLastUpdateTimestamp())
                .build();
    }


    public List<TopicConsumerVO> getTopicConsumers(String name) {
        return getTopicConsumers(null, name);
    }

    public List<TopicConsumerVO> getTopicConsumers(String instanceId, String name) {
        instanceId = normalizeInstanceId(instanceId);
        String topicName = requireName(name, "topic name");
        return resolve(instanceId).getTopicConsumers(instanceId, topicName);
    }

    public TopicConsumerPageVO getTopicConsumersPage(String instanceId, String name, int page, int pageSize) {
        instanceId = normalizeInstanceId(instanceId);
        String topicName = requireName(name, "topic name");
        if (page < 1) {
            throw new BusinessException(400, "page must be greater than zero");
        }
        if (pageSize < 1 || pageSize > 100) {
            throw new BusinessException(400, "pageSize must be between 1 and 100");
        }
        return resolve(instanceId).getTopicConsumersPage(instanceId, topicName, page, pageSize);
    }


    public SendMessageVO sendMessage(SendMessageDTO request) {
        return sendMessage(request, null);
    }

    private SendMessageVO sendMessage(SendMessageDTO request, String sourceTopic) {
        requireSendMessageRequest(request);
        request.setTopic(requireName(request.getTopic(), "topicName"));
        request.setInstanceId(requireWriteInstance(request.getInstanceId(),
                ownershipGuard.topicResource(request.getTopic()), true));
        InstanceProvider provider = resolve(request.getInstanceId());
        // The Apache admin client records its own SEND_MESSAGE row (and executeWithAudit skips that
        // vendor), while no cloud provider audits anything: this wrapper supplies the audit row for
        // every cloud send, including the redelivery path that funnels through this method. The
        // operation and resource type are the same literals the Apache client uses.
        return executeWithAudit(provider, "SEND_MESSAGE", "MESSAGE", request.getTopic(),
                request.getInstanceId(), sendMessageDetail(request),
                () -> sourceTopic == null
                        ? provider.sendMessage(request)
                        : provider.redeliverMessage(request, sourceTopic));
    }

    private static String sendMessageDetail(SendMessageDTO request) {
        // Match the Apache admin client's null handling; msgId exists only after the send.
        String tag = request.getTag() == null ? "" : request.getTag();
        String key = request.getKey() == null ? "" : request.getKey();
        return "tag=" + tag + ", key=" + key;
    }

    /**
     * Re-publishes one stored message towards a consumer group. By default the copy goes to
     * {@code %RETRY%<groupName>} so only that group re-consumes it; an explicit targetTopic
     * overrides the destination (visible to all its subscribers) while groupName still scopes
     * audit and trace. System-reserved properties are never copied — tag/key travel as
     * first-class DTO fields instead. Native retry delivery separately restores the checked
     * original business topic through an internal parameter, not a caller-supplied property.
     */
    public SendMessageVO redeliverMessage(String instanceId, String groupName, String sourceTopic,
                                          String msgId, String targetTopic) {
        String group = requireName(groupName, "group name");
        String target = requireWriteInstance(instanceId, new Resource(Kind.GROUP, group), true);
        if (StringUtils.hasText(sourceTopic)) {
            requireWriteInstance(target, ownershipGuard.topicResource(sourceTopic), true);
        }
        MessageRecordVO original = findMessageForRedelivery(target, sourceTopic, msgId);
        return redeliverMessage(target, group, original, targetTopic);
    }

    public SendMessageVO redeliverMessage(String instanceId, String groupName, MessageRecordVO original,
                                          String targetTopic) {
        String group = requireName(groupName, "group name");
        String target = requireWriteInstance(instanceId, new Resource(Kind.GROUP, group), true);
        if (original == null) {
            throw new BusinessException(400, "Message to redeliver must not be null");
        }
        requireExactSourceMessage(original);
        String destination = StringUtils.hasText(targetTopic)
                ? targetTopic.trim()
                : MixAll.getRetryTopic(group);
        SendMessageDTO request = SendMessageDTO.builder()
                .instanceId(target)
                .topic(destination)
                .tag(original.getTag())
                .key(original.getKey())
                .body(original.getBody())
                .properties(redeliveryProperties(original.getProperties()))
                .build();
        InstanceVO instance = ownershipGuard.requireInstance(target);
        boolean nativeRetry = (instance.getVendor() == null || instance.getVendor() == InstanceVendor.APACHE)
                && destination.startsWith(MixAll.RETRY_GROUP_TOPIC_PREFIX);
        String retrySourceTopic = nativeRetry ? retrySourceTopic(original) : null;
        List<Resource> resources = new ArrayList<>(List.of(new Resource(Kind.GROUP, group),
                ownershipGuard.topicResource(original.getTopic()), ownershipGuard.topicResource(destination)));
        if (retrySourceTopic != null && !retrySourceTopic.equals(original.getTopic())) {
            resources.add(ownershipGuard.topicResource(retrySourceTopic));
        }
        resources.forEach(resource -> ownershipGuard.checkOwnerInDomain(instance, resource, true));
        return ownershipGuard.withOwned(instance, resources, () -> sendMessage(request, retrySourceTopic));
    }

    private static String retrySourceTopic(MessageRecordVO original) {
        String sourceTopic = original.getTopic();
        if (sourceTopic != null && (sourceTopic.startsWith(MixAll.RETRY_GROUP_TOPIC_PREFIX)
                || sourceTopic.startsWith(MixAll.DLQ_GROUP_TOPIC_PREFIX))) {
            sourceTopic = original.getProperties() == null ? null
                    : original.getProperties().get(MessageConst.PROPERTY_RETRY_TOPIC);
        }
        if (!StringUtils.hasText(sourceTopic) || sourceTopic.startsWith(MixAll.RETRY_GROUP_TOPIC_PREFIX)
                || sourceTopic.startsWith(MixAll.DLQ_GROUP_TOPIC_PREFIX)) {
            throw new BusinessException(409,
                    "Source message has no original business topic for retry redelivery");
        }
        try {
            // Display-abbreviated values also fail the SDK topic length/character contract.
            Validators.checkTopic(sourceTopic);
            Validators.isSystemTopic(sourceTopic);
        } catch (MQClientException e) {
            throw new BusinessException(409,
                    "Source message has an invalid original business topic for retry redelivery");
        }
        return sourceTopic;
    }

    /**
     * A source loaded by {@link #findMessageForRedelivery} is the message explorer's display
     * projection, not the stored record: the body stops at {@code MAX_BODY_DISPLAY_BYTES}, a binary
     * body is replaced by Base64 text, and the property map is capped. Publishing that projection
     * stores different bytes and silently drops properties, so a lossy source is refused instead.
     * <p>The property check fires on the two loss modes the projection can prove. Reaching
     * {@link MessagePropertyDisplay#MAX_PROPERTIES} entries means whole entries were dropped: the
     * projection cannot say which ones, but the cap itself is the proof, and since
     * {@code limitProperties} sorts by key the lowercase user keys are exactly what is lost. An
     * abbreviated value on a visible user key is the other mode. System-reserved keys alone are
     * never enough — {@link #redeliveryProperties} discards them before the send, so a map that
     * stayed under the cap with intact values republishes the same user properties.
     * <p>Refuses display projections whose body or user properties cannot be republished exactly.
     */
    public void requireExactSourceMessage(MessageRecordVO original) {
        if (original.isBodyTruncated()) {
            throw new BusinessException(409,
                    "Source message body is truncated for display and cannot be redelivered exactly");
        }
        if ("BASE64".equalsIgnoreCase(original.getBodyEncoding())) {
            throw new BusinessException(409,
                    "Source message body is binary and cannot be redelivered exactly");
        }
        if (original.isPropertiesTruncated() && isPropertyDisplayCapReached(original.getProperties())) {
            throw new BusinessException(409,
                    "Source message properties reached the display cap, so whole entries were dropped "
                            + "and cannot be redelivered exactly");
        }
        if (original.isPropertiesTruncated() && hasAbbreviatedUserProperty(original.getProperties())) {
            throw new BusinessException(409,
                    "Source message properties are truncated for display and cannot be redelivered exactly");
        }
    }

    /**
     * True when the projection kept {@link MessagePropertyDisplay#MAX_PROPERTIES} entries, which
     * happens only if the raw map held more and the overflow was dropped whole.
     */
    private static boolean isPropertyDisplayCapReached(Map<String, String> properties) {
        return properties != null && properties.size() >= MessagePropertyDisplay.MAX_PROPERTIES;
    }

    /**
     * True when a <em>user</em> property visible in the display projection carries an abbreviated
     * value: republishing it would store a cut value. System-reserved keys are excluded —
     * {@link #redeliveryProperties} drops them before the send, abbreviated or not.
     */
    private static boolean hasAbbreviatedUserProperty(Map<String, String> properties) {
        if (properties == null || properties.isEmpty()) {
            return false;
        }
        return properties.entrySet().stream()
                .anyMatch(entry -> !isSystemProperty(entry.getKey())
                        && isAbbreviatedValue(entry.getValue()));
    }

    /**
     * Mirrors the display projection's abbreviation: any value whose rendered form ends in the
     * {@code ABBREVIATION_SUFFIX} marker was cut, whether it sits on a user or a system key.
     */
    private static boolean isAbbreviatedValue(String value) {
        return value != null && value.length() >= MessagePropertyDisplay.ABBREVIATION_SUFFIX.length()
                && value.endsWith(MessagePropertyDisplay.ABBREVIATION_SUFFIX);
    }

    /** Drops the system-reserved keys {@code Message.putUserProperty} would reject (§15.5.1 KEYS defect). */
    private static Map<String, String> redeliveryProperties(Map<String, String> properties) {
        if (properties == null || properties.isEmpty()) {
            return null;
        }
        Map<String, String> filtered = new LinkedHashMap<>();
        properties.forEach((key, value) -> {
            if (!isSystemProperty(key)) {
                filtered.put(key, value);
            }
        });
        return filtered;
    }

    private static boolean isSystemProperty(String key) {
        if (!StringUtils.hasText(key)) {
            return true;
        }
        return MessageConst.STRING_HASH_SET.contains(key)
                || key.startsWith("TIMER_")
                || key.startsWith(MixAll.RETRY_GROUP_TOPIC_PREFIX)
                || key.startsWith(MixAll.DLQ_GROUP_TOPIC_PREFIX);
    }

    /**
     * Loads the message-explorer record used as the redelivery source without exposing or
     * publishing its body. This is the explorer's <em>display projection</em>, not the stored
     * record: the body is capped and binary bodies are Base64-text, so
     * {@link #redeliverMessage(String, String, MessageRecordVO, String)} refuses lossy sources
     * instead of republishing them.
     */
    public MessageRecordVO findMessageForRedelivery(String instanceId, String sourceTopic, String msgId) {
        String messageId = requireName(msgId, "message id");
        List<MessageRecordVO> matches = messageService.queryMessages(
                instanceId, normalizeFilter(sourceTopic), messageId, null, null, null, null);
        return matches.stream()
                .filter(message -> messageId.equals(message.getMsgId()))
                .findFirst()
                .orElseThrow(() -> new BusinessException(404, "Message not found: " + messageId));
    }

    // ── ConsumerGroupVO ───────────────────────────────────────────────


    public List<ConsumerGroupVO> listConsumerGroups(String clusterId, String search) {
        return listConsumerGroups(null, clusterId, search);
    }

    public List<ConsumerGroupVO> listConsumerGroups(String instanceId, String clusterId, String search) {
        instanceId = normalizeInstanceId(instanceId);
        if (!StringUtils.hasText(instanceId) && StringUtils.hasText(clusterId)) {
            return metadataProvider.listConsumerGroups(normalizeFilter(clusterId), normalizeFilter(search));
        }
        return resolve(instanceId).listConsumerGroups(instanceId, normalizeFilter(search)).stream()
                .filter(group -> !StringUtils.hasText(clusterId) || clusterId.equals(group.getClusterId())).toList();
    }

    public PageResult<ConsumerGroupVO> listConsumerGroupsPage(String instanceId, String clusterId, String search,
                                                              int page, int pageSize) {
        return listConsumerGroupsPage(instanceId, clusterId, search, null, page, pageSize);
    }

    public PageResult<ConsumerGroupVO> listConsumerGroupsPage(String instanceId, String clusterId, String search,
                                                              String subscriptionMode, int page, int pageSize) {
        validatePagination(page, pageSize);
        instanceId = normalizeInstanceId(instanceId);
        String normalizedMode = normalizeSubscriptionMode(subscriptionMode);
        if (!StringUtils.hasText(instanceId) && StringUtils.hasText(clusterId)) {
            // Legacy cluster-scoped read without an instance: filter the mode over the full
            // inventory so the total describes the filtered result set, not one filtered page.
            if (normalizedMode != null) {
                List<ConsumerGroupVO> groups = metadataProvider.listConsumerGroups(
                        normalizeFilter(clusterId), normalizeFilter(search)).stream()
                        .filter(group -> group.getSubscriptionMode() != null
                                && normalizedMode.equals(group.getSubscriptionMode().name()))
                        .toList();
                long offset = Pagination.pageOffset(page, pageSize);
                int from = (int) Math.min(offset, groups.size());
                int to = from + (int) Math.min(pageSize, groups.size() - from);
                return PageResult.of(groups.subList(from, to), groups.size(), page, pageSize);
            }
            return metadataProvider.listConsumerGroupsPage(normalizeFilter(clusterId),
                    normalizeFilter(search), page, pageSize);
        }
        return resolve(instanceId).listConsumerGroupsPage(instanceId, normalizeFilter(clusterId),
                normalizeFilter(search), normalizedMode, page, pageSize);
    }

    /**
     * Canonicalises the requested mode so the in-memory path over a full inventory and the SQL
     * path over the page agree on the same spelling; an unknown value is passed through and simply
     * matches nothing on both.
     */
    private static String normalizeSubscriptionMode(String subscriptionMode) {
        if (!StringUtils.hasText(subscriptionMode) || "ALL".equals(subscriptionMode.trim())) {
            return null;
        }
        String trimmed = subscriptionMode.trim();
        for (SubscriptionMode mode : SubscriptionMode.values()) {
            if (mode.name().equalsIgnoreCase(trimmed)) {
                return mode.name();
            }
        }
        return trimmed;
    }


    public ConsumerGroupVO getConsumerGroup(String name) {
        return getConsumerGroup(null, name);
    }

    public ConsumerGroupVO getConsumerGroup(String instanceId, String name) {
        instanceId = normalizeInstanceId(instanceId);
        String groupName = requireName(name, "consumer group name");
        if (resolve(instanceId).vendor() != InstanceVendor.APACHE) {
            throw new BusinessException(501, "Consumer group detail is not supported for cloud instances");
        }
        return adminClient.getConsumerGroup(instanceId, groupName);
    }

    /**
     * Re-reads a single consumer group so an operator can refresh one row without reloading the
     * whole group list. Implementation queries the provider's list path with the group name as
     * the search filter and then exact-matches the name among the returned entries (no direct
     * per-group lookup exists that works for every vendor).
     *
     * <p>Returns {@code null} when the group no longer exists: a missing group is an empty
     * business state, not an RPC error, so the endpoint responds 200 with empty data and the
     * frontend keeps the existing row unchanged.
     */
    public ConsumerGroupVO refreshConsumerGroup(String instanceId, String name) {
        return findConsumerGroup(instanceId, name).orElse(null);
    }

    public Optional<ConsumerGroupVO> findConsumerGroup(String instanceId, String name) {
        String normalizedInstanceId = normalizeInstanceId(instanceId);
        String groupName = requireName(name, "consumer group name");
        return unique(listConsumerGroups(normalizedInstanceId, null, groupName).stream()
                .filter(group -> groupName.equals(group.getName())).toList(), "Consumer group " + groupName);
    }

    public List<ConsumerGroupVO> consumerGroupConfigurations(String instanceId, String name) {
        String groupName = requireName(name, "consumer group name");
        List<ConsumerGroupVO> groups = listConsumerGroups(instanceId, null, groupName).stream()
                .filter(group -> groupName.equals(group.getName())).toList();
        if (groups.isEmpty()) throw new BusinessException(404, "Consumer group not found: " + groupName);
        return groups;
    }

    /** Runtime statistics cover the Instance-wide group; repeated physical configurations are not summed. */
    public ConsumerGroupVO consumerGroupRuntimeView(String instanceId, String name) {
        List<ConsumerGroupVO> groups = consumerGroupConfigurations(instanceId, name);
        if (groups.size() == 1) return groups.get(0);
        ConsumerGroupVO runtime = getConsumerGroup(instanceId, name);
        runtime.setInstanceId(normalizeInstanceId(instanceId));
        return runtime;
    }

    public ConsumerGroupVO requireConsumerGroup(String instanceId, String name) {
        return findConsumerGroup(instanceId, name)
                .orElseThrow(() -> new BusinessException(404, "Consumer group not found: " + name));
    }

    private <T> Optional<T> unique(List<T> matches, String resource) {
        if (matches.size() > 1) throw new BusinessException(409,
                resource + " exists in multiple Broker clusters; a physical target is required for configuration changes");
        return matches.stream().findFirst();
    }


    public List<QueueProgressVO> getGroupProgress(String name) {
        return getGroupProgress(null, name);
    }

    public List<QueueProgressVO> getGroupProgress(String instanceId, String name) {
        instanceId = normalizeInstanceId(instanceId);
        String groupName = requireName(name, "consumer group name");
        return resolve(instanceId).getGroupProgress(instanceId, groupName);
    }


    public List<SubscriptionEntryVO> getGroupSubscriptions(String name) {
        return getGroupSubscriptions(null, name);
    }

    public List<SubscriptionEntryVO> getGroupSubscriptions(String instanceId, String name) {
        instanceId = normalizeInstanceId(instanceId);
        String groupName = requireName(name, "consumer group name");
        return resolve(instanceId).getGroupSubscriptions(instanceId, groupName);
    }


    public ConsumerGroupVO createConsumerGroup(ConsumerGroupVO group) {
        return saveConsumerGroup(group == null ? null : group.getInstanceId(), group, Operation.CREATE_GROUP,
                (provider, instanceId) -> provider.createConsumerGroup(instanceId, group));
    }

    public ConsumerGroupVO updateConsumerGroup(ConsumerGroupVO group) {
        return saveConsumerGroup(group == null ? null : group.getInstanceId(), group, Operation.UPDATE_GROUP,
                (provider, instanceId) -> provider.updateConsumerGroup(instanceId, group));
    }

    private ConsumerGroupVO saveConsumerGroup(String instanceId, ConsumerGroupVO group, String operation,
                                              BiFunction<InstanceProvider, String, ConsumerGroupVO> mutation) {
        ResourceOwnershipGuard.requireText(instanceId, "instanceId");
        if (group == null) {
            throw new BusinessException(400, "Group request is required");
        }
        group.setName(requireName(group.getName(), "groupName"));
        requireRegistrationText(group.getName(), MAX_REGISTRATION_NAME_CODE_POINTS, "groupName");
        String target = requireWriteInstance(instanceId, new Resource(Kind.GROUP, group.getName()),
                Operation.UPDATE_GROUP.equals(operation));
        group.setInstanceId(target);
        InstanceProvider provider = resolve(target);
        return executeWithAudit(provider, operation, ResourceType.GROUP,
                group.getName(), target, consumerGroupDetail(group), () -> mutation.apply(provider, target));
    }

    public ConsumerGroupSettingsVO getConsumerGroupSettings(String instanceId, String name) {
        instanceId = normalizeInstanceId(instanceId);
        requireApacheInstance(instanceId);
        return adminClient.getConsumerGroupSettings(instanceId, requireName(name, "consumer group name"));
    }

    public ConsumerGroupSettingsVO updateConsumerGroupSettings(String instanceId, String name,
                                                                 ConsumerGroupSettingsCommand command) {
        String groupName = requireName(name, "consumer group name");
        String target = requireWriteInstance(instanceId, new Resource(Kind.GROUP, groupName), true);
        return adminClient.updateConsumerGroupSettings(target, groupName, command);
    }


    public void deleteConsumerGroup(String name) {
        deleteConsumerGroup(null, name);
    }

    public void deleteConsumerGroup(String instanceId, String name) {
        String target = requireWriteInstance(instanceId,
                new Resource(Kind.GROUP, requireName(name, "groupName")), true);
        deleteConsumerGroup(target, name, (provider, groupName) -> provider.deleteConsumerGroup(target, groupName));
    }

    private void deleteConsumerGroup(String instanceId, String name, BiConsumer<InstanceProvider, String> mutation) {
        String groupName = requireName(name, "consumer group name");
        InstanceProvider provider = resolve(instanceId);
        executeWithAudit(provider, Operation.DELETE_GROUP, ResourceType.GROUP,
                groupName, instanceId, null, () -> mutation.accept(provider, groupName));
        // Derived topic cleanup is handled by the Apache layer inside the group ownership lock.
    }

    public void resetOffset(String name, long timestamp, String topic) {
        resetOffset(null, name, timestamp, topic);
    }

    public ResetConsumerOffsetPreviewVO previewResetOffset(String instanceId, String name,
                                                           long timestamp, String topic) {
        String groupName = requireName(name, "consumer group name");
        String topicName = requireName(topic, "topic name");
        String target = requireWriteInstance(instanceId, new Resource(Kind.GROUP, groupName), true);
        requireWriteInstance(target, ownershipGuard.topicResource(topicName), true);
        return resolve(target).previewResetOffset(target, groupName, timestamp, topicName);
    }

    public void resetOffset(String instanceId, String name, long timestamp, String topic) {
        String groupName = requireName(name, "consumer group name");
        String topicName = requireName(topic, "topic name");
        instanceId = requireWriteInstance(instanceId, new Resource(Kind.GROUP, groupName), true);
        requireWriteInstance(instanceId, ownershipGuard.topicResource(topicName), true);
        InstanceProvider provider = resolve(instanceId);
        String normalizedInstanceId = instanceId;
        executeWithAudit(provider, Operation.RESET_OFFSET, ResourceType.GROUP, groupName, instanceId,
                "topic=" + topicName + ", timestamp=" + timestamp,
                () -> provider.resetOffset(normalizedInstanceId, groupName, timestamp, topicName));
    }

    /**
     * Advances a consumer group's offsets to the current time. When topic is omitted every
     * currently registered subscription is advanced independently.
     */
    public List<String> skipAccumulated(String instanceId, String name, String topic) {
        String groupName = requireName(name, "consumer group name");
        String target = requireWriteInstance(instanceId, new Resource(Kind.GROUP, groupName), true);
        List<String> topics = resolveSkipAccumulatedTopics(target, groupName, topic);
        topics.forEach(subscriptionTopic -> requireWriteInstance(target,
                ownershipGuard.topicResource(subscriptionTopic), true));
        long timestamp = System.currentTimeMillis();
        topics.forEach(subscriptionTopic -> resetOffset(target, groupName, timestamp, subscriptionTopic));
        return topics;
    }

    /** Resolves the exact topic scope used by skip-accumulated without changing offsets. */
    public List<String> resolveSkipAccumulatedTopics(String instanceId, String name, String topic) {
        String groupName = requireName(name, "consumer group name");
        List<String> topics = StringUtils.hasText(topic)
                ? List.of(topic.trim())
                : getGroupSubscriptions(instanceId, groupName).stream()
                        .map(SubscriptionEntryVO::getTopic)
                        .filter(StringUtils::hasText)
                        .map(String::trim)
                        .distinct()
                        .toList();
        if (topics.isEmpty()) {
            throw new BusinessException(404, "No subscribed topics found for consumer group: " + groupName);
        }
        return topics;
    }


    /**
     * Every metadata operation goes through the provider registry; a blank instance id keeps the
     * legacy global behavior by defaulting to the Apache provider.
     */
    private InstanceProvider resolve(String instanceId) {
        return providerRegistry.byInstanceId(instanceId)
                .orElseGet(() -> providerRegistry.forVendor(InstanceVendor.APACHE));
    }

    private void requireApacheInstance(String instanceId) {
        if (resolve(instanceId).vendor() != InstanceVendor.APACHE) {
            throw new BusinessException(501, "Consumer group settings are not supported for cloud instances");
        }
    }

    private String normalizeFilter(String value) {
        return !StringUtils.hasText(value) ? null : value.trim();
    }

    private void validatePagination(int page, int pageSize) {
        if (page < 1) {
            throw new BusinessException(400, "page must be greater than zero");
        }
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new BusinessException(400, "pageSize must be between 1 and " + MAX_PAGE_SIZE);
        }
    }

    private void requireTopic(TopicVO topic) {
        if (topic == null) {
            throw new BusinessException(400, "Topic request is required");
        }
        topic.setName(requireName(topic.getName(), "topicName"));
        requireRegistrationText(topic.getName(), MAX_REGISTRATION_NAME_CODE_POINTS, "topicName");
        requireRegistrationText(topic.getRemark(), MAX_TOPIC_REMARK_CODE_POINTS, "remark");
    }

    private String requireWriteInstance(String instanceId, Resource resource, boolean required) {
        ResourceOwnershipGuard.requireText(instanceId, "instanceId");
        InstanceVO instance = ownershipGuard.requireInstance(instanceId);
        // Ownership guard applies to open-source Apache instances only; cloud calls are isolated by their own instance id.
        if (instance.getVendor() == null || instance.getVendor() == InstanceVendor.APACHE) {
            if (required) {
                ownershipGuard.checkOwnerInDomain(instance, resource, true);
            }
            ownershipGuard.requireSupportedProvider(instance);
        }
        return instance.getName();
    }

    /**
     * Single funnel for every send and redelivery, ahead of the provider dispatch, so the empty-body
     * contract holds for cloud vendors too and for DTOs built internally (a stored message may carry a
     * {@code null} body) rather than only for HTTP requests that bean validation already screens.
     */
    private void requireSendMessageRequest(SendMessageDTO request) {
        if (request == null) {
            throw new BusinessException(400, "Topic send message request is required");
        }
        // isEmpty(), deliberately not requireName/hasText: a whitespace-only body such as " \t\n" is a
        // legitimate payload and must reach the broker verbatim instead of being rejected or trimmed.
        if (request.getBody() == null || request.getBody().isEmpty()) {
            throw new BusinessException(400, "body must not be empty");
        }
    }

    private static final int MAX_IMPORT_GROUPS = 100;

    public ImportConsumerGroupsResultVO importConsumerGroups(String instanceId,
                                                             List<CreateConsumerGroupDTO> groups) {
        if (!StringUtils.hasText(instanceId)) {
            throw new BusinessException(400, "instanceId is required");
        }
        if (groups == null || groups.isEmpty()) {
            throw new BusinessException(400, "groups is required");
        }
        if (groups.size() > MAX_IMPORT_GROUPS) {
            throw new BusinessException(400, "At most 100 consumer groups are allowed per import");
        }

        String normalizedInstanceId = normalizeInstanceId(instanceId);
        List<ConsumerGroupVO> imported = new ArrayList<>();
        List<ImportConsumerGroupsResultVO.Failure> failures = new ArrayList<>();
        for (int index = 0; index < groups.size(); index++) {
            CreateConsumerGroupDTO request = groups.get(index);
            String name = request == null ? null : request.getName();
            try {
                if (request == null) {
                    throw new BusinessException(400, "consumer group request is required");
                }
                ConsumerGroupVO group = request.toConsumerGroupVO();
                group.setInstanceId(normalizedInstanceId);
                imported.add(saveConsumerGroup(normalizedInstanceId, group, Operation.CREATE_GROUP,
                        (provider, target) -> provider.importConsumerGroup(target, group)));
            } catch (Exception exception) {
                failures.add(ImportConsumerGroupsResultVO.Failure.builder()
                        .index(index)
                        .name(name)
                        .message(StringUtils.hasText(exception.getMessage())
                                ? exception.getMessage() : "Failed to create consumer group")
                        .build());
            }
        }

        return ImportConsumerGroupsResultVO.builder()
                .imported(imported.size())
                .failed(failures.size())
                .groups(imported)
                .failures(failures)
                .build();
    }

    public String exportConsumerGroups(String instanceId, String clusterId, String search, String subscriptionMode,
                                       List<String> names) {
        instanceId = normalizeInstanceId(instanceId);
        List<ConsumerGroupVO> groups = new ArrayList<>(listConsumerGroups(instanceId, clusterId, search));
        Set<String> selectedNames = new HashSet<>(names == null ? List.of() : names);
        if (!selectedNames.isEmpty()) {
            groups.removeIf(group -> !selectedNames.contains(group.getName()));
        }
        if (StringUtils.hasText(subscriptionMode) && !"ALL".equals(subscriptionMode)) {
            groups.removeIf(group -> !subscriptionMode.equals(toText(group.getSubscriptionMode())));
        }

        groups.sort(this::compareNames);
        return buildConsumerGroupCsv(groups);
    }

    private int compareNames(ConsumerGroupVO left, ConsumerGroupVO right) {
        String leftName = left.getName() == null ? "" : left.getName();
        String rightName = right.getName() == null ? "" : right.getName();
        return leftName.compareTo(rightName);
    }

    private String buildConsumerGroupCsv(List<ConsumerGroupVO> groups) {
        StringBuilder csv = new StringBuilder();
        CsvUtil.appendRow(csv, "Name", "Namespace", "Cluster ID", "Subscription Mode", "Consume Type",
                "Online Instances", "Total Lag", "Delay Seconds", "Subscription Data Type",
                "Delivery Order Type", "Retry Max Times", "Subscribed Topics", "Created At", "Updated At");
        for (ConsumerGroupVO group : groups) {
            CsvUtil.appendRow(csv, group.getName(), group.getNamespace(), group.getClusterId(),
                    toText(group.getSubscriptionMode()), toText(group.getConsumeType()),
                    onlineInstancesText(group.getOnlineInstances()), lagText(group.getTotalLag()),
                    group.getDelaySeconds(), group.getSubscriptionDataType(), group.getDeliveryOrderType(),
                    group.getRetryMaxTimes(),
                    String.join(";", group.getSubscribedTopics() == null ? List.of() : group.getSubscribedTopics()),
                    group.getGmtCreate(), group.getGmtModified());
        }
        return csv.toString();
    }

    private static String lagText(long totalLag) {
        return totalLag == ConsumerLagResolver.UNKNOWN ? "unknown" : String.valueOf(totalLag);
    }

    private static String onlineInstancesText(int onlineInstances) {
        return onlineInstances < 0 ? "unknown" : String.valueOf(onlineInstances);
    }

    private String toText(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof SubscriptionMode mode) {
            return mode.name();
        }
        return value.toString();
    }

    private static final int MAX_IMPORT_TOPICS = 100;

    public ImportTopicsResultVO importTopics(String instanceId, List<CreateTopicDTO> topics) {
        if (!StringUtils.hasText(instanceId)) {
            throw new BusinessException(400, "instanceId is required");
        }
        if (topics == null || topics.isEmpty()) {
            throw new BusinessException(400, "topics is required");
        }
        if (topics.size() > MAX_IMPORT_TOPICS) {
            throw new BusinessException(400, "At most 100 topics are allowed per import");
        }

        String normalizedInstanceId = normalizeInstanceId(instanceId);
        List<TopicVO> imported = new ArrayList<>();
        List<ImportTopicsResultVO.Failure> failures = new ArrayList<>();
        for (int index = 0; index < topics.size(); index++) {
            CreateTopicDTO request = topics.get(index);
            String name = request == null ? null : request.getName();
            try {
                if (request == null) {
                    throw new BusinessException(400, "topic request is required");
                }
                TopicVO topic = request.toTopicVO();
                topic.setInstanceId(normalizedInstanceId);
                imported.add(saveTopic(normalizedInstanceId, topic, true));
            } catch (Exception exception) {
                failures.add(ImportTopicsResultVO.Failure.builder()
                        .index(index)
                        .name(name)
                        .message(StringUtils.hasText(exception.getMessage())
                                ? exception.getMessage() : "Failed to create topic")
                        .build());
            }
        }

        return ImportTopicsResultVO.builder()
                .imported(imported.size())
                .failed(failures.size())
                .topics(imported)
                .failures(failures)
                .build();
    }

    public String exportTopics(String instanceId, String clusterId, String type, String search, List<String> names) {
        instanceId = normalizeInstanceId(instanceId);
        List<TopicVO> topics = new ArrayList<>(listTopics(instanceId, clusterId, type, search));
        Set<String> selectedNames = new HashSet<>(names == null ? List.of() : names);
        if (!selectedNames.isEmpty()) {
            topics.removeIf(topic -> !selectedNames.contains(topic.getName()));
        }
        topics.sort((left, right) -> compareNames(left.getName(), right.getName()));
        return buildTopicCsv(topics);
    }

    private int compareNames(String left, String right) {
        String leftName = left == null ? "" : left;
        String rightName = right == null ? "" : right;
        return leftName.compareTo(rightName);
    }

    private String buildTopicCsv(List<TopicVO> topics) {
        StringBuilder csv = new StringBuilder();
        CsvUtil.appendRow(csv, "Name", "Namespace", "Type", "Cluster ID", "Write Queues", "Read Queues",
                "Permission", "Message Count", "TPS", "Consumer Groups", "Remark", "Created At", "Updated At");
        for (TopicVO topic : topics) {
            CsvUtil.appendRow(csv, topic.getName(), topic.getNamespace(), toText(topic.getType()), topic.getClusterId(),
                    topic.getWriteQueues(), topic.getReadQueues(), toText(topic.getPerm()), topic.getMessageCount(),
                    topic.getTps(), topic.getConsumerGroupCount(), topic.getRemark(),
                    topic.getGmtCreate(), topic.getGmtModified());
        }
        return csv.toString();
    }

    private String requireName(String value, String fieldName) {
        if (!StringUtils.hasText(value)) {
            throw new BusinessException(400, fieldName + " is required");
        }
        return value.trim();
    }

    /**
     * Bounds a value to the width of the registration column that stores it. Letting a longer value
     * through does not store it: MySQL rejects the write, so the caller would receive a 500 from the
     * persistence layer instead of the validation error the surrounding paths already return.
     * Counted in code points, the unit MySQL counts a {@code varchar} in.
     */
    private static void requireRegistrationText(String value, int maxCodePoints, String fieldName) {
        if (TextBounds.codePointCount(value) > maxCodePoints) {
            throw new BusinessException(400, fieldName + " must not exceed " + maxCodePoints + " characters");
        }
    }

    private String topicDetail(TopicVO topic) {
        return "type=" + optionalDetail(topic.getType())
                + ", writeQueues=" + topic.getWriteQueues()
                + ", readQueues=" + topic.getReadQueues()
                + ", perm=" + optionalDetail(topic.getPerm());
    }

    private String consumerGroupDetail(ConsumerGroupVO group) {
        if (group == null) {
            return null;
        }
        return "consumeType=" + optionalDetail(group.getConsumeType())
                + ", subscriptionMode=" + optionalDetail(group.getSubscriptionMode())
                + ", retryMaxTimes=" + group.getRetryMaxTimes();
    }

    private String optionalDetail(Object value) {
        if (value == null) {
            return "-";
        }
        String text = value.toString();
        return StringUtils.hasText(text) ? text.trim() : "-";
    }

    private <T> T executeWithAudit(InstanceProvider provider, String operation, String resourceType,
                                   String resourceName, String instanceId, String detail, Supplier<T> action) {
        if (provider.vendor() == InstanceVendor.APACHE) {
            return action.get();
        }
        try {
            T result = action.get();
            recordAudit(operation, resourceType, resourceName, instanceId, detail, Result.SUCCESS, null);
            return result;
        } catch (RuntimeException failure) {
            recordAudit(operation, resourceType, resourceName, instanceId, detail, Result.FAILED,
                    failure.getMessage());
            throw failure;
        }
    }

    private void executeWithAudit(InstanceProvider provider, String operation, String resourceType,
                                  String resourceName, String instanceId, String detail, Runnable action) {
        executeWithAudit(provider, operation, resourceType, resourceName, instanceId, detail, () -> {
            action.run();
            return null;
        });
    }

    private void recordAudit(String operation, String resourceType, String resourceName, String instanceId,
                             String detail, String result, String errorMessage) {
        try {
            var instance = instanceResolver.findByIdentifier(instanceId).orElse(null);
            operationAuditService.record(operation, resourceType, resourceName,
                    instance == null ? instanceId : instance.getName(), detail, result, errorMessage);
        } catch (Exception auditFailure) {
            log.warn("Failed to record audit operation={} resource={}: {}", operation, resourceName,
                    auditFailure.getMessage());
        }
    }
}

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

import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.common.message.MessageConst;
import org.apache.rocketmq.common.message.MessageQueue;
import org.apache.rocketmq.remoting.protocol.ResponseCode;
import org.apache.rocketmq.remoting.protocol.admin.TopicOffset;
import org.apache.rocketmq.remoting.protocol.admin.TopicStatsTable;
import org.apache.rocketmq.tools.admin.MQAdminExt;
import org.apache.rocketmq.studio.audit.OperationAuditService;
import org.apache.rocketmq.studio.instance.InstanceVO;
import org.apache.rocketmq.studio.instance.ResourceOwnershipGuard;
import org.apache.rocketmq.studio.cluster.broker.MqAdminExtFactory;
import org.apache.rocketmq.studio.cluster.broker.RuntimeAdminClientResolver;
import org.apache.rocketmq.studio.common.domain.PageResult;
import org.apache.rocketmq.studio.common.domain.enums.ConsumeType;
import org.apache.rocketmq.studio.common.domain.enums.InstanceVendor;
import org.apache.rocketmq.studio.common.domain.enums.SubscriptionMode;
import org.apache.rocketmq.studio.common.domain.enums.TopicPerm;
import org.apache.rocketmq.studio.common.domain.enums.TopicType;
import org.apache.rocketmq.studio.common.exception.BusinessException;
import org.apache.rocketmq.studio.common.util.MessagePropertyDisplay;
import org.apache.rocketmq.studio.instance.group.ConsumerGroupVO;
import org.apache.rocketmq.studio.instance.group.CreateConsumerGroupDTO;
import org.apache.rocketmq.studio.instance.group.ImportConsumerGroupsResultVO;
import org.apache.rocketmq.studio.instance.group.ResetConsumerOffsetPreviewVO;
import org.apache.rocketmq.studio.instance.group.SubscriptionEntryVO;
import org.apache.rocketmq.studio.instance.message.MessageRecordVO;
import org.apache.rocketmq.studio.instance.message.MessageService;

import org.apache.rocketmq.studio.provider.InstanceProvider;
import org.apache.rocketmq.studio.provider.InstanceProviderRegistry;
import org.apache.rocketmq.studio.provider.apache.AdminClient;
import org.apache.rocketmq.studio.provider.apache.MetadataProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MetadataServiceTest {

    @Mock
    private MetadataProvider metadataProvider;

    @Mock
    private AdminClient adminClient;

    @Mock
    private InstanceProviderRegistry providerRegistry;

    @Mock
    private InstanceProvider apacheProvider;

    @Mock
    private InstanceProvider cloudProvider;

    @Mock
    private org.apache.rocketmq.studio.instance.InstanceResolver instanceResolver;

    @Mock
    private OperationAuditService operationAuditService;

    @Mock
    private MessageService messageService;

    @Mock
    private RuntimeAdminClientResolver runtimeAdminClientResolver;

    @Mock
    private ResourceOwnershipGuard ownershipGuard;

    @Mock
    private org.apache.rocketmq.studio.provider.LiteTopicProvider liteTopicProvider;

    @InjectMocks
    private MetadataService metadataService;

    @Test
    void redeliverMessageShouldCopyApplicationPayloadWithoutExposingOriginalMetadata() {
        MessageRecordVO original = MessageRecordVO.builder()
                .msgId("msg-original")
                .topic("orders")
                .tag("paid")
                .key("order-1")
                .body("payload")
                .properties(Map.of("tenant", "alpha"))
                .build();
        when(messageService.queryMessages(
                "instance-a", "orders", "msg-original", null, null, null, null))
                .thenReturn(List.of(original));
        when(apacheProvider.sendMessage(any(SendMessageDTO.class)))
                .thenReturn(SendMessageVO.builder().msgId("msg-new").build());

        SendMessageVO result = metadataService.redeliverMessage(
                "instance-a", "group-a", "orders", "msg-original", "orders-retry");

        assertThat(result.getMsgId()).isEqualTo("msg-new");
        ArgumentCaptor<SendMessageDTO> request = ArgumentCaptor.forClass(SendMessageDTO.class);
        verify(apacheProvider).sendMessage(request.capture());
        assertThat(request.getValue().getTopic()).isEqualTo("orders-retry");
        assertThat(request.getValue().getTag()).isEqualTo("paid");
        assertThat(request.getValue().getKey()).isEqualTo("order-1");
        assertThat(request.getValue().getBody()).isEqualTo("payload");
        assertThat(request.getValue().getProperties()).containsEntry("tenant", "alpha");
    }

    @Test
    void redeliverMessageShouldDefaultToGroupRetryTopicTest() {
        MessageRecordVO original = MessageRecordVO.builder()
                .msgId("msg-original")
                .topic("orders")
                .body("payload")
                .build();
        when(messageService.queryMessages(
                "instance-a", "orders", "msg-original", null, null, null, null))
                .thenReturn(List.of(original));
        when(apacheProvider.sendMessage(any(SendMessageDTO.class)))
                .thenReturn(SendMessageVO.builder().msgId("msg-new").build());

        metadataService.redeliverMessage("instance-a", "group-a", "orders", "msg-original", null);

        ArgumentCaptor<SendMessageDTO> request = ArgumentCaptor.forClass(SendMessageDTO.class);
        verify(apacheProvider).sendMessage(request.capture());
        assertThat(request.getValue().getTopic()).isEqualTo("%RETRY%group-a");
    }

    @ParameterizedTest
    @ValueSource(strings = {"orders", "%DLQ%group-a"})
    void redeliveryPreservesCloudSendContractTest(String sourceTopic) {
        MessageRecordVO source = MessageRecordVO.builder().topic(sourceTopic).body("payload")
                .properties(Map.of("tenant", "alpha")).build();
        when(cloudProvider.sendMessage(any())).thenReturn(SendMessageVO.builder().msgId("cloud-msg").build());

        SendMessageVO result = metadataService.redeliverMessage("cloud-instance", "group-a", source, null);

        assertThat(result.getMsgId()).isEqualTo("cloud-msg");
        ArgumentCaptor<SendMessageDTO> request = ArgumentCaptor.forClass(SendMessageDTO.class);
        verify(cloudProvider).sendMessage(request.capture());
        assertThat(request.getValue().getTopic()).isEqualTo("%RETRY%group-a");
        assertThat(request.getValue().getProperties()).containsOnlyKeys("tenant");
    }

    @ParameterizedTest
    @NullAndEmptySource
    void cloudRedeliveryOfAnEmptySourceBodyIsRejectedTest(String sourceBody) {
        // Redelivery builds its DTO internally, so the @NotEmpty screening on the HTTP send request
        // never sees it, and a stored message legitimately reports a null body. Without the guard in
        // requireSendMessageRequest a cloud instance would forward the empty payload to the vendor
        // SDK and surface its failure instead of a local 400.
        MessageRecordVO source = MessageRecordVO.builder().topic("orders").body(sourceBody)
                .properties(Map.of("tenant", "alpha")).build();

        assertThatThrownBy(() -> metadataService.redeliverMessage("cloud-instance", "group-a", source, null))
                .isInstanceOf(BusinessException.class)
                .hasMessage("body must not be empty")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(400));

        verifyNoInteractions(cloudProvider);
    }

    @Test
    void redeliverMessageShouldFilterSystemReservedPropertiesTest() {
        // §15.5.1: copying KEYS/TAGS/UNIQ_KEY verbatim makes putUserProperty reject the send.
        MessageRecordVO original = MessageRecordVO.builder()
                .msgId("msg-original")
                .topic("orders")
                .tag("paid")
                .key("order-1")
                .body("payload")
                .properties(Map.ofEntries(
                        Map.entry(MessageConst.PROPERTY_KEYS, "order-1"),
                        Map.entry(MessageConst.PROPERTY_TAGS, "paid"),
                        Map.entry(MessageConst.PROPERTY_UNIQ_CLIENT_MESSAGE_ID_KEYIDX, "uniq"),
                        Map.entry(MessageConst.PROPERTY_WAIT_STORE_MSG_OK, "true"),
                        Map.entry(MessageConst.PROPERTY_DELAY_TIME_LEVEL, "3"),
                        Map.entry(MessageConst.PROPERTY_RETRY_TOPIC, "orders"),
                        Map.entry(MessageConst.PROPERTY_TIMER_DELIVER_MS, "1700000000000"),
                        Map.entry("%RETRY%group-a", "x"),
                        Map.entry("%DLQ%group-a", "y"),
                        Map.entry("tenant", "alpha")))
                .build();
        when(messageService.queryMessages(
                "instance-a", "orders", "msg-original", null, null, null, null))
                .thenReturn(List.of(original));
        when(apacheProvider.sendMessage(any(SendMessageDTO.class)))
                .thenReturn(SendMessageVO.builder().msgId("msg-new").build());

        metadataService.redeliverMessage("instance-a", "group-a", "orders", "msg-original", "orders-copy");

        ArgumentCaptor<SendMessageDTO> request = ArgumentCaptor.forClass(SendMessageDTO.class);
        verify(apacheProvider).sendMessage(request.capture());
        assertThat(request.getValue().getProperties())
                .containsExactlyInAnyOrderEntriesOf(Map.of("tenant", "alpha"));
        assertThat(request.getValue().getTag()).isEqualTo("paid");
        assertThat(request.getValue().getKey()).isEqualTo("order-1");
    }

    @Test
    void redeliverMessageShouldRefuseATruncatedSourceBodyTest() {
        // The message explorer hands out a display projection whose body stops at 64 KiB; publishing
        // that projection as the redelivered payload drops the rest of the source message.
        MessageRecordVO original = MessageRecordVO.builder()
                .msgId("msg-original")
                .topic("orders")
                .body("x".repeat(65536))
                .bodyEncoding("UTF-8")
                .bodyTruncated(true)
                .build();
        when(messageService.queryMessages(
                "instance-a", "orders", "msg-original", null, null, null, null))
                .thenReturn(List.of(original));

        assertThatThrownBy(() -> metadataService.redeliverMessage(
                "instance-a", "group-a", "orders", "msg-original", "orders-copy"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("truncated")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(apacheProvider, never()).sendMessage(any(SendMessageDTO.class));
    }

    @Test
    void redeliverMessageShouldRefuseABase64SourceBodyTest() {
        // A binary body is projected as Base64 text; republishing that text stores different bytes.
        MessageRecordVO original = MessageRecordVO.builder()
                .msgId("msg-original")
                .topic("orders")
                .body("AAECAwQ=")
                .bodyEncoding("BASE64")
                .build();
        when(messageService.queryMessages(
                "instance-a", "orders", "msg-original", null, null, null, null))
                .thenReturn(List.of(original));

        assertThatThrownBy(() -> metadataService.redeliverMessage(
                "instance-a", "group-a", "orders", "msg-original", null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("binary")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(apacheProvider, never()).sendMessage(any(SendMessageDTO.class));
    }

    @Test
    void redeliverMessageShouldRefuseATruncatedSourcePropertySetTest() {
        // The flag is true AND a visible user property carries an abbreviated value: the
        // user-property set really is incomplete, so the redelivery must be refused.
        MessageRecordVO original = MessageRecordVO.builder()
                .msgId("msg-original")
                .topic("orders")
                .body("payload")
                .properties(Map.of("tenant", "alpha..."))
                .propertiesTruncated(true)
                .build();
        when(messageService.queryMessages(
                "instance-a", "orders", "msg-original", null, null, null, null))
                .thenReturn(List.of(original));

        assertThatThrownBy(() -> metadataService.redeliverMessage(
                "instance-a", "group-a", "orders", "msg-original", null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("properties")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(apacheProvider, never()).sendMessage(any(SendMessageDTO.class));
    }

    @Test
    void redeliverMessageShouldAllowATruncatedFlagCausedOnlyBySystemPropertiesTest() {
        // propertiesTruncated is computed over the raw map including broker system keys, but
        // redelivery discards system keys anyway: with no visible user property abbreviated,
        // the user-property set is intact and the redelivery must go through.
        Map<String, String> properties = new HashMap<>();
        properties.put(MessageConst.PROPERTY_KEYS, "order-1");
        properties.put(MessageConst.PROPERTY_UNIQ_CLIENT_MESSAGE_ID_KEYIDX, "uniq");
        properties.put(MessageConst.PROPERTY_REAL_TOPIC, "orders");
        properties.put("tenant", "alpha");
        MessageRecordVO original = MessageRecordVO.builder()
                .msgId("msg-original")
                .topic("orders")
                .body("payload")
                .properties(properties)
                .propertiesTruncated(true)
                .build();
        when(messageService.queryMessages(
                "instance-a", "orders", "msg-original", null, null, null, null))
                .thenReturn(List.of(original));
        when(apacheProvider.sendMessage(any(SendMessageDTO.class)))
                .thenReturn(SendMessageVO.builder().msgId("msg-new").build());

        metadataService.redeliverMessage("instance-a", "group-a", "orders", "msg-original", null);

        ArgumentCaptor<SendMessageDTO> request = ArgumentCaptor.forClass(SendMessageDTO.class);
        verify(apacheProvider).sendMessage(request.capture());
        assertThat(request.getValue().getProperties()).containsExactlyEntriesOf(Map.of("tenant", "alpha"));
    }

    @Test
    void redeliverMessageShouldAllowATruncatedFlagWithAnIntactUserPropertySetBelowTheCapTest() {
        // MessageConst.STRING_HASH_SET holds 54 system keys, so this projection stays below the
        // 64-entry cap; with no abbreviated value the two user properties are provably intact.
        Map<String, String> properties = new HashMap<>();
        for (String key : MessageConst.STRING_HASH_SET) {
            properties.put(key, "v");
        }
        properties.put("tenant", "alpha");
        properties.put("region", "cn-hangzhou");
        assertThat(properties).hasSizeLessThan(MessagePropertyDisplay.MAX_PROPERTIES);
        MessageRecordVO original = MessageRecordVO.builder()
                .msgId("msg-original")
                .topic("orders")
                .body("payload")
                .properties(properties)
                .propertiesTruncated(true)
                .build();
        when(messageService.queryMessages(
                "instance-a", "orders", "msg-original", null, null, null, null))
                .thenReturn(List.of(original));
        when(apacheProvider.sendMessage(any(SendMessageDTO.class)))
                .thenReturn(SendMessageVO.builder().msgId("msg-new").build());

        metadataService.redeliverMessage("instance-a", "group-a", "orders", "msg-original", null);

        ArgumentCaptor<SendMessageDTO> request = ArgumentCaptor.forClass(SendMessageDTO.class);
        verify(apacheProvider).sendMessage(request.capture());
        assertThat(request.getValue().getProperties())
                .containsExactlyInAnyOrderEntriesOf(Map.of("tenant", "alpha", "region", "cn-hangzhou"));
    }

    @Test
    void redeliverMessageShouldRefuseAPropertySetThatReachedTheDisplayCapTest() {
        // A projection holding exactly MAX_PROPERTIES entries can only come from a raw map that
        // had more, and limitProperties dropped the overflow whole - sorted by key, that overflow
        // is the lowercase user keys, so the republished message would carry fewer properties.
        Map<String, String> properties = new HashMap<>();
        for (String key : MessageConst.STRING_HASH_SET) {
            properties.put(key, "v");
        }
        for (int i = properties.size(); i < MessagePropertyDisplay.MAX_PROPERTIES; i++) {
            properties.put("user" + i, "v");
        }
        assertThat(properties).hasSize(MessagePropertyDisplay.MAX_PROPERTIES);
        MessageRecordVO original = MessageRecordVO.builder()
                .msgId("msg-original")
                .topic("orders")
                .body("payload")
                .properties(properties)
                .propertiesTruncated(true)
                .build();
        when(messageService.queryMessages(
                "instance-a", "orders", "msg-original", null, null, null, null))
                .thenReturn(List.of(original));

        assertThatThrownBy(() -> metadataService.redeliverMessage(
                "instance-a", "group-a", "orders", "msg-original", null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("display cap")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(409));

        verify(apacheProvider, never()).sendMessage(any(SendMessageDTO.class));
    }

    @Test
    void redeliverMessageShouldAllowNonSystemPropertiesWhoseValuesEndInEllipsisTest() {
        // A complete user value can legitimately end in "...": without propertiesTruncated the
        // abbreviation marker alone must never refuse a redelivery.
        MessageRecordVO original = MessageRecordVO.builder()
                .msgId("msg-original")
                .topic("orders")
                .body("payload")
                .properties(Map.of("tenant", "alpha..."))
                .build();
        when(messageService.queryMessages(
                "instance-a", "orders", "msg-original", null, null, null, null))
                .thenReturn(List.of(original));
        when(apacheProvider.sendMessage(any(SendMessageDTO.class)))
                .thenReturn(SendMessageVO.builder().msgId("msg-new").build());

        metadataService.redeliverMessage("instance-a", "group-a", "orders", "msg-original", null);

        ArgumentCaptor<SendMessageDTO> request = ArgumentCaptor.forClass(SendMessageDTO.class);
        verify(apacheProvider).sendMessage(request.capture());
        assertThat(request.getValue().getProperties()).containsExactlyEntriesOf(Map.of("tenant", "alpha..."));
    }

    @Test
    void redeliverMessageShouldRejectBlankGroupNameTest() {
        assertThatThrownBy(() -> metadataService.redeliverMessage(
                "instance-a", " ", "orders", "msg-original", null))
                .isInstanceOf(BusinessException.class)
                .hasMessage("group name is required")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));

        verifyNoInteractions(messageService, adminClient);
    }

    @Test
    void skipAccumulatedShouldAdvanceEveryDistinctSubscription() {
        when(apacheProvider.getGroupSubscriptions("instance-a", "group-a"))
                .thenReturn(List.of(
                        SubscriptionEntryVO.builder().topic("orders").build(),
                        SubscriptionEntryVO.builder().topic("payments").build(),
                        SubscriptionEntryVO.builder().topic("orders").build()));

        List<String> topics = metadataService.skipAccumulated("instance-a", "group-a", null);

        assertThat(topics).containsExactly("orders", "payments");
        verify(apacheProvider).resetOffset(eq("instance-a"), eq("group-a"),
                org.mockito.ArgumentMatchers.anyLong(), eq("orders"));
        verify(apacheProvider).resetOffset(eq("instance-a"), eq("group-a"),
                org.mockito.ArgumentMatchers.anyLong(), eq("payments"));
    }

    @BeforeEach
    void configureReadRoutingAndExplicitWriteOwnership() {
        lenient().when(ownershipGuard.requireInstance(any())).thenAnswer(call -> {
            String name = ResourceOwnershipGuard.requireText(call.getArgument(0), "instanceId");
            return InstanceVO.builder().name(name).vendor("cloud-instance".equals(name)
                    ? InstanceVendor.TENCENT : InstanceVendor.APACHE).build();
        });
        lenient().when(ownershipGuard.topicResource(any())).thenCallRealMethod();
        lenient().doCallRealMethod().when(ownershipGuard).requireSupportedProvider(any());
        lenient().when(ownershipGuard.withOwned(any(), any(), any())).thenAnswer(call ->
                call.<java.util.function.Supplier<Object>>getArgument(2).get());
        lenient().when(providerRegistry.forVendor(InstanceVendor.APACHE)).thenReturn(apacheProvider);
        lenient().when(apacheProvider.vendor()).thenReturn(InstanceVendor.APACHE);
        lenient().when(apacheProvider.redeliverMessage(any(), anyString())).thenCallRealMethod();
        lenient().when(cloudProvider.vendor()).thenReturn(InstanceVendor.TENCENT);
        lenient().when(cloudProvider.redeliverMessage(any(), anyString())).thenCallRealMethod();
        lenient().when(providerRegistry.byInstanceId("instance-a")).thenReturn(java.util.Optional.of(apacheProvider));
        lenient().when(providerRegistry.byInstanceId("cloud-instance")).thenReturn(java.util.Optional.of(cloudProvider));
        lenient().when(instanceResolver.findByIdentifier(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(java.util.Optional.empty());
    }

    @Test
    void listTopicsShouldReturnTopicsFromProvider() {
        TopicVO topic = new TopicVO();
        topic.setName("test-topic");
        topic.setWriteQueues(8);
        topic.setReadQueues(8);

        when(metadataProvider.listTopics("cluster-1", "NORMAL", null)).thenReturn(List.of(topic));

        List<TopicVO> result = metadataService.listTopics("cluster-1", "NORMAL", null);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getName()).isEqualTo("test-topic");
        verify(metadataProvider).listTopics("cluster-1", "NORMAL", null);
    }

    @Test
    void listTopicsShouldReturnEmptyWhenNone() {
        when(apacheProvider.listTopics(null, null, "nonexistent")).thenReturn(List.of());

        List<TopicVO> result = metadataService.listTopics(null, null, "nonexistent");

        assertThat(result).isEmpty();
    }

    @Test
    void findTopicShouldExactMatchWithinProviderSearchResults() {
        TopicVO similar = new TopicVO();
        similar.setName("orders-archive");
        TopicVO topic = new TopicVO();
        topic.setName("orders");
        when(apacheProvider.listTopics("instance-a", null, "orders"))
                .thenReturn(List.of(similar, topic));

        assertThat(metadataService.findTopic("instance-a", null, " orders "))
                .hasValueSatisfying(found -> assertThat(found).isSameAs(topic));
        verify(apacheProvider).listTopics("instance-a", null, "orders");
    }

    @Test
    void listTopicsShouldNormalizeFiltersBeforeQueryingProvider() {
        TopicVO topic = new TopicVO();
        topic.setName("order-topic");
        when(metadataProvider.listTopics("cluster-1", "FIFO", "order")).thenReturn(List.of(topic));

        List<TopicVO> result = metadataService.listTopics(" cluster-1 ", " FIFO ", " order ");

        assertThat(result).containsExactly(topic);
        verify(metadataProvider).listTopics("cluster-1", "FIFO", "order");
    }

    @Test
    void listTopicsShouldTreatBlankFiltersAsUnspecified() {
        when(apacheProvider.listTopics(null, null, null)).thenReturn(List.of());

        List<TopicVO> result = metadataService.listTopics(" ", "\t", "");

        assertThat(result).isEmpty();
        verify(apacheProvider).listTopics(null, null, null);
    }

    @Test
    void listTopicsPageShouldApplyClusterFilterForInstanceScopedQueriesTest() {
        TopicVO clusterATopic = new TopicVO();
        clusterATopic.setName("orders-a");
        clusterATopic.setClusterId("cluster-a");
        when(apacheProvider.listTopicsPage("instance-a", "cluster-a", null, null, 1, 20))
                .thenReturn(PageResult.of(List.of(clusterATopic), 1, 1, 20));

        PageResult<TopicVO> result = metadataService.listTopicsPage(
                "instance-a", "cluster-a", null, null, 1, 20);

        assertThat(result.getItems()).containsExactly(clusterATopic);
        assertThat(result.getTotal()).isEqualTo(1);
        verify(apacheProvider).listTopicsPage("instance-a", "cluster-a", null, null, 1, 20);
    }

    @Test
    void topicWriteOperationsShouldRejectNullRequest() {
        assertThatThrownBy(() -> metadataService.createTopic(null))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Topic request is required")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));
        assertThatThrownBy(() -> metadataService.updateTopic(null))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Topic request is required")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));
        assertThatThrownBy(() -> metadataService.sendMessage(null))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Topic send message request is required")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));

        verifyNoInteractions(adminClient);
    }

    @Test
    void mutationsUseExplicitInstanceAndPreserveGroupTargetDispatch() {
        TopicVO topic = new TopicVO();
        topic.setName("orders");
        topic.setInstanceId("old-instance");
        ConsumerGroupVO group = new ConsumerGroupVO();
        group.setName("consumers");
        group.setInstanceId("instance-a");

        metadataService.createTopic("instance-a", topic);
        metadataService.updateTopic("instance-a", topic);
        metadataService.deleteTopic("instance-a", " orders ");
        metadataService.createConsumerGroup(group);
        metadataService.updateConsumerGroup(group);
        metadataService.deleteConsumerGroup("instance-a", " consumers ");

        assertThat(topic.getInstanceId()).isEqualTo("instance-a");
        assertThat(group.getInstanceId()).isEqualTo("instance-a");
        verify(apacheProvider).createTopic("instance-a", topic);
        verify(apacheProvider).updateTopic("instance-a", topic);
        verify(apacheProvider).deleteTopic("instance-a", "orders");
        verify(apacheProvider).createConsumerGroup("instance-a", group);
        verify(apacheProvider).updateConsumerGroup("instance-a", group);
        verify(apacheProvider).deleteConsumerGroup("instance-a", "consumers");
        // Derived cleanup must happen within the underlying group ownership lock; the common layer does not re-issue the delete.
        verify(apacheProvider, never()).deleteTopic("instance-a", "%DLQ%consumers");
        verifyNoInteractions(operationAuditService);
    }

    @Test
    void createTopicShouldDelegateToApacheProvider() {
        TopicVO input = new TopicVO();
        input.setName("new-topic");
        input.setInstanceId("instance-a");
        input.setWriteQueues(8);
        input.setReadQueues(8);

        TopicVO created = new TopicVO();
        created.setName("new-topic");
        created.setWriteQueues(8);
        created.setReadQueues(8);

        when(apacheProvider.createTopic(any(), any(TopicVO.class))).thenReturn(created);

        TopicVO result = metadataService.createTopic(input);

        assertThat(result.getName()).isEqualTo("new-topic");
        verify(apacheProvider).createTopic("instance-a", input);
        verifyNoInteractions(operationAuditService);
    }

    @Test
    void createTopicShouldRejectARemarkTheRegistrationColumnCannotStoreTest() {
        TopicVO input = new TopicVO();
        input.setName("orders");
        input.setWriteQueues(8);
        input.setReadQueues(8);
        input.setRemark("r".repeat(256));

        assertThatThrownBy(() -> metadataService.createTopic("instance-a", input))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("must not exceed 255 characters");

        verifyNoInteractions(apacheProvider);
    }

    @Test
    void createTopicShouldAcceptARemarkAtTheRegistrationColumnWidthTest() {
        TopicVO input = new TopicVO();
        input.setName("orders");
        input.setWriteQueues(8);
        input.setReadQueues(8);
        input.setRemark("r".repeat(255));
        when(apacheProvider.createTopic(eq("instance-a"), any(TopicVO.class))).thenReturn(input);

        assertThat(metadataService.createTopic("instance-a", input).getRemark()).hasSize(255);
        verify(apacheProvider).createTopic("instance-a", input);
    }

    @Test
    void createConsumerGroupShouldRejectANameTheRegistrationColumnCannotStoreTest() {
        ConsumerGroupVO group = new ConsumerGroupVO();
        group.setName("g".repeat(256));
        group.setInstanceId("instance-a");

        assertThatThrownBy(() -> metadataService.createConsumerGroup(group))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("must not exceed 255 characters");

        verifyNoInteractions(apacheProvider);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void createTopicShouldRejectSystemTopicNamesTest(boolean explicitInstance) {
        TopicVO systemTopic = new TopicVO();
        systemTopic.setName("TBW102");
        systemTopic.setWriteQueues(8);
        systemTopic.setReadQueues(8);

        assertThatThrownBy(() -> {
            if (explicitInstance) {
                metadataService.createTopic("instance-a", systemTopic);
            } else {
                metadataService.createTopic(systemTopic);
            }
        })
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("System topics cannot be created");

        verifyNoInteractions(apacheProvider, operationAuditService);
    }

    @Test
    void createTopicShouldPassLiteTtlMinutesToProviderTest() {
        lenient().when(liteTopicProvider.isSupported()).thenReturn(true);
        TopicVO input = new TopicVO();
        input.setName("chat");
        input.setInstanceId("instance-a");
        input.setType(TopicType.LITE);
        input.setLiteTtlMinutes(1440);
        when(apacheProvider.createTopic(any(), any(TopicVO.class))).thenReturn(input);

        TopicVO result = metadataService.createTopic(input);

        assertThat(result.getLiteTtlMinutes()).isEqualTo(1440);
        verify(apacheProvider).createTopic("instance-a", input);
    }

    @Test
    void createTopicRejectsLiteTtlMinutesForNonLiteTypesTest() {
        TopicVO input = new TopicVO();
        input.setName("orders");
        input.setInstanceId("instance-a");
        input.setType(TopicType.NORMAL);
        input.setLiteTtlMinutes(1440);

        assertThatThrownBy(() -> metadataService.createTopic(input))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getCode()).isEqualTo(400);
                    assertThat(error.getMessage()).contains("liteTtlMinutes is only accepted when type is LITE");
                });

        verifyNoInteractions(apacheProvider);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 43201})
    void createTopicRejectsLiteTtlMinutesOutsideBoundsTest(int ttlMinutes) {
        TopicVO input = new TopicVO();
        input.setName("chat");
        input.setInstanceId("instance-a");
        input.setType(TopicType.LITE);
        input.setLiteTtlMinutes(ttlMinutes);

        assertThatThrownBy(() -> metadataService.createTopic(input))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getCode()).isEqualTo(400);
                    assertThat(error.getMessage()).contains("liteTtlMinutes must be between 1 and 43200");
                });

        verifyNoInteractions(apacheProvider);
    }

    @Test
    void createTopicRejectsDollarInLiteParentNameTest() {
        TopicVO input = new TopicVO();
        input.setName("chat$room");
        input.setInstanceId("instance-a");
        input.setType(TopicType.LITE);
        input.setLiteTtlMinutes(1440);

        assertThatThrownBy(() -> metadataService.createTopic(input))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getCode()).isEqualTo(400);
                    assertThat(error.getMessage()).contains("must not contain '$'");
                });

        verifyNoInteractions(apacheProvider);
    }

    @Test
    void createTopicRejectsLiteWhenLiteTopicIsUnsupportedTest() {
        when(liteTopicProvider.isSupported()).thenReturn(false);
        TopicVO input = new TopicVO();
        input.setName("chat");
        input.setInstanceId("instance-a");
        input.setType(TopicType.LITE);
        input.setLiteTtlMinutes(1440);

        assertThatThrownBy(() -> metadataService.createTopic(input))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getCode()).isEqualTo(501);
                    assertThat(error.getMessage()).isEqualTo("LiteTopic is not supported by this provider");
                });

        verifyNoInteractions(apacheProvider);
    }

    @Test
    void updateTopicRejectsLiteTtlMinutesTest() {
        TopicVO input = new TopicVO();
        input.setName("chat");
        input.setInstanceId("instance-a");
        input.setType(TopicType.LITE);
        input.setLiteTtlMinutes(60);

        assertThatThrownBy(() -> metadataService.updateTopic(input))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getCode()).isEqualTo(400);
                    assertThat(error.getMessage()).contains("create-only");
                });

        verifyNoInteractions(apacheProvider);
    }

    @Test
    void createTopicRejectsLiteParentOnCloudVendorInstanceTest() {
        // A cloud OpenAPI has no lite.topic.expiration equivalent, so a LITE parent created there
        // would keep the broker's -1 (never expire) default and stay outside the vendor's control
        // plane. The gate is the same requireSupportedProvider the LiteTopic TTL write uses.
        TopicVO input = new TopicVO();
        input.setName("chat");
        input.setInstanceId("cloud-instance");
        input.setType(TopicType.LITE);
        input.setLiteTtlMinutes(1440);

        assertThatThrownBy(() -> metadataService.createTopic(input))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getCode()).isEqualTo(501);
                    assertThat(error.getMessage()).contains("Cloud resources are not registered");
                });

        verifyNoInteractions(apacheProvider, cloudProvider, operationAuditService);
    }

    @Test
    void createTopicDefaultsLiteTtlMinutesWhenOmittedTest() {
        lenient().when(liteTopicProvider.isSupported()).thenReturn(true);
        TopicVO input = new TopicVO();
        input.setName("chat");
        input.setInstanceId("instance-a");
        input.setType(TopicType.LITE);
        when(apacheProvider.createTopic(any(), any(TopicVO.class))).thenReturn(input);

        metadataService.createTopic(input);

        // Pinned to the literal so raising or lowering the default fails here: forwarding a LITE
        // create with no TTL would store the broker's -1, i.e. a parent that never expires.
        assertThat(input.getLiteTtlMinutes()).isEqualTo(1440);
        verify(apacheProvider).createTopic("instance-a", input);
    }

    @Test
    void apacheTopicWriteOperationsShouldNotDuplicateProviderAudit() {
        TopicVO topic = new TopicVO();
        topic.setName("orders");
        topic.setInstanceId("instance-a");
        topic.setWriteQueues(4);
        topic.setReadQueues(4);
        when(apacheProvider.updateTopic("instance-a", topic)).thenReturn(topic);
        SendMessageDTO message = SendMessageDTO.builder()
                .instanceId("instance-a")
                .topic("orders")
                .tag("TagA")
                .key("order-1")
                .body("hello")
                .build();
        when(apacheProvider.sendMessage(message)).thenReturn(SendMessageVO.builder().msgId("msg-1").build());

        metadataService.updateTopic(topic);
        metadataService.deleteTopic("instance-a", " orders ");
        metadataService.sendMessage(message);

        verifyNoInteractions(operationAuditService);
    }


    @Test
    void exportTopicsShouldApplyFiltersSelectedNamesSortingAndCsvEscaping() {
        TopicVO low = topic("orders-low", "\t=orders", TopicType.NORMAL);
        TopicVO high = topic("orders-high", "critical", TopicType.FIFO);
        TopicVO hidden = topic("users-topic", "=formula", TopicType.NORMAL);
        when(apacheProvider.listTopics("instance-a", "NORMAL", "orders")).thenReturn(List.of(low, hidden, high));

        String csv = metadataService.exportTopics("instance-a", null, " NORMAL ", " orders ",
                List.of("orders-high", "orders-low"));

        assertThat(csv).contains("\"Name\",\"Namespace\",\"Type\"");
        assertThat(csv).contains("\"orders-high\",\"critical\",\"FIFO\"");
        assertThat(csv).contains("\"orders-low\",\"'\t=orders\",\"NORMAL\"");
        assertThat(csv).doesNotContain("users-topic");
        assertThat(csv.indexOf("\"orders-high\"")).isLessThan(csv.indexOf("\"orders-low\""));
        verify(apacheProvider).listTopics("instance-a", "NORMAL", "orders");
    }

    @Test
    void exportTopicsShouldApplyInstanceClusterFilter() {
        TopicVO clusterATopic = topic("orders-a", "cluster-a", TopicType.NORMAL);
        TopicVO clusterBTopic = topic("orders-b", "cluster-b", TopicType.NORMAL);
        clusterATopic.setClusterId("cluster-a");
        clusterBTopic.setClusterId("cluster-b");
        when(apacheProvider.listTopics("instance-a", "NORMAL", "orders"))
                .thenReturn(List.of(clusterATopic, clusterBTopic));

        String csv = metadataService.exportTopics("instance-a", "cluster-a", "NORMAL", "orders", List.of());

        assertThat(csv).contains("\"orders-a\"");
        assertThat(csv).doesNotContain("orders-b");
        verify(apacheProvider).listTopics("instance-a", "NORMAL", "orders");
    }

    @Test
    void importTopicsShouldContinueAfterRowFailureTest() {
        when(apacheProvider.importTopic(eq("instance-a"), any(TopicVO.class))).thenAnswer(invocation -> {
            TopicVO topic = invocation.getArgument(1);
            if ("topic-fail".equals(topic.getName())) {
                throw new BusinessException(500, "broker rejected topic");
            }
            topic.setClusterId("cluster-a");
            return topic;
        });

        ImportTopicsResultVO result = metadataService.importTopics("instance-a",
                List.of(topicImportRequest("topic-ok", "other-instance"), topicImportRequest("topic-fail", "other-instance")));

        assertThat(result.getImported()).isEqualTo(1);
        assertThat(result.getFailed()).isEqualTo(1);
        assertThat(result.getTopics()).extracting(TopicVO::getName).containsExactly("topic-ok");
        assertThat(result.getFailures()).hasSize(1);
        assertThat(result.getFailures().get(0).getIndex()).isEqualTo(1);
        assertThat(result.getFailures().get(0).getName()).isEqualTo("topic-fail");
        assertThat(result.getFailures().get(0).getMessage()).isEqualTo("broker rejected topic");

        ArgumentCaptor<TopicVO> captor = ArgumentCaptor.forClass(TopicVO.class);
        verify(apacheProvider, org.mockito.Mockito.times(2)).importTopic(eq("instance-a"), captor.capture());
        verify(apacheProvider, never()).createTopic(anyString(), any());
        assertThat(captor.getAllValues()).extracting(TopicVO::getInstanceId)
                .containsExactly("instance-a", "instance-a");
    }

    @Test
    void missingInstanceRejectsAllPublicWritesBeforeProviderTest() {
        TopicVO topic = topic("orders", null, TopicType.NORMAL);
        ConsumerGroupVO group = new ConsumerGroupVO();
        group.setName("buyers");
        assertCode(() -> metadataService.createTopic(topic), 400);
        assertCode(() -> metadataService.updateTopic(topic), 400);
        assertCode(() -> metadataService.deleteTopic("orders"), 400);
        assertCode(() -> metadataService.createConsumerGroup(group), 400);
        assertCode(() -> metadataService.updateConsumerGroup(group), 400);
        assertCode(() -> metadataService.deleteConsumerGroup("buyers"), 400);
        assertCode(() -> metadataService.resetOffset("buyers", 1L, "orders"), 400);
        assertCode(() -> metadataService.skipAccumulated(null, "buyers", "orders"), 400);
        assertCode(() -> metadataService.importTopics(null, List.of(topicImportRequest("orders", null))), 400);
        assertCode(() -> metadataService.importConsumerGroups(" ", List.of(importRequest("buyers", null))), 400);
        assertCode(() -> metadataService.sendMessage(SendMessageDTO.builder().topic("orders").body("x").build()), 400);
        verifyNoInteractions(apacheProvider, cloudProvider, adminClient, runtimeAdminClientResolver);
    }

    @Test
    void crossInstanceDeletesAndMessageOpsStopBeforeProviderTest() {
        when(ownershipGuard.checkOwnerInDomain(any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenThrow(new BusinessException(409, "Resource belongs to another instance"));
        ConsumerGroupVO group = new ConsumerGroupVO();
        group.setName("buyers");
        group.setInstanceId("instance-a");
        // Registration writes resolve ownership inside the provider slot reservation instead,
        // so only the delete and message paths pre-check here.
        assertCode(() -> metadataService.deleteTopic("instance-a", "orders"), 409);
        assertCode(() -> metadataService.deleteConsumerGroup("instance-a", "buyers"), 409);
        assertCode(() -> metadataService.resetOffset("instance-a", "buyers", 1L, "orders"), 409);
        assertCode(() -> metadataService.skipAccumulated("instance-a", "buyers", "orders"), 409);
        assertCode(() -> metadataService.redeliverMessage("instance-a", "buyers", "orders", "msg", null), 409);
        assertCode(() -> metadataService.sendMessage(SendMessageDTO.builder()
                .instanceId("instance-a").topic("orders").body("x").build()), 409);
        verifyNoInteractions(apacheProvider, cloudProvider, adminClient, runtimeAdminClientResolver, messageService);
    }

    private static void assertCode(Runnable operation, int code) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo(code));
    }

    @Test
    void deleteTopicShouldTrimTopicNameBeforeProviderResolution() {
        metadataService.deleteTopic("instance-a", "  topic-to-delete  ");

        verify(apacheProvider).deleteTopic("instance-a", "topic-to-delete");
    }

    @Test
    void deleteTopicShouldRejectBlankNameBeforeProviderResolution() {
        assertThatThrownBy(() -> metadataService.deleteTopic("instance-a", " "))
                .isInstanceOf(BusinessException.class)
                .hasMessage("topic name is required");

        verifyNoInteractions(apacheProvider);
    }

    @Test
    void updateTopicShouldRejectMessageTypeChangeTest() {
        // Decision 9: the registered topic type is immutable.
        TopicVO existing = topic("orders", null, TopicType.NORMAL);
        when(apacheProvider.listTopics("instance-a", null, "orders")).thenReturn(List.of(existing));
        TopicVO update = topic("orders", null, TopicType.FIFO);

        assertThatThrownBy(() -> metadataService.updateTopic("instance-a", update))
                .isInstanceOf(BusinessException.class)
                .hasMessage("topic message type is immutable")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));

        verify(apacheProvider, never()).updateTopic(any(), any());
    }

    @Test
    void updateTopicShouldAllowSameMessageTypeTest() {
        TopicVO existing = topic("orders", null, TopicType.NORMAL);
        when(apacheProvider.listTopics("instance-a", null, "orders")).thenReturn(List.of(existing));
        TopicVO update = topic("orders", null, TopicType.NORMAL);
        when(apacheProvider.updateTopic("instance-a", update)).thenReturn(update);

        assertThat(metadataService.updateTopic("instance-a", update)).isSameAs(update);
        verify(apacheProvider).updateTopic("instance-a", update);
    }

    @Test
    void getTopicStatsShouldMapAndSortOffsetTableTest() throws Exception {
        MQAdminExt admin = mock(MQAdminExt.class);
        TopicStatsTable table = new TopicStatsTable();
        Map<MessageQueue, TopicOffset> offsetTable = new HashMap<>();
        offsetTable.put(queue("broker-b", 0), offset(30, 40, 1700000000003L));
        offsetTable.put(queue("broker-a", 1), offset(10, 20, 1700000000002L));
        offsetTable.put(queue("broker-a", 0), offset(1, 2, 1700000000001L));
        table.setOffsetTable(offsetTable);
        when(admin.examineTopicStats("orders")).thenReturn(table);
        stubAdminAction(admin);

        List<TopicQueueStatsVO> stats = metadataService.getTopicStats("instance-a", "orders");

        assertThat(stats).containsExactly(
                TopicQueueStatsVO.builder().brokerName("broker-a").queueId(0)
                        .minOffset(1).maxOffset(2).lastUpdateTimestamp(1700000000001L).build(),
                TopicQueueStatsVO.builder().brokerName("broker-a").queueId(1)
                        .minOffset(10).maxOffset(20).lastUpdateTimestamp(1700000000002L).build(),
                TopicQueueStatsVO.builder().brokerName("broker-b").queueId(0)
                        .minOffset(30).maxOffset(40).lastUpdateTimestamp(1700000000003L).build());
    }

    @Test
    void getTopicStatsShouldReturnEmptyWhenRouteMissingTest() throws Exception {
        MQAdminExt admin = mock(MQAdminExt.class);
        when(admin.examineTopicStats("orders")).thenThrow(
                new MQClientException(ResponseCode.TOPIC_NOT_EXIST,
                        "No topic route info in name server for the topic: orders"));
        stubAdminAction(admin);

        assertThat(metadataService.getTopicStats("instance-a", "orders")).isEmpty();
    }

    @Test
    void getTopicStatsShouldPropagateRpcFailureAsBadGatewayTest() throws Exception {
        MQAdminExt admin = mock(MQAdminExt.class);
        when(admin.examineTopicStats("orders")).thenThrow(
                new MQClientException(ResponseCode.SYSTEM_ERROR, "broker not available"));
        stubAdminAction(admin);

        assertThatThrownBy(() -> metadataService.getTopicStats("instance-a", "orders"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(502));
    }

    @Test
    void deleteConsumerGroupPropagatesPartialCleanupFailureTest() {
        doThrow(new BusinessException(502, "Derived resource cleanup failed; reservation kept"))
                .when(apacheProvider).deleteConsumerGroup("instance-a", "group-a");
        assertCode(() -> metadataService.deleteConsumerGroup("instance-a", "group-a"), 502);
        verify(apacheProvider, never()).deleteTopic(any(), any());
    }

    /** Runs the resolver action against the given admin mock, wrapping failures like MqAdminExtFactory does. */
    private void stubAdminAction(MQAdminExt admin) {
        when(runtimeAdminClientResolver.execute(eq("instance-a"), any())).thenAnswer(invocation -> {
            MqAdminExtFactory.AdminAction<Object> action = invocation.getArgument(1);
            try {
                return action.apply(admin);
            } catch (Exception e) {
                throw new BusinessException(502, "RocketMQ admin call failed: " + e.getMessage());
            }
        });
    }

    private static MessageQueue queue(String brokerName, int queueId) {
        return new MessageQueue("orders", brokerName, queueId);
    }

    private static TopicOffset offset(long min, long max, long lastUpdate) {
        TopicOffset topicOffset = new TopicOffset();
        topicOffset.setMinOffset(min);
        topicOffset.setMaxOffset(max);
        topicOffset.setLastUpdateTimestamp(lastUpdate);
        return topicOffset;
    }

    @Test
    void topicRuntimeDiagnosticsShouldDelegateWithSelectedInstance() {
        BrokerRouteVO route = BrokerRouteVO.builder().brokerName("broker-a").build();
        TopicConsumerVO consumer = TopicConsumerVO.builder().group("cg-orders").build();
        when(metadataProvider.getTopicRoutes("instance-a", "orders")).thenReturn(List.of(route));
        when(apacheProvider.getTopicConsumers("instance-a", "orders")).thenReturn(List.of(consumer));

        assertThat(metadataService.getTopicRoutes("instance-a", "orders")).containsExactly(route);
        assertThat(metadataService.getTopicConsumers("instance-a", "orders")).containsExactly(consumer);

        verify(metadataProvider).getTopicRoutes("instance-a", "orders");
        verify(apacheProvider).getTopicConsumers("instance-a", "orders");
    }

    @Test
    void topicConsumerPageShouldDelegateWithSelectedInstance() {
        TopicConsumerPageVO page = TopicConsumerPageVO.builder()
                .items(List.of()).total(3).page(1).pageSize(20).build();
        when(apacheProvider.getTopicConsumersPage("instance-a", "orders", 1, 20)).thenReturn(page);

        assertThat(metadataService.getTopicConsumersPage("instance-a", "orders", 1, 20)).isSameAs(page);

        verify(apacheProvider).getTopicConsumersPage("instance-a", "orders", 1, 20);
    }

    @Test
    void runtimeDiagnosticsShouldRejectBlankTopicAndGroupNamesBeforeProviderResolution() {
        assertThatThrownBy(() -> metadataService.getTopicRoutes("instance-a", " "))
                .isInstanceOf(BusinessException.class)
                .hasMessage("topic name is required");
        assertThatThrownBy(() -> metadataService.getTopicConsumers("instance-a", " "))
                .isInstanceOf(BusinessException.class)
                .hasMessage("topic name is required");
        assertThatThrownBy(() -> metadataService.getConsumerGroup("instance-a", " "))
                .isInstanceOf(BusinessException.class)
                .hasMessage("consumer group name is required");
        assertThatThrownBy(() -> metadataService.getGroupProgress("instance-a", " "))
                .isInstanceOf(BusinessException.class)
                .hasMessage("consumer group name is required");
        assertThatThrownBy(() -> metadataService.getGroupSubscriptions("instance-a", " "))
                .isInstanceOf(BusinessException.class)
                .hasMessage("consumer group name is required");

        verifyNoInteractions(metadataProvider, adminClient, providerRegistry, apacheProvider);
    }

    @Test
    void sendMessageShouldReturnResult() {
        SendMessageDTO request = SendMessageDTO.builder()
                .instanceId("instance-a")
                .topic("test-topic")
                .tag("TagA")
                .body("hello")
                .build();

        SendMessageVO expectedResult = SendMessageVO.builder()
                .msgId("msg-001")
                .sendTime(System.currentTimeMillis())
                .offsetMsgId("offset-001")
                .build();

        when(apacheProvider.sendMessage(request)).thenReturn(expectedResult);

        SendMessageVO result = metadataService.sendMessage(request);

        assertThat(result.getMsgId()).isEqualTo("msg-001");
        assertThat(result.getOffsetMsgId()).isEqualTo("offset-001");
        verify(apacheProvider).sendMessage(request);
        verifyNoInteractions(operationAuditService);
    }

    @Test
    void cloudSendShouldBeAuditedLikeTheApachePathTest() {
        SendMessageDTO request = SendMessageDTO.builder()
                .instanceId("cloud-instance")
                .topic("orders")
                .tag("TagA")
                .key("order-1")
                .body("hello")
                .build();
        when(cloudProvider.sendMessage(request)).thenReturn(SendMessageVO.builder().msgId("msg-cloud").build());

        SendMessageVO result = metadataService.sendMessage(request);

        assertThat(result.getMsgId()).isEqualTo("msg-cloud");
        verify(operationAuditService).record("SEND_MESSAGE", "MESSAGE", "orders", "cloud-instance",
                "tag=TagA, key=order-1", "SUCCESS", null);
    }

    @Test
    void failedCloudSendShouldBeAuditedWithItsReasonTest() {
        SendMessageDTO request = SendMessageDTO.builder()
                .instanceId("cloud-instance")
                .topic("orders")
                .tag("TagA")
                .body("hello")
                .build();
        when(cloudProvider.sendMessage(request)).thenThrow(new IllegalStateException("cloud api unavailable"));

        assertThatThrownBy(() -> metadataService.sendMessage(request))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cloud api unavailable");

        verify(operationAuditService).record("SEND_MESSAGE", "MESSAGE", "orders", "cloud-instance",
                "tag=TagA, key=", "FAILED", "cloud api unavailable");
    }

    @Test
    void cloudRedeliveryShouldBeAuditedLikeTheApachePathTest() {
        MessageRecordVO original = MessageRecordVO.builder()
                .msgId("msg-original")
                .topic("orders")
                .tag("paid")
                .key("order-1")
                .body("payload")
                .build();
        when(messageService.queryMessages(
                "cloud-instance", "orders", "msg-original", null, null, null, null))
                .thenReturn(List.of(original));
        when(cloudProvider.sendMessage(any(SendMessageDTO.class)))
                .thenReturn(SendMessageVO.builder().msgId("msg-new").build());

        metadataService.redeliverMessage("cloud-instance", "group-a", "orders", "msg-original", null);

        verify(operationAuditService).record("SEND_MESSAGE", "MESSAGE", "%RETRY%group-a", "cloud-instance",
                "tag=paid, key=order-1", "SUCCESS", null);
    }

    @Test
    void listConsumerGroupsShouldReturnGroupsFromProvider() {
        ConsumerGroupVO group = new ConsumerGroupVO();
        group.setName("test-group");

        when(metadataProvider.listConsumerGroups("cluster-1", null)).thenReturn(List.of(group));

        List<ConsumerGroupVO> result = metadataService.listConsumerGroups("cluster-1", null);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getName()).isEqualTo("test-group");
        verify(metadataProvider).listConsumerGroups("cluster-1", null);
    }

    @Test
    void listConsumerGroupsShouldPassSearchFilter() {
        when(apacheProvider.listConsumerGroups(null, "order")).thenReturn(List.of());

        List<ConsumerGroupVO> result = metadataService.listConsumerGroups(null, "order");

        assertThat(result).isEmpty();
        verify(apacheProvider).listConsumerGroups(null, "order");
    }

    @Test
    void listConsumerGroupsShouldNormalizeFiltersBeforeQueryingProvider() {
        ConsumerGroupVO group = new ConsumerGroupVO();
        group.setName("cg-order");
        when(metadataProvider.listConsumerGroups("cluster-1", "order")).thenReturn(List.of(group));

        List<ConsumerGroupVO> result = metadataService.listConsumerGroups(" cluster-1 ", " order ");

        assertThat(result).containsExactly(group);
        verify(metadataProvider).listConsumerGroups("cluster-1", "order");
    }

    @Test
    void listConsumerGroupsPageShouldPaginateFromOneBasedIndexes() {
        ConsumerGroupVO third = new ConsumerGroupVO();
        third.setName("cg-c");
        when(apacheProvider.listConsumerGroupsPage("instance-a", null, "order", null, 2, 2))
                .thenReturn(PageResult.of(List.of(third), 3, 2, 2));

        PageResult<ConsumerGroupVO> result =
                metadataService.listConsumerGroupsPage("instance-a", null, "order", 2, 2);

        assertThat(result.getItems()).containsExactly(third);
        assertThat(result.getTotal()).isEqualTo(3);
        assertThat(result.getPage()).isEqualTo(2);
        assertThat(result.getSize()).isEqualTo(2);
        verify(apacheProvider).listConsumerGroupsPage("instance-a", null, "order", null, 2, 2);
        verify(apacheProvider, org.mockito.Mockito.never()).listConsumerGroups("instance-a", "order");
    }

    @Test
    void listConsumerGroupsPageShouldApplyClusterFilterForInstanceScopedQueriesTest() {
        ConsumerGroupVO clusterAGroup = new ConsumerGroupVO();
        clusterAGroup.setName("group-a");
        clusterAGroup.setClusterId("cluster-a");
        when(apacheProvider.listConsumerGroupsPage("instance-a", "cluster-a", null, null, 1, 20))
                .thenReturn(PageResult.of(List.of(clusterAGroup), 1, 1, 20));

        PageResult<ConsumerGroupVO> result = metadataService.listConsumerGroupsPage(
                "instance-a", "cluster-a", null, 1, 20);

        assertThat(result.getItems()).containsExactly(clusterAGroup);
        assertThat(result.getTotal()).isEqualTo(1);
        verify(apacheProvider).listConsumerGroupsPage("instance-a", "cluster-a", null, null, 1, 20);
    }

    @Test
    void listConsumerGroupsPageShouldPassSubscriptionModeToTheProviderTest() {
        ConsumerGroupVO pushGroup = new ConsumerGroupVO();
        pushGroup.setName("group-push");
        when(apacheProvider.listConsumerGroupsPage("instance-a", null, null, "Push", 1, 20))
                .thenReturn(PageResult.of(List.of(pushGroup), 1, 1, 20));

        PageResult<ConsumerGroupVO> result = metadataService.listConsumerGroupsPage(
                "instance-a", null, null, " Push ", 1, 20);

        assertThat(result.getItems()).containsExactly(pushGroup);
        verify(apacheProvider).listConsumerGroupsPage("instance-a", null, null, "Push", 1, 20);
    }

    @Test
    void listConsumerGroupsPageShouldTreatAllAsNoSubscriptionModeTest() {
        when(apacheProvider.listConsumerGroupsPage("instance-a", null, null, null, 1, 20))
                .thenReturn(PageResult.empty(1, 20));

        metadataService.listConsumerGroupsPage("instance-a", null, null, "ALL", 1, 20);

        verify(apacheProvider).listConsumerGroupsPage("instance-a", null, null, null, 1, 20);
    }

    @Test
    void listConsumerGroupsPageShouldFilterModeOverTheFullLegacyInventoryTest() {
        ConsumerGroupVO pushGroup = new ConsumerGroupVO();
        pushGroup.setName("group-push");
        pushGroup.setSubscriptionMode(SubscriptionMode.Push);
        ConsumerGroupVO popGroup = new ConsumerGroupVO();
        popGroup.setName("group-pop");
        popGroup.setSubscriptionMode(SubscriptionMode.Pop);
        when(metadataProvider.listConsumerGroups("cluster-1", "order"))
                .thenReturn(List.of(pushGroup, popGroup));

        PageResult<ConsumerGroupVO> result = metadataService.listConsumerGroupsPage(
                null, "cluster-1", "order", "Push", 2, 1);

        // Only one Push row exists, so page 2 with size 1 is past the filtered total.
        assertThat(result.getItems()).isEmpty();
        assertThat(result.getTotal()).isEqualTo(1);
        org.mockito.Mockito.verify(metadataProvider, org.mockito.Mockito.never())
                .listConsumerGroupsPage(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyInt(),
                        org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void listConsumerGroupsPageShouldReturnEmptyItemsWhenPageStartsPastFilteredTotal() {
        when(metadataProvider.listConsumerGroupsPage("cluster-1", "order", 2, 1))
                .thenReturn(PageResult.empty(2, 1));

        PageResult<ConsumerGroupVO> result =
                metadataService.listConsumerGroupsPage(null, "cluster-1", "order", 2, 1);

        assertThat(result.getItems()).isEmpty();
        assertThat(result.getTotal()).isZero();
        assertThat(result.getPage()).isEqualTo(2);
        assertThat(result.getSize()).isEqualTo(1);
        verify(metadataProvider).listConsumerGroupsPage("cluster-1", "order", 2, 1);
    }

    @Test
    void listConsumerGroupsPageShouldRejectInvalidPaginationBounds() {
        assertThatThrownBy(() -> metadataService.listConsumerGroupsPage(null, "cluster-1", null, 0, 20))
                .isInstanceOf(BusinessException.class)
                .hasMessage("page must be greater than zero");
        assertThatThrownBy(() -> metadataService.listConsumerGroupsPage(null, "cluster-1", null, 1, 0))
                .isInstanceOf(BusinessException.class)
                .hasMessage("pageSize must be between 1 and 100");
        assertThatThrownBy(() -> metadataService.listConsumerGroupsPage(null, "cluster-1", null, 1, 101))
                .isInstanceOf(BusinessException.class)
                .hasMessage("pageSize must be between 1 and 100");
    }

    @Test
    void refreshConsumerGroupShouldExactMatchWithinProviderSearchResults() {
        ConsumerGroupVO similar = new ConsumerGroupVO();
        similar.setName("cg-order-archive");
        ConsumerGroupVO group = new ConsumerGroupVO();
        group.setName("cg-order");
        when(apacheProvider.listConsumerGroups("instance-a", "cg-order"))
                .thenReturn(List.of(similar, group));

        ConsumerGroupVO result = metadataService.refreshConsumerGroup("instance-a", " cg-order ");

        assertThat(result).isSameAs(group);
        verify(apacheProvider).listConsumerGroups("instance-a", "cg-order");
    }

    @Test
    void refreshConsumerGroupShouldReturnNullWhenGroupMissingInsteadOfError() {
        when(apacheProvider.listConsumerGroups("instance-a", "cg-gone")).thenReturn(List.of());

        assertThat(metadataService.refreshConsumerGroup("instance-a", "cg-gone")).isNull();
    }

    @Test
    void consumerGroupConfigurationsShouldExactMatchTrimmedNameWithinProviderSearchResults() {
        ConsumerGroupVO similar = new ConsumerGroupVO();
        similar.setName("cg-order-archive");
        ConsumerGroupVO group = new ConsumerGroupVO();
        group.setName("cg-order");
        when(apacheProvider.listConsumerGroups("instance-a", "cg-order"))
                .thenReturn(List.of(similar, group));

        List<ConsumerGroupVO> result = metadataService.consumerGroupConfigurations("instance-a", "  cg-order  ");

        assertThat(result).containsExactly(group);
        verify(apacheProvider).listConsumerGroups("instance-a", "cg-order");
    }

    @Test
    void consumerGroupConfigurationsShouldRejectBlankNameBeforeProviderResolution() {
        assertCode(() -> metadataService.consumerGroupConfigurations("instance-a", "   "), 400);

        verifyNoInteractions(apacheProvider);
    }

    @Test
    void consumerGroupConfigurationsShouldReportNotFoundWhenGroupMissing() {
        when(apacheProvider.listConsumerGroups("instance-a", "cg-gone")).thenReturn(List.of());

        assertThatThrownBy(() -> metadataService.consumerGroupConfigurations("instance-a", " cg-gone "))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Consumer group not found: cg-gone");
    }


    @Test
    void resetOffsetShouldRejectBlankTopicBeforeProviderResolution() {
        assertThatThrownBy(() -> metadataService.resetOffset("instance-a", "cg-orders",
                1784246400000L, " "))
                .isInstanceOf(BusinessException.class)
                .hasMessage("topic name is required")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(400));

        verifyNoInteractions(apacheProvider);
    }

    @Test
    void exportConsumerGroupsShouldApplyFiltersSortingAndCsvEscaping() {
        ConsumerGroupVO stale = consumerGroup("users-cg", "=formula", 2, SubscriptionMode.Push);
        ConsumerGroupVO unknownLag = consumerGroup("orders-unknown", "orders", -1, SubscriptionMode.Pop);
        ConsumerGroupVO highLag = consumerGroup("orders-high", "orders", 100, SubscriptionMode.Pop);
        ConsumerGroupVO lowLag = consumerGroup("orders-low", "orders", 5, SubscriptionMode.Pop);
        when(apacheProvider.listConsumerGroups("instance-a", "orders"))
                .thenReturn(List.of(stale, unknownLag, lowLag, highLag));

        String csv = metadataService.exportConsumerGroups("instance-a", null, " orders ", "Pop",
                List.of("orders-low", "orders-high", "orders-unknown"));

        assertThat(csv).contains("\"Name\",\"Namespace\",\"Cluster ID\"");
        assertThat(csv).contains("\"orders-high\",\"orders\"");
        assertThat(csv).contains("\"orders-low\",\"orders\"");
        assertThat(csv).contains("\"orders-unknown\",\"orders\"");
        assertThat(csv).doesNotContain("users-cg");
        assertThat(csv.indexOf("\"orders-high\"")).isLessThan(csv.indexOf("\"orders-low\""));
        assertThat(csv.indexOf("\"orders-low\"")).isLessThan(csv.indexOf("\"orders-unknown\""));
        assertThat(csv).contains("\"orders-topic;payments,topic\"");
        verify(apacheProvider).listConsumerGroups("instance-a", "orders");
    }

    @Test
    void exportConsumerGroupsShouldRenderUnavailableOnlineInstancesAsUnknownTest() {
        ConsumerGroupVO unavailable = consumerGroup("orders-unavailable", "orders", 10, SubscriptionMode.Pop);
        unavailable.setOnlineInstances(-1);
        ConsumerGroupVO confirmedOffline = consumerGroup("orders-offline", "orders", 10, SubscriptionMode.Pop);
        confirmedOffline.setOnlineInstances(0);
        when(apacheProvider.listConsumerGroups("instance-a", null))
                .thenReturn(List.of(unavailable, confirmedOffline));

        String csv = metadataService.exportConsumerGroups("instance-a", null, null, null, List.of());

        // The -1 sentinel must not reach the export, while a confirmed zero still exports as 0.
        assertThat(csv).contains("\"orders-unavailable\",\"orders\",\"cluster-a\",\"Pop\",\"CLUSTERING\",\"unknown\"");
        assertThat(csv).contains("\"orders-offline\",\"orders\",\"cluster-a\",\"Pop\",\"CLUSTERING\",\"0\"");
    }

    @Test
    void exportConsumerGroupsShouldEscapeFormulaCells() {
        ConsumerGroupVO group = consumerGroup("orders-cg", "=formula", 10, SubscriptionMode.Push);
        when(apacheProvider.listConsumerGroups("instance-a", null)).thenReturn(List.of(group));

        String csv = metadataService.exportConsumerGroups("instance-a", null, null, null, List.of());

        assertThat(csv).contains("\"'=formula\"");
    }

    @Test
    void exportConsumerGroupsShouldApplyInstanceClusterFilter() {
        ConsumerGroupVO clusterAGroup = consumerGroup("group-a", "orders", 0, SubscriptionMode.Push);
        clusterAGroup.setClusterId("cluster-a");
        ConsumerGroupVO clusterBGroup = consumerGroup("group-b", "orders", 0, SubscriptionMode.Push);
        clusterBGroup.setClusterId("cluster-b");
        when(apacheProvider.listConsumerGroups("instance-a", null))
                .thenReturn(List.of(clusterAGroup, clusterBGroup));

        String csv = metadataService.exportConsumerGroups("instance-a", "cluster-a", null, null, List.of());

        assertThat(csv).contains("\"group-a\"").doesNotContain("\"group-b\"");
        verify(apacheProvider).listConsumerGroups("instance-a", null);
    }

    @Test
    void importConsumerGroupsShouldContinueAfterRowFailureTest() {
        when(apacheProvider.importConsumerGroup(eq("instance-a"), any(ConsumerGroupVO.class)))
                .thenAnswer(invocation -> {
                    ConsumerGroupVO group = invocation.getArgument(1);
                    if ("cg-fail".equals(group.getName())) {
                        throw new BusinessException(500, "broker rejected group");
                    }
                    group.setClusterId("cluster-a");
                    return group;
                });

        ImportConsumerGroupsResultVO result = metadataService.importConsumerGroups("instance-a",
                List.of(importRequest("cg-ok", "other-instance"), importRequest("cg-fail", "other-instance")));

        assertThat(result.getImported()).isEqualTo(1);
        assertThat(result.getFailed()).isEqualTo(1);
        assertThat(result.getGroups()).extracting(ConsumerGroupVO::getName).containsExactly("cg-ok");
        assertThat(result.getFailures()).hasSize(1);
        assertThat(result.getFailures().get(0).getIndex()).isEqualTo(1);
        assertThat(result.getFailures().get(0).getName()).isEqualTo("cg-fail");
        assertThat(result.getFailures().get(0).getMessage()).isEqualTo("broker rejected group");

        ArgumentCaptor<ConsumerGroupVO> captor = ArgumentCaptor.forClass(ConsumerGroupVO.class);
        verify(apacheProvider, org.mockito.Mockito.times(2))
                .importConsumerGroup(eq("instance-a"), captor.capture());
        verify(apacheProvider, never()).createConsumerGroup(anyString(), any());
        assertThat(captor.getAllValues()).extracting(ConsumerGroupVO::getInstanceId)
                .containsExactly("instance-a", "instance-a");
    }

    @Test
    void importConsumerGroupsShouldRejectEmptyAndOversizedBatchesTest() {
        assertThatThrownBy(() -> metadataService.importConsumerGroups("instance-a", List.of()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("groups is required");

        List<CreateConsumerGroupDTO> oversized = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            oversized.add(importRequest("cg-" + i, null));
        }
        assertThatThrownBy(() -> metadataService.importConsumerGroups("instance-a", oversized))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("At most 100");

        verifyNoInteractions(apacheProvider);
    }

    @Test
    void previewResetOffsetShouldNormalizeAndDelegateToProvider() {
        ResetConsumerOffsetPreviewVO preview = ResetConsumerOffsetPreviewVO.builder()
                .instanceId("instance-a")
                .groupName("cg-orders")
                .topic("orders")
                .timestamp(1784246400000L)
                .complete(true)
                .allowReset(true)
                .queueCount(0)
                .warnings(List.of())
                .queues(List.of())
                .build();
        when(apacheProvider.previewResetOffset("instance-a", "cg-orders", 1784246400000L, "orders"))
                .thenReturn(preview);

        ResetConsumerOffsetPreviewVO result = metadataService.previewResetOffset(
                "instance-a", " cg-orders ", 1784246400000L, " orders ");

        assertThat(result).isSameAs(preview);
        verify(apacheProvider).previewResetOffset("instance-a", "cg-orders", 1784246400000L, "orders");
    }

    @Test
    void previewResetOffsetShouldRejectBlankTopicBeforeProviderResolution() {
        assertThatThrownBy(() -> metadataService.previewResetOffset("instance-a", "cg-orders",
                1784246400000L, " "))
                .isInstanceOf(BusinessException.class)
                .hasMessage("topic name is required")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(400));

        verifyNoInteractions(apacheProvider);
    }

    @Test
    void previewResetOffsetShouldRejectForeignGroupBeforeProviderAccess() {
        doThrow(new BusinessException(409, "Resource belongs to another instance"))
                .when(ownershipGuard).checkOwnerInDomain(any(), eq(new ResourceOwnershipGuard.Resource(
                        ResourceOwnershipGuard.Kind.GROUP, "cg-orders")), eq(true));

        assertThatThrownBy(() -> metadataService.previewResetOffset(
                "instance-a", "cg-orders", 1784246400000L, "orders"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Resource belongs to another instance")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(409));
        verifyNoInteractions(apacheProvider);
    }

    @Test
    void previewResetOffsetShouldRejectForeignTopicBeforeProviderAccess() {
        when(ownershipGuard.checkOwnerInDomain(any(), eq(new ResourceOwnershipGuard.Resource(
                ResourceOwnershipGuard.Kind.GROUP, "cg-orders")), eq(true))).thenReturn(null);
        doThrow(new BusinessException(409, "Resource belongs to another instance"))
                .when(ownershipGuard).checkOwnerInDomain(any(), eq(new ResourceOwnershipGuard.Resource(
                        ResourceOwnershipGuard.Kind.TOPIC, "orders")), eq(true));

        assertThatThrownBy(() -> metadataService.previewResetOffset(
                "instance-a", "cg-orders", 1784246400000L, "orders"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Resource belongs to another instance")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(409));
        verifyNoInteractions(apacheProvider);
    }

    private ConsumerGroupVO consumerGroup(String name, String namespace, long lag, SubscriptionMode mode) {
        ConsumerGroupVO group = new ConsumerGroupVO();
        group.setName(name);
        group.setNamespace(namespace);
        group.setClusterId("cluster-a");
        group.setSubscriptionMode(mode);
        group.setConsumeType(ConsumeType.CLUSTERING);
        group.setOnlineInstances(1);
        group.setTotalLag(lag);
        group.setDelaySeconds(3);
        group.setSubscriptionDataType("NORMAL");
        group.setRetryMaxTimes(16);
        group.setSubscribedTopics(List.of("orders-topic", "payments,topic"));
        group.setGmtCreate(LocalDateTime.of(2026, 8, 27, 10, 0));
        group.setGmtModified(LocalDateTime.of(2026, 8, 27, 11, 0));
        return group;
    }

    private CreateConsumerGroupDTO importRequest(String name, String instanceId) {
        CreateConsumerGroupDTO request = new CreateConsumerGroupDTO();
        request.setName(name);
        request.setInstanceId(instanceId);
        request.setSubscriptionMode(SubscriptionMode.Push);
        request.setConsumeType(ConsumeType.CLUSTERING);
        request.setRetryMaxTimes(16);
        request.setSubscriptionDataType("NORMAL");
        return request;

    }

    private TopicVO topic(String name, String namespace, TopicType type) {
        TopicVO topic = new TopicVO();
        topic.setName(name);
        topic.setNamespace(namespace);
        topic.setType(type);
        topic.setClusterId("cluster-a");
        topic.setWriteQueues(8);
        topic.setReadQueues(8);
        topic.setPerm(TopicPerm.RW);
        topic.setMessageCount(100);
        topic.setTps(2.5);
        topic.setConsumerGroupCount(3);
        topic.setRemark("remark");
        topic.setGmtCreate(LocalDateTime.of(2026, 8, 27, 10, 0));
        topic.setGmtModified(LocalDateTime.of(2026, 8, 27, 11, 0));
        return topic;
    }

    private CreateTopicDTO topicImportRequest(String name, String instanceId) {
        CreateTopicDTO request = new CreateTopicDTO();
        request.setName(name);
        request.setInstanceId(instanceId);
        request.setType(TopicType.NORMAL);
        request.setWriteQueues(8);
        request.setReadQueues(8);
        request.setPerm(TopicPerm.RW);
        return request;

    }

}

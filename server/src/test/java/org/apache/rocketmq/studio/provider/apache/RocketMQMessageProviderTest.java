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
package org.apache.rocketmq.studio.provider.apache;

import org.apache.rocketmq.client.QueryResult;
import org.apache.rocketmq.client.AccessChannel;
import org.apache.rocketmq.client.consumer.DefaultMQPullConsumer;
import org.apache.rocketmq.client.consumer.PullResult;
import org.apache.rocketmq.client.consumer.PullStatus;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.impl.MQAdminImpl;
import org.apache.rocketmq.client.impl.MQClientAPIImpl;
import org.apache.rocketmq.client.impl.factory.MQClientInstance;
import org.apache.rocketmq.client.trace.TraceConstants;
import org.apache.rocketmq.client.trace.TraceBean;
import org.apache.rocketmq.client.trace.TraceContext;
import org.apache.rocketmq.client.trace.TraceDataEncoder;
import org.apache.rocketmq.client.trace.TraceTransferBean;
import org.apache.rocketmq.client.trace.TraceType;
import org.apache.rocketmq.common.MixAll;
import org.apache.rocketmq.common.message.MessageClientExt;
import org.apache.rocketmq.common.message.MessageClientIDSetter;
import org.apache.rocketmq.common.message.MessageDecoder;
import org.apache.rocketmq.common.message.MessageConst;
import org.apache.rocketmq.common.message.MessageAccessor;
import org.apache.rocketmq.common.message.MessageType;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.common.message.MessageId;
import org.apache.rocketmq.common.message.MessageQueue;
import org.apache.rocketmq.remoting.protocol.ResponseCode;
import org.apache.rocketmq.remoting.protocol.body.ClusterInfo;
import org.apache.rocketmq.remoting.protocol.body.ConsumeMessageDirectlyResult;
import org.apache.rocketmq.remoting.protocol.body.CMResult;
import org.apache.rocketmq.remoting.protocol.route.BrokerData;
import org.apache.rocketmq.remoting.protocol.route.QueueData;
import org.apache.rocketmq.remoting.protocol.route.TopicRouteData;
import org.apache.rocketmq.studio.cluster.broker.MqAdminExtFactory;
import org.apache.rocketmq.studio.cluster.broker.MqClientPool;
import org.apache.rocketmq.studio.cluster.broker.RuntimeAdminClientResolver;
import org.apache.rocketmq.studio.common.exception.BusinessException;
import org.apache.rocketmq.studio.common.domain.enums.DeliveryStatus;
import org.apache.rocketmq.studio.instance.message.MessageQueryResult;
import org.apache.rocketmq.studio.instance.message.MessageRecordVO;
import org.apache.rocketmq.studio.instance.message.ConsumerStatusVO;
import org.apache.rocketmq.studio.instance.message.DirectConsumeMessageDTO;
import org.apache.rocketmq.studio.instance.message.TraceNodeVO;
import org.apache.rocketmq.studio.instance.message.TraceRecordVO;
import org.apache.rocketmq.studio.instance.message.QueueOffsetVO;
import org.apache.rocketmq.tools.admin.DefaultMQAdminExt;
import org.apache.rocketmq.tools.admin.DefaultMQAdminExtImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RocketMQMessageProviderTest {

    private static final long TOPIC_TAIL_SCAN_BUDGET = 32L * 32;

    @Mock
    private DefaultMQAdminExt adminExt;

    @Mock
    private RuntimeAdminClientResolver runtimeAdminClientResolver;

    @Mock
    private DefaultMQPullConsumer pullConsumer;

    @Mock
    private org.apache.rocketmq.studio.instance.ResourceOwnershipGuard ownershipGuard;

    private RocketMQMessageProvider provider;

    @BeforeEach
    void setUp() throws Exception {
        lenient().when(runtimeAdminClientResolver.resolveEndpoint("instance-a")).thenReturn("namesrv-a:9876");
        lenient().when(runtimeAdminClientResolver.execute(anyString(), any())).thenAnswer(invocation -> {
            MqAdminExtFactory.AdminAction<Object> action = invocation.getArgument(1);
            if (action == null) {
                return null;
            }
            try {
                return action.apply(adminExt);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw exception;
            }
        });
        lenient().when(adminExt.examineBrokerClusterInfo())
                .thenReturn(clusterInfoWithBrokerAddresses("172.30.10.100:10911"));
        lenient().when(runtimeAdminClientResolver.executePullConsumer(anyString(), any()))
                .thenAnswer(invocation -> {
                    MqClientPool.ClientAction<DefaultMQPullConsumer, Object> action =
                            invocation.getArgument(1);
                    return action.apply(pullConsumer);
                });
        provider = new RocketMQMessageProvider(runtimeAdminClientResolver, ownershipGuard);
    }

    @Test
    void queryByTopicReturnsEmptyListWhenQueueSetIsNull() throws Exception {
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(null);

        List<MessageRecordVO> messages = provider.queryMessages("instance-a", "TopicA", null, null, null, 100L, 200L);

        assertThat(messages).isEmpty();
        verify(pullConsumer).fetchSubscribeMessageQueues("TopicA");
        verify(pullConsumer, never()).pull(any(MessageQueue.class), anyString(), anyLong(), anyInt());
        verify(runtimeAdminClientResolver).executePullConsumer(eq("instance-a"), any());
        verify(runtimeAdminClientResolver).execute(eq("instance-a"), any());
    }

    @Test
    void queryByTopicReturnsEmptyListWhenNoQueuesExist() throws Exception {
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of());

        List<MessageRecordVO> messages = provider.queryMessages("instance-a", "TopicA", null, null, null, 100L, 200L);

        assertThat(messages).isEmpty();
        verify(runtimeAdminClientResolver).executePullConsumer(eq("instance-a"), any());
    }

    @Test
    void directlyConsumesMessageForTheExplicitGroupAndClientTest() throws Exception {
        ConsumeMessageDirectlyResult brokerResult = new ConsumeMessageDirectlyResult();
        brokerResult.setConsumeResult(CMResult.CR_SUCCESS);
        brokerResult.setRemark("consumed");
        brokerResult.setSpentTimeMills(12);
        MessageClientExt message = prepareDirectConsumption();
        String offsetId = message.getOffsetMsgId();
        // The fixture has to model production, where the UNIQ_KEY getMsgId() returns is a different
        // string from the offset id — otherwise this test cannot tell the two apart.
        assertThat(message.getMsgId()).isNotEqualTo(offsetId);
        when(adminExt.consumeMessageDirectly("billing", "client-a", "orders", offsetId))
                .thenReturn(brokerResult);

        var result = provider.consumeMessageDirectly(directRequest());

        assertThat(result.getConsumeResult()).isEqualTo("CR_SUCCESS");
        assertThat(result.getRemark()).isEqualTo("consumed");
        assertThat(result.getSpentTimeMillis()).isEqualTo(12);
        verify(adminExt).consumeMessageDirectly("billing", "client-a", "orders", offsetId);
        // The UNIQ_KEY is not a physical location; handing it to the broker is the bug this pins.
        verify(adminExt, never()).consumeMessageDirectly("billing", "client-a", "orders", message.getMsgId());
    }

    @Test
    void directConsumptionRejectsInvalidActualMessageWithoutRemoteWriteTest() throws Exception {
        MessageClientExt message = prepareDirectConsumption();
        for (java.net.SocketAddress address : java.util.Arrays.asList(null,
                InetSocketAddress.createUnresolved("unknown.invalid", 10911),
                new InetSocketAddress("10.0.0.9", 10911))) {
            message.setStoreHost(address);
            assertDirectConflict();
        }
        message.setStoreHost(new InetSocketAddress("172.30.10.100", 10911));
        message.setTopic("other-topic");
        assertDirectConflict();
        message.setTopic("orders");
        message.setOffsetMsgId("not-an-offset-id");
        assertDirectConflict();
        verify(adminExt, never()).consumeMessageDirectly(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void directConsumptionRejectsForeignOwnershipBeforeResolvingClientTest() throws Exception {
        var instance = org.apache.rocketmq.studio.instance.InstanceVO.builder().name("cluster-a").build();
        when(ownershipGuard.requireInstance("instance-a")).thenReturn(instance);
        when(ownershipGuard.topicResource("orders")).thenCallRealMethod();
        when(ownershipGuard.checkOwnerInDomain(any(), any(), eq(true)))
                .thenThrow(new BusinessException(409, "Resource belongs to another instance"));
        assertDirectConflict();
        verify(runtimeAdminClientResolver, never()).execute(anyString(), any());
        verify(adminExt, never()).consumeMessageDirectly(anyString(), anyString(), anyString(), anyString());
    }

    private void assertDirectConflict() {
        assertThatThrownBy(() -> provider.consumeMessageDirectly(directRequest()))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(409));
    }

    private MessageClientExt prepareDirectConsumption() throws Exception {
        var instance = org.apache.rocketmq.studio.instance.InstanceVO.builder().name("cluster-a").build();
        when(ownershipGuard.requireInstance("instance-a")).thenReturn(instance);
        when(ownershipGuard.topicResource("orders")).thenCallRealMethod();
        when(ownershipGuard.checkOwnerInDomain(any(), any(), eq(true))).thenReturn(
                new org.apache.rocketmq.studio.instance.ResourceOwnershipGuard.Ownership(
                        1L, "orders", "cluster-a", "cluster-a", "NORMAL", "ns:1"));
        when(ownershipGuard.withOwned(any(), any(), any())).thenAnswer(call ->
                call.<java.util.function.Supplier<Object>>getArgument(2).get());
        ClusterInfo topology = new ClusterInfo();
        BrokerData broker = new BrokerData("cluster-a", "broker-a",
                new HashMap<>(Map.of(0L, "172.30.10.100:10911")));
        topology.setBrokerAddrTable(new HashMap<>(Map.of("broker-a", broker)));
        topology.setClusterAddrTable(new HashMap<>(Map.of("cluster-a", Set.of("broker-a"))));
        when(adminExt.examineBrokerClusterInfo()).thenReturn(topology);
        TopicRouteData route = new TopicRouteData();
        route.setBrokerDatas(List.of(broker));
        QueueData queue = new QueueData();
        queue.setBrokerName("broker-a");
        route.setQueueDatas(List.of(queue));
        when(adminExt.examineTopicRouteInfo("orders")).thenReturn(route);
        String offsetId = "AC1E0A6400002A9F0000000000000001";
        MessageClientExt message = new MessageClientExt();
        message.setTopic("orders");
        // viewMessage hands back a MessageClientExt, whose getMsgId() prefers the client-side UNIQ_KEY
        // (its "port" segment is a process id, so it cannot be decoded as a physical location); the
        // broker address + commitlog offset the broker needs lives in getOffsetMsgId(). The fixture
        // models both, otherwise passing the wrong one to the broker stays invisible.
        MessageClientIDSetter.setUniqID(message);
        message.setOffsetMsgId(offsetId);
        message.setStoreHost(new InetSocketAddress("172.30.10.100", 10911));
        when(adminExt.viewMessage("orders", "msg-1")).thenReturn(message);
        return message;
    }

    private DirectConsumeMessageDTO directRequest() {
        DirectConsumeMessageDTO request = new DirectConsumeMessageDTO();
        request.setInstanceId("instance-a");
        request.setTopic("orders");
        request.setMsgId("msg-1");
        request.setConsumerGroup("billing");
        request.setClientId("client-a");
        return request;
    }

    @Test
    void directlyConsumesMessageReportsAnOfflineClientAsNotFoundTest() throws Exception {
        // The broker answers SYSTEM_ERROR with "The Consumer <group> <client> not online" when
        // the typed client id is not connected, which is the normal state for a stale dialog.
        MessageClientExt message = prepareDirectConsumption();
        when(adminExt.consumeMessageDirectly("billing", "client-offline", "orders", message.getOffsetMsgId()))
                .thenThrow(new MQClientException(ResponseCode.SYSTEM_ERROR,
                        "The Consumer billing client-offline not online"));
        DirectConsumeMessageDTO request = directRequest();
        request.setClientId("client-offline");

        assertThatThrownBy(() -> provider.consumeMessageDirectly(request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Consumer client is not online: client-offline")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(404));
    }

    @Test
    void directlyConsumesMessageKeepsOtherBrokerFailuresAsBadGatewayTest() throws Exception {
        MessageClientExt message = prepareDirectConsumption();
        when(adminExt.consumeMessageDirectly("billing", "client-a", "orders", message.getOffsetMsgId()))
                .thenThrow(new MQClientException(ResponseCode.SYSTEM_ERROR, "broker rejected the request"));

        assertThatThrownBy(() -> provider.consumeMessageDirectly(directRequest()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Failed to consume message directly")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(502));
    }

    @Test
    void queryMessagesShouldRejectInvertedTimeRangeBeforeAdminLookup() throws Exception {
        assertThatThrownBy(() -> provider.queryMessages(
                "instance-a", "TopicA", null, null, null, 200L, 100L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Message query start time must be before end time")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(400));

        verify(runtimeAdminClientResolver).execute(eq("instance-a"), any());
        verify(adminExt, never()).queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong());
    }

    @Test
    void queryMessagesShouldRejectEqualTimeRangeBeforeAdminLookup() throws Exception {
        assertThatThrownBy(() -> provider.queryMessages(
                "instance-a", "TopicA", null, null, null, 100L, 100L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Message query start time must be before end time")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(400));

        verify(runtimeAdminClientResolver).execute(eq("instance-a"), any());
        verify(adminExt, never()).queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong());
    }

    @Test
    void queryMessagesShouldRejectTopicRangesLongerThanSevenDays() throws Exception {
        assertThatThrownBy(() -> provider.queryMessages(
                "instance-a", "TopicA", null, null, null, 0L, 8L * 24 * 60 * 60 * 1000))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Topic message query time range must not exceed 7 days")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(400));
    }

    @Test
    void queryByKeySurfacesAdminFailure() throws Exception {
        when(adminExt.queryMessage("TopicA", "order-1", 64, 100L, 200L))
                .thenThrow(new IllegalStateException("broker unavailable"));

        assertThatThrownBy(() -> provider.queryMessages(
                "instance-a", "TopicA", null, null, "order-1", 100L, 200L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Failed to query messages by key: broker unavailable")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(502));
    }

    @Test
    void queryByKeyReturnsEmptyListWhenClientReportsNoMessage() throws Exception {
        // MQAdminImpl.queryMessage throws MQClientException(NO_MESSAGE) instead of
        // returning an empty QueryResult when the key matches nothing.
        when(adminExt.queryMessage("TopicA", "order-1", 64, 100L, 200L))
                .thenThrow(new MQClientException(ResponseCode.NO_MESSAGE,
                        "query message by key finished, but no message."));

        assertThat(provider.queryMessages(
                "instance-a", "TopicA", null, null, "order-1", 100L, 200L)).isEmpty();
    }

    @Test
    void queryByUniqueKeyWithoutWindowUsesTwoArgAdminLookupTest() throws Exception {
        MQAdminImpl mqAdmin = mockUniqKeyLookupAdmin();
        MessageExt message = new MessageExt();
        message.setMsgId("msg-1");
        message.setTopic("TopicA");
        when(mqAdmin.queryMessageByUniqKey("TopicA", "uniq-1")).thenReturn(message);

        List<MessageRecordVO> result = provider.queryMessageByUniqueKey(
                "instance-a", "TopicA", "uniq-1", null, null);

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().getMsgId()).isEqualTo("msg-1");
        verify(adminExt, never()).queryMessageByUniqKey(any(), anyString(), anyString(),
                anyInt(), anyLong(), anyLong());
    }

    @Test
    void queryByUniqueKeyWithoutWindowReturnsEmptyWhenNoMatchTest() throws Exception {
        MQAdminImpl mqAdmin = mockUniqKeyLookupAdmin();
        when(mqAdmin.queryMessageByUniqKey("TopicA", "uniq-404")).thenReturn(null);

        assertThat(provider.queryMessageByUniqueKey(
                "instance-a", "TopicA", "uniq-404", null, null)).isEmpty();
    }

    @Test
    void queryByUniqueKeyWithWindowUsesSixArgAdminLookupTest() throws Exception {
        MessageExt message = new MessageExt();
        message.setMsgId("msg-9");
        message.setTopic("TopicA");
        when(adminExt.queryMessageByUniqKey(null, "TopicA", "uniq-1", 1, 100L, 200L))
                .thenReturn(new QueryResult(0L, List.of(message)));

        List<MessageRecordVO> result = provider.queryMessageByUniqueKey(
                "instance-a", "TopicA", "uniq-1", 100L, 200L);

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().getMsgId()).isEqualTo("msg-9");
        verify(adminExt, never()).getDefaultMQAdminExtImpl();
    }

    @Test
    void queryByUniqueKeyDegradesToEmptyWhenIndexHasNoMatchTest() throws Exception {
        when(adminExt.queryMessageByUniqKey(null, "TopicA", "uniq-404", 1, 100L, 200L))
                .thenThrow(new MQClientException(ResponseCode.QUERY_NOT_FOUND,
                        "Can not find message"));

        assertThat(provider.queryMessageByUniqueKey(
                "instance-a", "TopicA", "uniq-404", 100L, 200L)).isEmpty();
    }

    @Test
    void queryByUniqueKeySurfacesAdminFailureTest() throws Exception {
        when(adminExt.queryMessageByUniqKey(null, "TopicA", "uniq-1", 1, 100L, 200L))
                .thenThrow(new IllegalStateException("broker unavailable"));

        assertThatThrownBy(() -> provider.queryMessageByUniqueKey(
                "instance-a", "TopicA", "uniq-1", 100L, 200L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Failed to query message by unique key: broker unavailable")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(502));
    }

    private MQAdminImpl mockUniqKeyLookupAdmin() {
        DefaultMQAdminExtImpl adminExtImpl = mock(DefaultMQAdminExtImpl.class);
        MQClientInstance clientInstance = mock(MQClientInstance.class);
        MQAdminImpl mqAdmin = mock(MQAdminImpl.class);
        when(adminExt.getDefaultMQAdminExtImpl()).thenReturn(adminExtImpl);
        when(adminExtImpl.getMqClientInstance()).thenReturn(clientInstance);
        when(clientInstance.getMQAdminImpl()).thenReturn(mqAdmin);
        return mqAdmin;
    }

    @Test
    void queryByKeyReportsTruncationWhenTheBrokerBudgetIsReachedTest() throws Exception {
        when(adminExt.queryMessage("TopicA", "order-1", 64, 100L, 200L))
                .thenReturn(new QueryResult(0L, keyQueryMatches(64)));

        MessageQueryResult result = provider.queryMessagesDetailed(
                "instance-a", "TopicA", null, null, "order-1", 100L, 200L);

        assertThat(result.mayBeTruncated()).isTrue();
        assertThat(result.messages()).hasSize(64);
    }

    @Test
    void queryByKeyStaysCompleteBelowTheBrokerBudgetTest() throws Exception {
        when(adminExt.queryMessage("TopicA", "order-1", 64, 100L, 200L))
                .thenReturn(new QueryResult(0L, keyQueryMatches(63)));

        MessageQueryResult result = provider.queryMessagesDetailed(
                "instance-a", "TopicA", null, null, "order-1", 100L, 200L);

        assertThat(result.mayBeTruncated()).isFalse();
        assertThat(result.messages()).hasSize(63);
    }

    @Test
    void queryByKeyKeepsTheTruncationSignalWhenTagFilteringDropsEveryRowTest() throws Exception {
        when(adminExt.queryMessage("TopicA", "order-1", 64, 100L, 200L))
                .thenReturn(new QueryResult(0L, keyQueryMatches(64)));

        MessageQueryResult result = provider.queryMessagesDetailed(
                "instance-a", "TopicA", null, "TagA", "order-1", 100L, 200L);

        assertThat(result.mayBeTruncated()).isTrue();
        assertThat(result.messages()).isEmpty();
    }

    @Test
    void queryByKeyReportsCompleteWhenTheClientReportsNoMessageTest() throws Exception {
        // The NO_MESSAGE degradation must travel through the Detailed path too, otherwise a
        // key that matches nothing would surface as possibly truncated instead of complete.
        when(adminExt.queryMessage("TopicA", "order-1", 64, 100L, 200L))
                .thenThrow(new MQClientException(ResponseCode.NO_MESSAGE,
                        "query message by key finished, but no message."));

        MessageQueryResult result = provider.queryMessagesDetailed(
                "instance-a", "TopicA", null, null, "order-1", 100L, 200L);

        assertThat(result.mayBeTruncated()).isFalse();
        assertThat(result.messages()).isEmpty();
    }

    private static List<MessageExt> keyQueryMatches(int count) {
        return IntStream.range(0, count)
                .mapToObj(index -> {
                    MessageExt message = new MessageExt();
                    message.setTopic("TopicA");
                    message.setMsgId("msg-" + index);
                    return message;
                })
                .toList();
    }

    @Test
    void queryByMsgIdUsesDecodedPhysicalOffsetForFallback() throws Exception {
        String msgId = "AC1E0A6400002A9F0000000001A3F2B1";
        MQClientAPIImpl clientApi = mockOffsetLookupClient();
        MessageExt message = new MessageExt();
        message.setMsgId(msgId);
        message.setTopic("TopicA");
        when(adminExt.viewMessage("TopicA", msgId))
                .thenThrow(new IllegalStateException("primary lookup failed"));
        when(clientApi.viewMessage("172.30.10.100:10911", "TopicA", 27521713L, 3000L))
                .thenReturn(message);

        List<MessageRecordVO> result = provider.queryMessages(
                "instance-a", "TopicA", msgId, null, null, 100L, 200L);

        assertThat(result).singleElement().extracting(MessageRecordVO::getMsgId).isEqualTo(msgId);
        verify(clientApi).viewMessage("172.30.10.100:10911", "TopicA", 27521713L, 3000L);
    }

    @Test
    void queryByMsgIdSurfacesOffsetFallbackFailureTest() throws Exception {
        String msgId = "AC1E0A6400002A9F0000000001A3F2B1";
        MQClientAPIImpl clientApi = mockOffsetLookupClient();
        when(adminExt.viewMessage("TopicA", msgId))
                .thenThrow(new IllegalStateException("primary lookup failed"));
        when(clientApi.viewMessage("172.30.10.100:10911", "TopicA", 27521713L, 3000L))
                .thenThrow(new IllegalStateException("broker unavailable"));

        assertThatThrownBy(() -> provider.queryMessages(
                "instance-a", "TopicA", msgId, null, null, 100L, 200L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Failed to query message by id: broker unavailable")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(502));
    }

    @Test
    void queryByMsgIdIgnoresUnrelatedTimeBounds() throws Exception {
        MessageExt message = new MessageExt();
        message.setMsgId("msg-1");
        message.setTopic("TopicA");
        when(adminExt.viewMessage("TopicA", "msg-1")).thenReturn(message);

        assertThat(provider.queryMessages(
                "instance-a", "TopicA", "msg-1", null, null, 200L, 100L))
                .singleElement().extracting(MessageRecordVO::getMsgId).isEqualTo("msg-1");
        assertThat(provider.queryMessages(
                "instance-a", "TopicA", "msg-1", null, null, 100L, 100L))
                .singleElement().extracting(MessageRecordVO::getMsgId).isEqualTo("msg-1");

        verify(adminExt, times(2)).viewMessage("TopicA", "msg-1");
    }

    @Test
    void queryByMsgIdRejectsDecodedBrokerOutsideKnownTopology() throws Exception {
        String msgId = MessageDecoder.createMessageId(new InetSocketAddress("10.2.3.4", 10911), 12345L);
        when(adminExt.examineBrokerClusterInfo()).thenReturn(clusterInfoWithBrokerAddresses("172.30.10.100:10911"));

        List<MessageRecordVO> result = provider.queryMessages(
                "instance-a", "TopicA", msgId, null, null, 100L, 200L);

        assertThat(result).isEmpty();
        verify(adminExt, never()).viewMessage(anyString(), anyString());
        verify(adminExt, never()).getDefaultMQAdminExtImpl();
    }

    @Test
    void queryByMsgIdRejectsOffsetIdWhenTopologyCannotBeVerified() throws Exception {
        String msgId = MessageDecoder.createMessageId(new InetSocketAddress("172.30.10.100", 10911), 12345L);
        when(adminExt.examineBrokerClusterInfo()).thenThrow(new IllegalStateException("nameserver unreachable"));

        List<MessageRecordVO> result = provider.queryMessages(
                "instance-a", "TopicA", msgId, null, null, 100L, 200L);

        assertThat(result).isEmpty();
        verify(adminExt, never()).viewMessage(anyString(), anyString());
        verify(adminExt, never()).getDefaultMQAdminExtImpl();
    }

    @Test
    void queryByMsgIdRejectsOffsetIdWhenTopologyIsEmpty() throws Exception {
        String msgId = MessageDecoder.createMessageId(new InetSocketAddress("172.30.10.100", 10911), 12345L);
        when(adminExt.examineBrokerClusterInfo()).thenReturn(clusterInfoWithBrokerAddresses());

        List<MessageRecordVO> result = provider.queryMessages(
                "instance-a", "TopicA", msgId, null, null, 100L, 200L);

        assertThat(result).isEmpty();
        verify(adminExt, never()).viewMessage(anyString(), anyString());
    }

    @Test
    void queryByMsgIdTreatsKnownNonOffsetAbsenceAsEmptyTest() throws Exception {
        when(adminExt.viewMessage("TopicA", "uniq-key-1"))
                .thenThrow(new MQClientException(ResponseCode.QUERY_NOT_FOUND,
                        "query message by key finished, but no message"));

        List<MessageRecordVO> result = provider.queryMessages(
                "instance-a", "TopicA", "uniq-key-1", null, null, 100L, 200L);

        assertThat(result).isEmpty();
        verify(adminExt).viewMessage("TopicA", "uniq-key-1");
        verify(adminExt, never()).examineBrokerClusterInfo();
    }

    @Test
    void queryByMsgIdSurfacesNonOffsetLookupFailureTest() throws Exception {
        when(adminExt.viewMessage("TopicA", "uniq-key-failure"))
                .thenThrow(new IllegalStateException("nameserver unavailable"));

        assertThatThrownBy(() -> provider.queryMessages(
                "instance-a", "TopicA", "uniq-key-failure", null, null, 100L, 200L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Failed to query message by id: nameserver unavailable")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(502));
    }

    @Test
    void queryByMsgIdStillViewsMessagesInsideKnownTopology() throws Exception {
        String msgId = MessageDecoder.createMessageId(
                new InetSocketAddress("172.30.10.100", 10911), 12345L);
        MessageExt message = new MessageExt();
        message.setMsgId(msgId);
        message.setTopic("TopicA");
        when(adminExt.examineBrokerClusterInfo()).thenReturn(clusterInfoWithBrokerAddresses("172.30.10.100:10911"));
        when(adminExt.viewMessage("TopicA", msgId)).thenReturn(message);

        List<MessageRecordVO> result = provider.queryMessages(
                "instance-a", "TopicA", msgId, null, null, 100L, 200L);

        assertThat(result).singleElement().extracting(MessageRecordVO::getMsgId).isEqualTo(msgId);
        verify(adminExt).viewMessage("TopicA", msgId);
    }

    @Test
    void queryByTopicSurfacesPullConsumerFailure() throws Exception {
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA"))
                .thenThrow(new IllegalStateException("nameserver unavailable"));

        assertThatThrownBy(() -> provider.queryMessages(
                "instance-a", "TopicA", null, null, null, 100L, 200L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Failed to query messages by topic: nameserver unavailable")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(502));
    }

    @Test
    void queryByTopicDegradesToEmptyForRetryTopicReadBlockTest() throws Exception {
        String retryTopic = MixAll.RETRY_GROUP_TOPIC_PREFIX + "group-a";
        MessageQueue queue = new MessageQueue(retryTopic, "broker-a", 0);
        when(pullConsumer.fetchSubscribeMessageQueues(retryTopic)).thenReturn(Set.of(queue));
        mockQueueWindow(pullConsumer, queue, 100L, 200L, 10L, 10L, 11L, 11L);
        when(pullConsumer.pull(eq(queue), eq("*"), eq(10L), eq(32)))
                .thenThrow(new MQClientException(
                        "CODE: 16  DESC: retry topic does not match consumer group. BROKER: broker-a:10911", null));

        List<MessageRecordVO> messages = provider.queryMessages(
                "instance-a", retryTopic, null, null, null, 100L, 200L);

        assertThat(messages).isEmpty();
    }

    @Test
    void queryByTopicReturnsEmptyListWhenTopicNotExistTest() throws Exception {
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA"))
                .thenThrow(new MQClientException(ResponseCode.TOPIC_NOT_EXIST,
                        "No topic route info in name server for the topic: TopicA"));

        assertThat(provider.queryMessages(
                "instance-a", "TopicA", null, null, null, 100L, 200L)).isEmpty();
    }

    @Test
    @Timeout(value = 1, unit = TimeUnit.SECONDS)
    void queryByTopicStopsWhenPullOffsetDoesNotAdvance() throws Exception {
        MessageQueue queue = new MessageQueue("TopicA", "broker-a", 0);
        PullResult stalledResult = new PullResult(PullStatus.FOUND, 10, 0, 10, List.of());
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of(queue));
        mockQueueWindow(pullConsumer, queue, 100L, 200L, 10L, 10L, 11L, 11L);
        when(pullConsumer.pull(eq(queue), eq("*"), eq(10L), eq(32))).thenReturn(stalledResult);

        List<MessageRecordVO> messages = provider.queryMessages(
                "instance-a", "TopicA", null, null, null, 100L, 200L);

        assertThat(messages).isEmpty();
        verify(pullConsumer, times(1)).pull(queue, "*", 10L, 32);
    }

    @Test
    void queryByTopicReportsTruncationWhenTheTailScanBudgetClampsTheWindowTest() throws Exception {
        MessageQueue queue = new MessageQueue("TopicA", "broker-a", 0);
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of(queue));
        // The window is wider than the guarded tail budget, so the scan plan clamps the
        // start forward and older messages inside the window are never read.
        mockQueueWindow(pullConsumer, queue, 100L, 200L, 0L, 0L,
                2 * TOPIC_TAIL_SCAN_BUDGET, 2 * TOPIC_TAIL_SCAN_BUDGET);
        when(pullConsumer.pull(eq(queue), eq("*"), eq(TOPIC_TAIL_SCAN_BUDGET), eq(32)))
                .thenReturn(new PullResult(PullStatus.NO_NEW_MSG, 2 * TOPIC_TAIL_SCAN_BUDGET, 0L,
                        2 * TOPIC_TAIL_SCAN_BUDGET, List.of()));

        MessageQueryResult result = provider.queryMessagesDetailed(
                "instance-a", "TopicA", null, null, null, 100L, 200L);

        assertThat(result.mayBeTruncated()).isTrue();
        assertThat(result.messages()).isEmpty();
    }

    @Test
    void queryByTopicReportsTruncationWhenThePullBudgetIsExhaustedTest() throws Exception {
        MessageQueue queue = new MessageQueue("TopicA", "broker-a", 0);
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of(queue));
        mockQueueWindow(pullConsumer, queue, 100L, 200L, 0L, 0L, 200L, 200L);
        when(pullConsumer.pull(eq(queue), eq("*"), anyLong(), eq(32))).thenAnswer(invocation ->
                new PullResult(PullStatus.NO_MATCHED_MSG, (Long) invocation.getArgument(2) + 1,
                        0L, 200L, null));

        MessageQueryResult result = provider.queryMessagesDetailed(
                "instance-a", "TopicA", null, null, null, 100L, 200L);

        assertThat(result.mayBeTruncated()).isTrue();
        assertThat(result.messages()).isEmpty();
    }

    @Test
    void queryByTopicReportsTruncationWhenAQueueReturnsNoPullResultTest() throws Exception {
        MessageQueue queue = new MessageQueue("TopicA", "broker-a", 0);
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of(queue));
        mockQueueWindow(pullConsumer, queue, 100L, 200L, 10L, 10L, 50L, 50L);
        when(pullConsumer.pull(queue, "*", 10L, 32)).thenReturn(null);

        MessageQueryResult result = provider.queryMessagesDetailed(
                "instance-a", "TopicA", null, null, null, 100L, 200L);

        assertThat(result.mayBeTruncated()).isTrue();
        assertThat(result.messages()).isEmpty();
    }

    @Test
    void queryByTopicReportsTruncationWhenPullOffsetDoesNotAdvanceTest() throws Exception {
        MessageQueue queue = new MessageQueue("TopicA", "broker-a", 0);
        PullResult stalledResult = new PullResult(PullStatus.FOUND, 10, 0, 10, List.of());
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of(queue));
        mockQueueWindow(pullConsumer, queue, 100L, 200L, 10L, 10L, 11L, 11L);
        when(pullConsumer.pull(eq(queue), eq("*"), eq(10L), eq(32))).thenReturn(stalledResult);

        MessageQueryResult result = provider.queryMessagesDetailed(
                "instance-a", "TopicA", null, null, null, 100L, 200L);

        assertThat(result.mayBeTruncated()).isTrue();
        assertThat(result.messages()).isEmpty();
    }

    @Test
    void queryByTopicReportsTruncationWhenOffsetIllegalKeepsRecurringTest() throws Exception {
        MessageQueue queue = new MessageQueue("TopicA", "broker-a", 0);
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of(queue));
        mockQueueWindow(pullConsumer, queue, 100L, 200L, 10L, 10L, 50L, 50L);
        for (long offset : new long[] {10L, 11L, 12L, 13L}) {
            when(pullConsumer.pull(queue, "*", offset, 32))
                    .thenReturn(new PullResult(PullStatus.OFFSET_ILLEGAL, offset + 1, 0L, 50L, null));
        }

        MessageQueryResult result = provider.queryMessagesDetailed(
                "instance-a", "TopicA", null, null, null, 100L, 200L);

        assertThat(result.mayBeTruncated()).isTrue();
        assertThat(result.messages()).isEmpty();
    }

    @Test
    void queryByTopicReportsTruncationWhenTheResultBudgetDropsOlderCandidatesTest() throws Exception {
        MessageQueue olderQueue = new MessageQueue("TopicA", "broker-a", 0);
        MessageQueue newerQueue = new MessageQueue("TopicA", "broker-a", 1);
        PullResult olderPullResult = new PullResult(PullStatus.FOUND, 11L, 10L, 10L,
                IntStream.range(0, 200)
                        .mapToObj(index -> topicMessage("older-" + index, 150L))
                        .toList());
        PullResult newerPullResult = new PullResult(PullStatus.FOUND, 11L, 10L, 10L,
                List.of(topicMessage("newer", 250L)));
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA"))
                .thenReturn(new LinkedHashSet<>(List.of(olderQueue, newerQueue)));
        mockQueueWindow(pullConsumer, olderQueue, 100L, 300L, 10L, 10L, 11L, 11L);
        mockQueueWindow(pullConsumer, newerQueue, 100L, 300L, 10L, 10L, 11L, 11L);
        when(pullConsumer.pull(olderQueue, "*", 10L, 32)).thenReturn(olderPullResult);
        when(pullConsumer.pull(newerQueue, "*", 10L, 32)).thenReturn(newerPullResult);

        MessageQueryResult result = provider.queryMessagesDetailed(
                "instance-a", "TopicA", null, null, null, 100L, 300L);

        assertThat(result.mayBeTruncated()).isTrue();
        assertThat(result.messages()).hasSize(200);
    }

    @Test
    void queryByTopicStaysCompleteWhenTheScannedWindowIsExhaustedTest() throws Exception {
        MessageQueue queue = new MessageQueue("TopicA", "broker-a", 0);
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of(queue));
        mockQueueWindow(pullConsumer, queue, 100L, 200L, 10L, 10L, 50L, 50L);
        when(pullConsumer.pull(eq(queue), eq("*"), eq(10L), eq(32)))
                .thenReturn(new PullResult(PullStatus.FOUND, 50L, 10L, 50L,
                        List.of(topicMessage("msg-in-window", 150L))));

        MessageQueryResult result = provider.queryMessagesDetailed(
                "instance-a", "TopicA", null, null, null, 100L, 200L);

        assertThat(result.mayBeTruncated()).isFalse();
        assertThat(result.messages()).extracting(MessageRecordVO::getMsgId)
                .containsExactly("msg-in-window");
    }

    @ParameterizedTest
    @CsvSource(value = {"FOUND", "NULL"}, nullValues = "NULL")
    void queryByTopicMarksResultIncompleteForMalformedResponseTest(PullStatus status) throws Exception {
        MessageQueue queue = new MessageQueue("TopicA", "broker-a", 0);
        PullResult malformedResult = new PullResult(status, 11L, 10L, 10L, null);
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of(queue));
        mockQueueWindow(pullConsumer, queue, 100L, 200L, 10L, 10L, 11L, 11L);
        when(pullConsumer.pull(eq(queue), eq("*"), eq(10L), eq(32))).thenReturn(malformedResult);

        MessageQueryResult result = provider.queryMessagesDetailed(
                "instance-a", "TopicA", null, null, null, 100L, 200L);

        assertThat(result.messages()).isEmpty();
        assertThat(result.mayBeTruncated()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 201})
    void queryByTopicReportsResultBudgetOverflowTest(int matchingCount) throws Exception {
        MessageQueue queue = new MessageQueue("TopicA", "broker-a", 0);
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of(queue));
        mockQueueWindow(pullConsumer, queue, 100L, 500L, 0L, 0L, matchingCount, matchingCount);
        when(pullConsumer.pull(eq(queue), eq("*"), anyLong(), eq(32)))
                .thenAnswer(invocation -> topicPullBatch(invocation.getArgument(2), matchingCount, 100L));

        MessageQueryResult result = provider.queryMessagesDetailed(
                "instance-a", "TopicA", null, null, null, 100L, 500L);

        assertThat(result.messages()).hasSize(200);
        assertThat(result.messages().get(0).getMsgId()).isEqualTo("msg-" + (matchingCount - 1));
        assertThat(result.messages().get(199).getMsgId()).isEqualTo("msg-" + (matchingCount - 200));
        assertThat(result.mayBeTruncated()).isEqualTo(matchingCount > 200);
    }

    @Test
    void queryByTopicDoesNotCountFilteredRowsAgainstResultBudgetTest() throws Exception {
        MessageQueue queue = new MessageQueue("TopicA", "broker-a", 0);
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of(queue));
        mockQueueWindow(pullConsumer, queue, 100L, 500L, 0L, 0L, 300L, 300L);
        when(pullConsumer.pull(eq(queue), eq("*"), anyLong(), eq(32)))
                .thenAnswer(invocation -> {
                    PullResult batch = topicPullBatch(invocation.getArgument(2), 300L, 100L);
                    batch.getMsgFoundList().forEach(message -> message.setTags(
                            message.getStoreTimestamp() >= 200L ? "wanted" : "other"));
                    return batch;
                });

        MessageQueryResult result = provider.queryMessagesDetailed(
                "instance-a", "TopicA", null, "wanted", null, 100L, 500L);

        assertThat(result.messages()).hasSize(200);
        assertThat(result.messages()).extracting(MessageRecordVO::getTag).containsOnly("wanted");
        assertThat(result.mayBeTruncated()).isFalse();
    }

    @Test
    void queryByTopicSortsMessagesAcrossQueuesNewestFirst() throws Exception {
        MessageQueue olderQueue = new MessageQueue("TopicA", "broker-a", 0);
        MessageQueue newerQueue = new MessageQueue("TopicA", "broker-a", 1);
        PullResult olderPullResult = new PullResult(PullStatus.FOUND, 11L, 10L, 10L,
                List.of(topicMessage("older", 150L)));
        PullResult newerPullResult = new PullResult(PullStatus.FOUND, 11L, 10L, 10L,
                List.of(topicMessage("newer", 250L)));
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA"))
                .thenReturn(new LinkedHashSet<>(List.of(olderQueue, newerQueue)));
        mockQueueWindow(pullConsumer, olderQueue, 100L, 300L, 10L, 10L, 11L, 11L);
        mockQueueWindow(pullConsumer, newerQueue, 100L, 300L, 10L, 10L, 11L, 11L);
        when(pullConsumer.pull(olderQueue, "*", 10L, 32)).thenReturn(olderPullResult);
        when(pullConsumer.pull(newerQueue, "*", 10L, 32)).thenReturn(newerPullResult);

        List<MessageRecordVO> messages = provider.queryMessages(
                "instance-a", "TopicA", null, null, null, 100L, 300L);

        assertThat(messages).extracting(MessageRecordVO::getMsgId)
                .containsExactly("newer", "older");
    }

    @Test
    void queryByTopicRetriesFromCorrectedOffsetAfterOffsetIllegal() throws Exception {
        MessageQueue queue = new MessageQueue("TopicA", "broker-a", 0);
        MessageExt message = new MessageExt();
        message.setMsgId("msg-after-correction");
        message.setTopic("TopicA");
        message.setBody("payload".getBytes(StandardCharsets.UTF_8));
        message.setStoreTimestamp(150L);
        PullResult illegalOffset = new PullResult(PullStatus.OFFSET_ILLEGAL, 20L, 0L, 30L, null);
        PullResult foundAfterCorrection = new PullResult(PullStatus.FOUND, 40L, 20L, 30L, List.of(message));
        PullResult endOfQueue = new PullResult(PullStatus.NO_NEW_MSG, 50L, 40L, 40L, List.of());
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of(queue));
        mockQueueWindow(pullConsumer, queue, 100L, 200L, 10L, 10L, 50L, 50L);
        when(pullConsumer.pull(eq(queue), eq("*"), eq(10L), eq(32))).thenReturn(illegalOffset);
        when(pullConsumer.pull(eq(queue), eq("*"), eq(20L), eq(32))).thenReturn(foundAfterCorrection);
        when(pullConsumer.pull(eq(queue), eq("*"), eq(40L), eq(32))).thenReturn(endOfQueue);

        List<MessageRecordVO> messages = provider.queryMessages(
                "instance-a", "TopicA", null, null, null, 100L, 200L);

        assertThat(messages).extracting(MessageRecordVO::getMsgId).containsExactly("msg-after-correction");
        verify(pullConsumer).pull(queue, "*", 10L, 32);
        verify(pullConsumer).pull(queue, "*", 20L, 32);
        verify(pullConsumer).pull(queue, "*", 40L, 32);
    }

    @Test
    void queryByTopicBoundsRepeatedUnmatchedBatchesTest() throws Exception {
        MessageQueue queue = new MessageQueue("TopicA", "broker-a", 0);
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of(queue));
        mockQueueWindow(pullConsumer, queue, 100L, 200L, 0L, 0L, 100L, 100L);
        when(pullConsumer.pull(eq(queue), eq("*"), anyLong(), eq(32))).thenAnswer(invocation ->
                new PullResult(PullStatus.NO_MATCHED_MSG, (Long) invocation.getArgument(2) + 1,
                        0L, 100L, null));

        assertThat(provider.queryMessages("instance-a", "TopicA", null, null, null, 100L, 200L)).isEmpty();

        verify(pullConsumer, times(35)).pull(eq(queue), eq("*"), anyLong(), eq(32));
    }

    @Test
    void queryByTopicStopsWhenUnmatchedBatchDoesNotAdvanceTest() throws Exception {
        MessageQueue queue = new MessageQueue("TopicA", "broker-a", 0);
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of(queue));
        mockQueueWindow(pullConsumer, queue, 100L, 200L, 10L, 10L, 30L, 30L);
        when(pullConsumer.pull(queue, "*", 10L, 32))
                .thenReturn(new PullResult(PullStatus.NO_MATCHED_MSG, 10L, 0L, 30L, null));

        assertThat(provider.queryMessages("instance-a", "TopicA", null, null, null, 100L, 200L)).isEmpty();

        verify(pullConsumer, times(1)).pull(eq(queue), eq("*"), anyLong(), eq(32));
    }

    @Test
    void queryByTopicContinuesAfterUnmatchedBatchTest() throws Exception {
        MessageQueue queue = new MessageQueue("TopicA", "broker-a", 0);
        MessageExt message = new MessageExt();
        message.setMsgId("msg-after-gap");
        message.setTopic("TopicA");
        message.setBody("payload".getBytes(StandardCharsets.UTF_8));
        message.setStoreTimestamp(150L);
        PullResult unmatchedBatch = new PullResult(PullStatus.NO_MATCHED_MSG, 20L, 0L, 50L, null);
        PullResult foundAfterGap = new PullResult(PullStatus.FOUND, 40L, 20L, 50L, List.of(message));
        PullResult endOfQueue = new PullResult(PullStatus.NO_NEW_MSG, 50L, 40L, 50L, List.of());
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of(queue));
        mockQueueWindow(pullConsumer, queue, 100L, 200L, 10L, 10L, 50L, 50L);
        when(pullConsumer.pull(eq(queue), eq("*"), eq(10L), eq(32))).thenReturn(unmatchedBatch);
        when(pullConsumer.pull(eq(queue), eq("*"), eq(20L), eq(32))).thenReturn(foundAfterGap);
        when(pullConsumer.pull(eq(queue), eq("*"), eq(40L), eq(32))).thenReturn(endOfQueue);

        List<MessageRecordVO> messages = provider.queryMessages(
                "instance-a", "TopicA", null, null, null, 100L, 200L);

        assertThat(messages).extracting(MessageRecordVO::getMsgId).containsExactly("msg-after-gap");
        verify(pullConsumer).pull(queue, "*", 10L, 32);
        verify(pullConsumer).pull(queue, "*", 20L, 32);
        verify(pullConsumer).pull(queue, "*", 40L, 32);
    }

    @Test
    void queryByTopicResetsIllegalOffsetCounterAfterUnmatchedBatchTest() throws Exception {
        MessageQueue queue = new MessageQueue("TopicA", "broker-a", 0);
        MessageExt message = new MessageExt();
        message.setMsgId("msg-after-gap");
        message.setTopic("TopicA");
        message.setBody("payload".getBytes(StandardCharsets.UTF_8));
        message.setStoreTimestamp(150L);
        PullResult unmatchedBatch = new PullResult(PullStatus.NO_MATCHED_MSG, 17L, 0L, 50L, null);
        PullResult foundAfterGap = new PullResult(PullStatus.FOUND, 40L, 20L, 50L, List.of(message));
        PullResult endOfQueue = new PullResult(PullStatus.NO_NEW_MSG, 50L, 40L, 50L, List.of());
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of(queue));
        mockQueueWindow(pullConsumer, queue, 100L, 200L, 10L, 10L, 50L, 50L);
        for (long offset : new long[] {10L, 11L, 12L, 17L, 18L, 19L}) {
            when(pullConsumer.pull(queue, "*", offset, 32))
                    .thenReturn(new PullResult(PullStatus.OFFSET_ILLEGAL, offset + 1, 0L, 50L, null));
        }
        when(pullConsumer.pull(queue, "*", 13L, 32)).thenReturn(unmatchedBatch);
        when(pullConsumer.pull(eq(queue), eq("*"), eq(20L), eq(32))).thenReturn(foundAfterGap);
        when(pullConsumer.pull(eq(queue), eq("*"), eq(40L), eq(32))).thenReturn(endOfQueue);

        List<MessageRecordVO> messages = provider.queryMessages(
                "instance-a", "TopicA", null, null, null, 100L, 200L);

        assertThat(messages).extracting(MessageRecordVO::getMsgId).containsExactly("msg-after-gap");
        verify(pullConsumer).pull(queue, "*", 10L, 32);
        verify(pullConsumer).pull(queue, "*", 20L, 32);
        verify(pullConsumer).pull(queue, "*", 40L, 32);
    }

    @Test
    void queryByTopicKeepsNewestMessagesWhenEarlierQueuesFillTheDefaultLimit() throws Exception {
        MessageQueue olderQueue = new MessageQueue("TopicA", "broker-a", 0);
        MessageQueue newerQueue = new MessageQueue("TopicA", "broker-a", 1);
        PullResult olderPullResult = new PullResult(PullStatus.FOUND, 11L, 10L, 10L,
                IntStream.range(0, 200)
                        .mapToObj(index -> topicMessage("older-" + index, 150L))
                        .toList());
        PullResult newerPullResult = new PullResult(PullStatus.FOUND, 11L, 10L, 10L,
                List.of(topicMessage("newer", 250L)));
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA"))
                .thenReturn(new LinkedHashSet<>(List.of(olderQueue, newerQueue)));
        mockQueueWindow(pullConsumer, olderQueue, 100L, 300L, 10L, 10L, 11L, 11L);
        mockQueueWindow(pullConsumer, newerQueue, 100L, 300L, 10L, 10L, 11L, 11L);
        when(pullConsumer.pull(olderQueue, "*", 10L, 32)).thenReturn(olderPullResult);
        when(pullConsumer.pull(newerQueue, "*", 10L, 32)).thenReturn(newerPullResult);

        List<MessageRecordVO> messages = provider.queryMessages(
                "instance-a", "TopicA", null, null, null, 100L, 300L);

        assertThat(messages).hasSize(200);
        assertThat(messages.get(0).getMsgId()).isEqualTo("newer");
        assertThat(messages).extracting(MessageRecordVO::getMsgId)
                .contains("newer");
    }

    @Test
    void queryByTopicUsesMessageIdAsStableTieBreakerForEqualTimestamps() throws Exception {
        MessageQueue firstQueue = new MessageQueue("TopicA", "broker-a", 0);
        MessageQueue secondQueue = new MessageQueue("TopicA", "broker-a", 1);
        PullResult firstPullResult = new PullResult(PullStatus.FOUND, 11L, 10L, 10L,
                List.of(topicMessage("message-a", 250L)));
        PullResult secondPullResult = new PullResult(PullStatus.FOUND, 11L, 10L, 10L,
                List.of(topicMessage("message-b", 250L)));
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA"))
                .thenReturn(new LinkedHashSet<>(List.of(firstQueue, secondQueue)));
        mockQueueWindow(pullConsumer, firstQueue, 100L, 300L, 10L, 10L, 11L, 11L);
        mockQueueWindow(pullConsumer, secondQueue, 100L, 300L, 10L, 10L, 11L, 11L);
        when(pullConsumer.pull(firstQueue, "*", 10L, 32)).thenReturn(firstPullResult);
        when(pullConsumer.pull(secondQueue, "*", 10L, 32)).thenReturn(secondPullResult);

        List<MessageRecordVO> messages = provider.queryMessages(
                "instance-a", "TopicA", null, null, null, 100L, 300L);

        assertThat(messages).extracting(MessageRecordVO::getMsgId)
                .containsExactly("message-b", "message-a");
    }

    @Test
    void toRecordVOBoundsMessageBodyAndProperties() {
        MessageExt message = new MessageExt();
        message.setMsgId("msg-1");
        message.setTopic("TopicA");
        message.setBody("x".repeat(70 * 1024).getBytes(StandardCharsets.UTF_8));
        message.putUserProperty("large", "v".repeat(2 * 1024));
        for (int index = 0; index < 70; index++) {
            message.putUserProperty("property-" + index, "value");
        }

        MessageRecordVO record = provider.toRecordVO(message);

        assertThat(record.isBodyTruncated()).isTrue();
        assertThat(record.getBody()).hasSize(64 * 1024);
        assertThat(record.getBodyEncoding()).isEqualTo("UTF-8");
        assertThat(record.isPropertiesTruncated()).isTrue();
        assertThat(record.getProperties()).hasSize(64);
        assertThat(record.getProperties().get("large")).endsWith("...");
    }

    @Test
    void toRecordVOBase64EncodesBinaryPayloads() {
        MessageExt message = new MessageExt();
        message.setMsgId("msg-binary");
        message.setTopic("TopicA");
        message.setBody(new byte[] {(byte) 0xC3, (byte) 0x28});

        MessageRecordVO record = provider.toRecordVO(message);

        assertThat(record.getBodyEncoding()).isEqualTo("BASE64");
        assertThat(record.getBody()).isEqualTo("wyg=");
        assertThat(record.isBodyTruncated()).isFalse();
    }

    @Test
    void toRecordVOCarriesReconsumeTimes() {
        MessageExt message = new MessageExt();
        message.setMsgId("msg-retry");
        message.setTopic("TopicA");
        message.setReconsumeTimes(4);

        MessageRecordVO record = provider.toRecordVO(message);

        assertThat(record.getReconsumeTimes()).isEqualTo(4);
    }

    @Test
    void toRecordVODoesNotSplitUtf8CharacterAtBodyLimit() {
        MessageExt message = new MessageExt();
        message.setMsgId("msg-utf8");
        message.setTopic("TopicA");
        message.setBody(("x".repeat(64 * 1024 - 1) + "\u4E2Dsuffix").getBytes(StandardCharsets.UTF_8));

        MessageRecordVO record = provider.toRecordVO(message);

        assertThat(record.getBodyEncoding()).isEqualTo("UTF-8");
        assertThat(record.getBody()).isEqualTo("x".repeat(64 * 1024 - 1));
        assertThat(record.isBodyTruncated()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"13,true,false", "13,false,false", "14,true,false", "14,false,false",
                "15,true,false", "15,false,false", "13,true,true", "13,false,true",
                "14,true,true", "14,false,true", "15,true,true", "15,false,true"})
    void getMessageTraceShouldMatchSdkProducerTraceLayoutsTest(int fieldCount, boolean success,
                                                               boolean emptyOptionalFields) throws Exception {
        List<String> fields = new ArrayList<>(List.of("Pub", "1000", "cn", "prod-group", "TopicA", "msg-123",
                "tag1", "key1", "broker:10911", "15", "50", "0"));
        if (fieldCount >= 14) {
            fields.add(fieldCount == 14 && emptyOptionalFields ? "" : "offset-1");
        }
        fields.add(Boolean.toString(success));
        if (fieldCount == 15) {
            fields.add(emptyOptionalFields ? "" : "producer-host:1000");
        }
        String context = traceContext(fields.toArray(String[]::new));
        if (fieldCount == 13 && emptyOptionalFields) {
            context += TraceConstants.CONTENT_SPLITOR;
        }
        String body = traceBody(context);
        assertThat(TraceDataEncoder.decoderFromTraceDataString(body).getFirst().isSuccess()).isEqualTo(success);
        MessageExt traceMessage = new MessageExt();
        traceMessage.setBody(body.getBytes(StandardCharsets.UTF_8));
        when(adminExt.queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn(new QueryResult(0L, List.of(traceMessage)));

        TraceRecordVO record = provider.getMessageTrace("instance-a", "msg-123", "orders");

        assertThat(record.getNodes()).hasSize(1);
        TraceNodeVO produce = record.getNodes().getFirst();
        assertThat(produce.getTitle()).isEqualTo("produce");
        assertThat(produce.getStatus()).isEqualTo(success ? "finish" : "failed");
        assertThat(produce.getTimestamp()).isEqualTo(1000L);
        assertThat(produce.getCostTime()).isEqualTo(50L);
        assertThat(produce.getDescription()).isEqualTo("producer=prod-group, storeHost=broker:10911");
    }

    @Test
    void getMessageTraceByKeyShouldPreserveLegacyProducerSuccessAndFilterOtherKeysTest() throws Exception {
        String matching = traceContext("Pub", "1000", "cn", "prod-group", "TopicA", "msg-123",
                "tag1", "shared-key", "broker:10911", "15", "50", "0", "true");
        String unrelated = traceContext("Pub", "2000", "cn", "other-group", "TopicA", "msg-other",
                "tag1", "other-key", "broker:10911", "15", "50", "0", "true");
        MessageExt traceMessage = new MessageExt();
        traceMessage.setBody(traceBody(matching, unrelated).getBytes(StandardCharsets.UTF_8));
        when(adminExt.queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn(new QueryResult(0L, List.of(traceMessage)));

        TraceRecordVO record = provider.getMessageTraceByKey("instance-a", "shared-key", "orders", null);

        assertThat(record.getNodes()).hasSize(1);
        assertThat(record.getNodes().getFirst().getStatus()).isEqualTo("finish");
        assertThat(record.getNodes().getFirst().getDescription()).contains("prod-group");
    }

    void getMessageTraceParsesBatchedPubAndSubAfterContexts() throws Exception {
        // Field order follows RocketMQ 5.5.0 TraceDataEncoder:
        // Pub = type, time, region, group,
        // topic, msgId, tags, keys, storeHost, bodyLength, costTime, msgType, offsetMsgId, isSuccess.
        // SubAfter = type, requestId, msgId, costTime, isSuccess, keys, contextCode, timeStamp,
        // groupName.
        String pub = traceContext("Pub", "1000", "cn", "prod-group", "TopicA", "msg-123",
                "tag1", "key1", "broker:10911", "15", "50", "0", "offset-1", "true");
        String subAfter = traceContext("SubAfter", "req-1", "msg-123", "20", "true", "key1",
                "3", "3000", "cons-group");
        String otherMessage = traceContext("SubAfter", "req-2", "other-msg", "5", "false",
                "key-other", "0", "0", "other-group");
        MessageExt traceMessage = new MessageExt();
        traceMessage.setBody(traceBody(pub, subAfter, otherMessage).getBytes(StandardCharsets.UTF_8));
        QueryResult queryResult = new QueryResult(0L, List.of(traceMessage));
        when(adminExt.queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn(queryResult);

        TraceRecordVO record = provider.getMessageTrace("instance-a", "msg-123", "orders");

        assertThat(record.getNodes()).hasSize(2);
        TraceNodeVO produce = record.getNodes().get(0);
        assertThat(produce.getTitle()).isEqualTo("produce");
        assertThat(produce.getStatus()).isEqualTo("finish");
        assertThat(produce.getCostTime()).isEqualTo(50);
        assertThat(produce.getTimestamp()).isEqualTo(1000);
        assertThat(produce.getDescription()).contains("prod-group").contains("broker:10911");
        TraceNodeVO consume = record.getNodes().get(1);
        assertThat(consume.getTitle()).isEqualTo("consume");
        assertThat(consume.getStatus()).isEqualTo("finish");
        assertThat(consume.getCostTime()).isEqualTo(20);
        assertThat(consume.getTimestamp()).isEqualTo(3000);
        assertThat(consume.getDescription()).contains("cons-group");
        assertThat(record.getConsumerStatus()).hasSize(1);
        assertThat(record.getConsumerStatus().get(0).getGroup()).isEqualTo("cons-group");
        assertThat(record.getConsumerStatus().get(0).getDeliveryStatus())
                .isEqualTo(DeliveryStatus.success);
    }

    @Test
    void getMessageTraceResolvesPhysicalIdToSdkTraceIdentityTest() throws Exception {
        String physicalId = "AC1E0A6400002A9F0000000001A3F2B1";
        MessageExt original = originalWithTraceIdentity(physicalId, "logical-message-id");
        when(adminExt.viewMessage("orders", physicalId)).thenReturn(original);
        stubSdkTraceIndex("logical-message-id", physicalId);

        TraceRecordVO result = provider.getMessageTrace("instance-a", physicalId, "orders", "CUSTOM_TRACE");

        assertThat(result.getNodes()).extracting(TraceNodeVO::getTitle).containsExactly("produce", "consume");
        assertThat(result.getConsumerStatus()).singleElement().satisfies(status -> {
            assertThat(status.getGroup()).isEqualTo("consumer-group");
            assertThat(status.getDeliveryStatus()).isEqualTo(DeliveryStatus.success);
        });
        verify(adminExt).queryMessage(eq("CUSTOM_TRACE"), eq("logical-message-id"), eq(64),
                eq(original.getStoreTimestamp() - 5 * 60_000L), anyLong());
    }

    @Test
    void getMessageTraceResolvesDecodedLookupIdentityTest() throws Exception {
        String physicalId = "AC1E0A6400002A9F0000000001A3F2B1";
        MQClientAPIImpl clientApi = mockOffsetLookupClient();
        MessageExt original = originalWithTraceIdentity(physicalId, "logical-message-id");
        when(clientApi.viewMessage("172.30.10.100:10911", null, 27521713L, 3000L)).thenReturn(original);
        stubSdkTraceIndex("logical-message-id", physicalId);

        TraceRecordVO result = provider.getMessageTrace("instance-a", physicalId, null);

        assertThat(result.getNodes()).extracting(TraceNodeVO::getTitle).containsExactly("produce", "consume");
        verify(adminExt).queryMessage(eq("RMQ_SYS_TRACE_TOPIC"), eq("logical-message-id"), eq(64),
                eq(original.getStoreTimestamp() - 5 * 60_000L), anyLong());
    }

    @Test
    void getMessageTraceKeepsSuppliedLogicalIdTest() throws Exception {
        MessageExt original = originalWithTraceIdentity("physical-id", "logical-message-id");
        when(adminExt.viewMessage("orders", "logical-message-id")).thenReturn(original);
        stubSdkTraceIndex("logical-message-id", "physical-id");

        TraceRecordVO result = provider.getMessageTrace("instance-a", "logical-message-id", "orders");

        assertThat(result.getNodes()).extracting(TraceNodeVO::getTitle).containsExactly("produce", "consume");
        verify(adminExt).queryMessage(eq("RMQ_SYS_TRACE_TOPIC"), eq("logical-message-id"), eq(64),
                anyLong(), anyLong());
    }

    @Test
    void getMessageTraceKeepsIdWhenOriginalHasNoUniquePropertyTest() throws Exception {
        MessageExt original = originalWithTraceIdentity("legacy-message-id", null);
        when(adminExt.viewMessage("orders", "legacy-message-id")).thenReturn(original);
        stubSdkTraceIndex("legacy-message-id", "physical-id");

        TraceRecordVO result = provider.getMessageTrace("instance-a", "legacy-message-id", "orders");

        assertThat(result.getNodes()).extracting(TraceNodeVO::getTitle).containsExactly("produce", "consume");
    }

    private static MessageExt originalWithTraceIdentity(String physicalId, String logicalId) {
        MessageExt original = new MessageExt();
        original.setMsgId(physicalId);
        original.setTopic("orders");
        original.setStoreTimestamp(10_000_000L);
        if (logicalId != null) {
            MessageAccessor.putProperty(original, MessageConst.PROPERTY_UNIQ_CLIENT_MESSAGE_ID_KEYIDX, logicalId);
        }
        return original;
    }

    private void stubSdkTraceIndex(String logicalId, String physicalId) throws Exception {
        TraceTransferBean producer = sdkTrace(TraceType.Pub, logicalId, physicalId);
        TraceTransferBean consumer = sdkTrace(TraceType.SubAfter, logicalId, physicalId);
        TraceTransferBean other = sdkTrace(TraceType.Pub, "unrelated-message-id", "other-offset-id");
        assertThat(producer.getTransKey()).contains(logicalId).doesNotContain(physicalId);
        MessageExt traceMessage = new MessageExt();
        traceMessage.setBody((producer.getTransData() + consumer.getTransData() + other.getTransData())
                .getBytes(StandardCharsets.UTF_8));
        when(adminExt.queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenAnswer(invocation -> new QueryResult(0L,
                        producer.getTransKey().contains(invocation.<String>getArgument(1))
                                ? List.of(traceMessage) : List.of()));
    }

    private static TraceTransferBean sdkTrace(TraceType type, String logicalId, String physicalId) {
        TraceBean bean = new TraceBean();
        bean.setTopic("orders");
        bean.setMsgId(logicalId);
        bean.setOffsetMsgId(physicalId);
        bean.setKeys("order-key");
        bean.setTags("tag");
        bean.setStoreHost("172.30.10.100:10911");
        bean.setMsgType(MessageType.Normal_Msg);
        TraceContext context = new TraceContext();
        context.setTraceType(type);
        context.setAccessChannel(AccessChannel.LOCAL);
        context.setTimeStamp(10_000_000L);
        context.setGroupName(type == TraceType.Pub ? "producer-group" : "consumer-group");
        context.setRegionId("region-a");
        context.setSuccess(true);
        context.setTraceBeans(List.of(bean));
        return TraceDataEncoder.encoderFromContextBean(context);
    }

    @Test
    void getMessageTraceParsesEndTransactionState() throws Exception {
        String body = traceBody(traceContext("EndTransaction", "2000", "cn", "tx-group", "TopicA",
                "msg-tx", "tag2", "key2", "broker:10911", "0", "tx-1", "COMMIT_MESSAGE", "false"));
        MessageExt traceMessage = new MessageExt();
        traceMessage.setBody(body.getBytes(StandardCharsets.UTF_8));
        QueryResult queryResult = new QueryResult(0L, List.of(traceMessage));
        when(adminExt.queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn(queryResult);

        TraceRecordVO record = provider.getMessageTrace("instance-a", "msg-tx", "orders");

        assertThat(record.getNodes()).hasSize(1);
        TraceNodeVO transaction = record.getNodes().get(0);
        assertThat(transaction.getTitle()).isEqualTo("endTransaction");
        assertThat(transaction.getDescription())
                .contains("tx-group")
                .contains("transactionState=COMMIT_MESSAGE")
                .doesNotContain("transactionState=false");
        assertThat(record.getConsumerStatus()).isEmpty();
    }

    @Test
    void getMessageTraceShouldDeriveWindowFromTopicMessageStoreTimestamp() throws Exception {
        MessageExt original = new MessageExt();
        original.setMsgId("msg-with-topic");
        original.setStoreTimestamp(10_000_000L);
        when(adminExt.viewMessage("orders", "msg-with-topic")).thenReturn(original);
        when(adminExt.queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn(new QueryResult(0L, List.of()));

        provider.getMessageTrace("instance-a", "msg-with-topic", "orders");

        ArgumentCaptor<Long> beginCaptor = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<Long> endCaptor = ArgumentCaptor.forClass(Long.class);
        verify(adminExt).queryMessage(eq("RMQ_SYS_TRACE_TOPIC"), eq("msg-with-topic"), eq(64),
                beginCaptor.capture(), endCaptor.capture());
        assertThat(beginCaptor.getValue()).isEqualTo(10_000_000L - 5 * 60_000L);
        assertThat(endCaptor.getValue()).isGreaterThanOrEqualTo(10_000_000L + 24 * 3600_000L);
    }

    @Test
    void getMessageTraceShouldUseFallbackOneHourWindowWhenMessageTimestampCannotBeResolved() throws Exception {
        when(adminExt.queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn(new QueryResult(0L, List.of()));

        provider.getMessageTrace("instance-a", "invalid-offset-id", "orders");

        ArgumentCaptor<Long> beginCaptor = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<Long> endCaptor = ArgumentCaptor.forClass(Long.class);
        verify(adminExt).queryMessage(eq("RMQ_SYS_TRACE_TOPIC"), eq("invalid-offset-id"), eq(64),
                beginCaptor.capture(), endCaptor.capture());
        assertThat(endCaptor.getValue() - beginCaptor.getValue()).isBetween(3_660_000L, 3_670_000L);
    }

    @Test
    void offsetMessageIdFixtureShouldDecodeToBrokerAddressForTraceWindowTests() throws Exception {
        String offsetMsgId = MessageDecoder.createMessageId(
                new InetSocketAddress("127.0.0.1", 10911), 12345L);

        MessageId decoded = MessageDecoder.decodeMessageId(offsetMsgId);

        assertThat(decoded.getAddress()).isInstanceOf(InetSocketAddress.class);
        InetSocketAddress address = (InetSocketAddress) decoded.getAddress();
        assertThat(address.getHostString()).isEqualTo("127.0.0.1");
        assertThat(address.getPort()).isEqualTo(10911);
    }

    @Test
    void getMessageTraceParsesRecallState() throws Exception {
        String body = traceBody(traceContext("Recall", "2500", "cn", "producer-group", "TopicA",
                "msg-recall", "false"));
        MessageExt traceMessage = new MessageExt();
        traceMessage.setBody(body.getBytes(StandardCharsets.UTF_8));
        QueryResult queryResult = new QueryResult(0L, List.of(traceMessage));
        when(adminExt.queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn(queryResult);

        TraceRecordVO record = provider.getMessageTrace("instance-a", "msg-recall", "TopicA");

        assertThat(record.getNodes()).hasSize(1);
        TraceNodeVO recall = record.getNodes().get(0);
        assertThat(recall.getTitle()).isEqualTo("recall");
        assertThat(recall.getTimestamp()).isEqualTo(2500L);
        assertThat(recall.getStatus()).isEqualTo("failed");
        assertThat(recall.getCostTime()).isZero();
        assertThat(recall.getDescription()).contains("producer-group").contains("TopicA");
        assertThat(record.getConsumerStatus()).isEmpty();
    }

    @Test
    void getMessageTraceSurfacesAdminFailure() throws Exception {
        when(adminExt.queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenThrow(new IllegalStateException("broker unavailable"));

        assertThatThrownBy(() -> provider.getMessageTrace("instance-a", "msg-123", "orders"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Failed to query message trace: broker unavailable")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(502));

    }

    @Test
    void getMessageTraceReturnsEmptyTraceWhenClientReportsNoMessage() throws Exception {
        // A message without trace data (trace disabled on the producer or expired) is a
        // completed query with no records, not a remote failure.
        when(adminExt.queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenThrow(new MQClientException(ResponseCode.NO_MESSAGE,
                        "query message by key finished, but no message."));

        TraceRecordVO record = provider.getMessageTrace("instance-a", "msg-123", "orders");

        assertThat(record.getNodes()).isEmpty();
        assertThat(record.getConsumerStatus()).isEmpty();
    }

    @Test
    void getMessageTraceByKeyReturnsEmptyTraceWhenClientReportsNoMessage() throws Exception {
        when(adminExt.queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenThrow(new MQClientException(ResponseCode.NO_MESSAGE,
                        "query message by key finished, but no message."));

        TraceRecordVO record = provider.getMessageTraceByKey("instance-a", "key-1", "orders", null);

        assertThat(record.getNodes()).isEmpty();
        assertThat(record.getConsumerStatus()).isEmpty();
    }

    @Test
    void getMessageTraceQueriesCustomTraceTopicWhenProvided() throws Exception {
        String pub = traceContext("Pub", "1000", "cn", "prod-group", "TopicA", "msg-custom",
                "tag1", "key1", "broker:10911", "15", "50", "0", "offset-1", "true");
        MessageExt traceMessage = new MessageExt();
        traceMessage.setBody(traceBody(pub).getBytes(StandardCharsets.UTF_8));
        when(adminExt.queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn(new QueryResult(0L, List.of(traceMessage)));

        TraceRecordVO record =
                provider.getMessageTrace("instance-a", "msg-custom", "orders", "MY_TRACE_TOPIC");

        assertThat(record.getNodes()).hasSize(1);
        assertThat(record.getNodes().get(0).getTitle()).isEqualTo("produce");
        ArgumentCaptor<String> topicCaptor = ArgumentCaptor.forClass(String.class);
        verify(adminExt).queryMessage(topicCaptor.capture(), eq("msg-custom"), anyInt(), anyLong(), anyLong());
        assertThat(topicCaptor.getValue()).isEqualTo("MY_TRACE_TOPIC");
    }

    @Test
    void getMessageTraceByKeyParsesContextsOfDifferentMessagesSharingTheKey() throws Exception {
        // Two trace contexts belong to different message ids but share the same business key;
        // the key lookup must surface both instead of filtering on a single message id.
        String pubA = traceContext("Pub", "1000", "cn", "prod-group", "TopicA", "msg-a",
                "tag1", "shared-key", "broker:10911", "15", "50", "0", "offset-1", "true");
        String subB = traceContext("SubAfter", "req-b", "msg-b", "20", "true", "shared-key",
                "3", "3000", "cons-group");
        MessageExt traceMessage = new MessageExt();
        traceMessage.setBody(traceBody(pubA, subB).getBytes(StandardCharsets.UTF_8));
        when(adminExt.queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn(new QueryResult(0L, List.of(traceMessage)));

        TraceRecordVO record =
                provider.getMessageTraceByKey("instance-a", "shared-key", "orders", "CUSTOM_TRACE");

        assertThat(record.getNodes()).hasSize(2);
        assertThat(record.getConsumerStatus()).hasSize(1);
        assertThat(record.getConsumerStatus().get(0).getGroup()).isEqualTo("cons-group");
        ArgumentCaptor<String> topicCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(adminExt).queryMessage(topicCaptor.capture(), keyCaptor.capture(), anyInt(), anyLong(), anyLong());
        assertThat(topicCaptor.getValue()).isEqualTo("CUSTOM_TRACE");
        assertThat(keyCaptor.getValue()).isEqualTo("shared-key");
    }

    @Test
    void getMessageTraceByKeyKeepsOnlyContextsWhoseKeysContainTheQueryToken() throws Exception {
        // One trace message batches every context for the source topic. The index lists each
        // space-separated business key, so a lookup for order-A hits contexts for order-B and
        // order-A-suffix too. Only whole key tokens may be returned.
        String pubA = traceContext("Pub", "1000", "cn", "producer-a", "orders", "msg-a",
                "tag", "order-A", "127.0.0.1:10911", "10", "5", "0", "offset-msg-a", "true");
        String pubMulti = traceContext("Pub", "1001", "cn", "producer-a2", "orders", "msg-a2",
                "tag", "extra order-A", "127.0.0.1:10911", "10", "5", "0", "offset-msg-a2", "true");
        String pubB = traceContext("Pub", "1002", "cn", "producer-b", "orders", "msg-b",
                "tag", "order-B", "127.0.0.1:10911", "10", "5", "0", "offset-msg-b", "true");
        String subA = traceContext("SubAfter", "req-a", "msg-a", "5", "true", "order-A",
                "0", "3000", "consumer-a");
        String subB = traceContext("SubAfter", "req-b", "msg-b", "5", "false", "order-B",
                "0", "3001", "consumer-b");
        String subSuffix = traceContext("SubAfter", "req-suffix", "msg-prefix", "5", "false",
                "order-A-suffix", "0", "3002", "consumer-prefix");
        String txA = traceContext("EndTransaction", "1003", "cn", "tx-a", "orders", "msg-a",
                "tag", "extra order-A", "127.0.0.1:10911", "0", "tx-1", "COMMIT_MESSAGE", "false");
        String txB = traceContext("EndTransaction", "1004", "cn", "tx-b", "orders", "msg-b",
                "tag", "order-B", "127.0.0.1:10911", "0", "tx-2", "ROLLBACK_MESSAGE", "false");
        String recall = traceContext("Recall", "2500", "cn", "producer-recall", "orders", "msg-recall", "false");
        MessageExt traceMessage = new MessageExt();
        traceMessage.setBody(traceBody(pubA, pubMulti, pubB, subA, subB, subSuffix, txA, txB, recall)
                .getBytes(StandardCharsets.UTF_8));
        when(adminExt.queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn(new QueryResult(0L, List.of(traceMessage)));

        TraceRecordVO byKey = provider.getMessageTraceByKey("instance-a", "order-A", "orders", null);

        assertThat(byKey.getNodes()).extracting(TraceNodeVO::getDescription)
                .containsExactly(
                        "producer=producer-a, storeHost=127.0.0.1:10911",
                        "producer=producer-a2, storeHost=127.0.0.1:10911",
                        "group=consumer-a, contextCode=0",
                        "group=tx-a, transactionState=COMMIT_MESSAGE");
        assertThat(byKey.getConsumerStatus()).extracting(ConsumerStatusVO::getGroup)
                .containsExactly("consumer-a");

        TraceRecordVO bySuffix = provider.getMessageTraceByKey(
                "instance-a", "order-A-suffix", "orders", null);

        assertThat(bySuffix.getNodes()).extracting(TraceNodeVO::getDescription)
                .containsExactly("group=consumer-prefix, contextCode=0");
        assertThat(bySuffix.getConsumerStatus()).extracting(ConsumerStatusVO::getGroup)
                .containsExactly("consumer-prefix");

        // Message-id filtering stays exact and is not replaced by the key token check.
        TraceRecordVO byMsgB = provider.getMessageTrace("instance-a", "msg-b", "orders");

        assertThat(byMsgB.getNodes()).extracting(TraceNodeVO::getDescription)
                .containsExactly(
                        "producer=producer-b, storeHost=127.0.0.1:10911",
                        "group=consumer-b, contextCode=0",
                        "group=tx-b, transactionState=ROLLBACK_MESSAGE");
        assertThat(byMsgB.getConsumerStatus()).extracting(ConsumerStatusVO::getGroup)
                .containsExactly("consumer-b");

        TraceRecordVO byRecall = provider.getMessageTrace("instance-a", "msg-recall", "orders");

        assertThat(byRecall.getNodes()).extracting(TraceNodeVO::getTitle).containsExactly("recall");
        assertThat(byRecall.getNodes().get(0).getDescription()).contains("producer-recall");
        assertThat(byRecall.getConsumerStatus()).isEmpty();
    }

    @Test
    void getMessageTraceByKeyUsesDefaultTraceTopicWhenNotSpecified() throws Exception {
        when(adminExt.queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn(new QueryResult(0L, List.of()));

        TraceRecordVO record = provider.getMessageTraceByKey("instance-a", "shared-key", null, null);

        assertThat(record.getNodes()).isEmpty();
        verify(adminExt).queryMessage(eq("RMQ_SYS_TRACE_TOPIC"), eq("shared-key"), anyInt(), anyLong(), anyLong());
    }

    @Test
    void getMessageTraceUsesDecodedOffsetToResolveQueryWindow() throws Exception {
        String msgId = "AC1E0A6400002A9F0000000001A3F2B1";
        long storeTimestamp = System.currentTimeMillis() - 2 * 60 * 60 * 1000L;
        MQClientAPIImpl clientApi = mockOffsetLookupClient();
        MessageExt message = new MessageExt();
        message.setMsgId(msgId);
        message.setTopic("TopicA");
        message.setStoreTimestamp(storeTimestamp);
        when(clientApi.viewMessage("172.30.10.100:10911", "TopicA", 27521713L, 3000L))
                .thenReturn(message);
        when(adminExt.queryMessage(
                "RMQ_SYS_TRACE_TOPIC", msgId, 64, storeTimestamp - 5 * 60_000L,
                storeTimestamp + 24 * 60 * 60 * 1000L))
                .thenReturn(new QueryResult(0L, List.of()));

        TraceRecordVO result = provider.getMessageTrace("instance-a", msgId, "TopicA");

        assertThat(result.getNodes()).isEmpty();
        assertThat(result.getConsumerStatus()).isEmpty();
        verify(clientApi).viewMessage("172.30.10.100:10911", "TopicA", 27521713L, 3000L);
        verify(adminExt).queryMessage(
                "RMQ_SYS_TRACE_TOPIC", msgId, 64, storeTimestamp - 5 * 60_000L,
                storeTimestamp + 24 * 60 * 60 * 1000L);
    }

    @Test

    void getMessageTraceDoesNotUseDecodedBrokerOutsideKnownTopology() throws Exception {
        String msgId = MessageDecoder.createMessageId(new InetSocketAddress("10.2.3.4", 10911), 12345L);
        when(adminExt.examineBrokerClusterInfo()).thenReturn(clusterInfoWithBrokerAddresses("172.30.10.100:10911"));
        when(adminExt.queryMessage(anyString(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn(new QueryResult(0L, List.of()));

        provider.getMessageTrace("instance-a", msgId, "TopicA");

        verify(adminExt, never()).viewMessage(anyString(), anyString());
        verify(adminExt, never()).getDefaultMQAdminExtImpl();
        ArgumentCaptor<Long> beginCaptor = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<Long> endCaptor = ArgumentCaptor.forClass(Long.class);
        verify(adminExt).queryMessage(eq("RMQ_SYS_TRACE_TOPIC"), eq(msgId), eq(64),
                beginCaptor.capture(), endCaptor.capture());
        assertThat(endCaptor.getValue() - beginCaptor.getValue()).isBetween(3_660_000L, 3_670_000L);
    }

    @Test
    void queryByTopicReturnsLatestMessagesWhenWindowExceedsLegacyPullLimit() throws Exception {
        MessageQueue queue = new MessageQueue("TopicA", "broker-a", 0);
        long begin = 10_000L;
        long end = 49_999L;
        long maxOffsetExclusive = 40_000L;
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of(queue));
        mockQueueWindow(pullConsumer, queue, begin, end, 0L, 0L, maxOffsetExclusive, maxOffsetExclusive);
        when(pullConsumer.pull(eq(queue), eq("*"), anyLong(), eq(32)))
                .thenAnswer(invocation -> topicPullBatch(invocation.getArgument(2), maxOffsetExclusive, begin));

        List<MessageRecordVO> messages = provider.queryMessages(
                "instance-a", "TopicA", null, null, null, begin, end);

        assertThat(messages).hasSize(200);
        assertThat(messages.get(0).getMsgId()).isEqualTo("msg-39999");
        assertThat(messages.get(199).getMsgId()).isEqualTo("msg-39800");
        verify(pullConsumer).pull(queue, "*", maxOffsetExclusive - TOPIC_TAIL_SCAN_BUDGET, 32);
        verify(pullConsumer, never()).pull(queue, "*", 0L, 32);
    }

    @Test
    void queryByTopicKeepsPullOffsetsInsideTailBudgetWhenWindowIsLargerThanCap() throws Exception {
        MessageQueue queue = new MessageQueue("TopicA", "broker-a", 0);
        long begin = 20_000L;
        long end = 69_999L;
        long maxOffsetExclusive = 50_000L;
        List<Long> pulledOffsets = new ArrayList<>();
        when(pullConsumer.fetchSubscribeMessageQueues("TopicA")).thenReturn(Set.of(queue));
        mockQueueWindow(pullConsumer, queue, begin, end, 0L, 0L, maxOffsetExclusive, maxOffsetExclusive);
        when(pullConsumer.pull(eq(queue), eq("*"), anyLong(), eq(32)))
                .thenAnswer(invocation -> {
                    long offset = invocation.getArgument(2);
                    pulledOffsets.add(offset);
                    return topicPullBatch(offset, maxOffsetExclusive, begin);
                });

        List<MessageRecordVO> messages = provider.queryMessages(
                "instance-a", "TopicA", null, null, null, begin, end);

        assertThat(messages).hasSize(200);
        assertThat(pulledOffsets).isNotEmpty();
        long expectedFirstOffset = maxOffsetExclusive - TOPIC_TAIL_SCAN_BUDGET;
        assertThat(pulledOffsets.get(0)).isEqualTo(expectedFirstOffset);
        assertThat(pulledOffsets).allMatch(offset -> offset >= expectedFirstOffset);
    }

    @Test
    void getQueueOffsetsListsReadQueuesWhenReadCountExceedsWriteCount() throws Exception {
        // Shrinking first lowers writeQueueNums while reads keep draining the tail
        // queues, so queues in [writeQueueNums, readQueueNums) still hold browsable
        // messages and must appear in the browser (fetchSubscribeMessageQueues, used
        // by queryByTopic, enumerates the same read queues).
        when(adminExt.examineTopicRouteInfo("TopicA"))
                .thenReturn(routeWithQueueCounts("broker-a", 2, 4));
        when(adminExt.minOffset(any(MessageQueue.class))).thenAnswer(invocation ->
                invocation.<MessageQueue>getArgument(0).getQueueId() * 10L);
        when(adminExt.maxOffset(any(MessageQueue.class))).thenAnswer(invocation ->
                invocation.<MessageQueue>getArgument(0).getQueueId() * 10L + 5L);

        List<QueueOffsetVO> offsets = provider.getQueueOffsets("instance-a", "TopicA");

        assertThat(offsets).extracting(QueueOffsetVO::getBrokerName)
                .containsOnly("broker-a");
        assertThat(offsets).extracting(QueueOffsetVO::getQueueId)
                .containsExactly(0, 1, 2, 3);
        assertThat(offsets).extracting(QueueOffsetVO::getMinOffset)
                .containsExactly(0L, 10L, 20L, 30L);
        assertThat(offsets).extracting(QueueOffsetVO::getMaxOffset)
                .containsExactly(5L, 15L, 25L, 35L);
    }

    @Test
    void getQueueOffsetsSkipsWriteOnlyQueuesWhenWriteCountExceedsReadCount() throws Exception {
        // The broker's PullMessageProcessor rejects queueId >= readQueueNums with
        // SYSTEM_ERROR, so write-only queues cannot be browsed and must not be listed.
        when(adminExt.examineTopicRouteInfo("TopicA"))
                .thenReturn(routeWithQueueCounts("broker-a", 4, 2));

        List<QueueOffsetVO> offsets = provider.getQueueOffsets("instance-a", "TopicA");

        assertThat(offsets).extracting(QueueOffsetVO::getQueueId)
                .containsExactly(0, 1);
    }

    @Test
    void getQueueOffsetsReturnsEmptyListWhenTopicNotExistTest() throws Exception {
        when(adminExt.examineTopicRouteInfo("TopicA"))
                .thenThrow(new MQClientException(ResponseCode.TOPIC_NOT_EXIST,
                        "No topic route info in name server for the topic: TopicA"));

        assertThat(provider.getQueueOffsets("instance-a", "TopicA")).isEmpty();
    }

    private MQClientAPIImpl mockOffsetLookupClient() {
        DefaultMQAdminExtImpl adminExtImpl = mock(DefaultMQAdminExtImpl.class);
        MQClientInstance clientInstance = mock(MQClientInstance.class);
        MQClientAPIImpl clientApi = mock(MQClientAPIImpl.class);
        when(adminExt.getDefaultMQAdminExtImpl()).thenReturn(adminExtImpl);
        when(adminExtImpl.getMqClientInstance()).thenReturn(clientInstance);
        when(clientInstance.getMQClientAPIImpl()).thenReturn(clientApi);
        return clientApi;
    }


    private static TopicRouteData routeWithQueueCounts(
            String brokerName, int writeQueueNums, int readQueueNums) {
        QueueData queueData = new QueueData();
        queueData.setBrokerName(brokerName);
        queueData.setWriteQueueNums(writeQueueNums);
        queueData.setReadQueueNums(readQueueNums);
        TopicRouteData route = new TopicRouteData();
        route.setQueueDatas(List.of(queueData));
        return route;
    }

    private static ClusterInfo clusterInfoWithBrokerAddresses(String... brokerAddresses) {
        ClusterInfo clusterInfo = new ClusterInfo();
        Map<String, BrokerData> brokerAddrTable = new HashMap<>();
        for (int index = 0; index < brokerAddresses.length; index++) {
            BrokerData brokerData = new BrokerData();
            brokerData.setBrokerName("broker-" + index);
            brokerData.setCluster("cluster-a");
            HashMap<Long, String> brokerAddrs = new HashMap<>();
            brokerAddrs.put(0L, brokerAddresses[index]);
            brokerData.setBrokerAddrs(brokerAddrs);
            brokerAddrTable.put(brokerData.getBrokerName(), brokerData);
        }
        clusterInfo.setBrokerAddrTable(brokerAddrTable);
        return clusterInfo;
    }

    private static void mockQueueWindow(DefaultMQPullConsumer consumer, MessageQueue queue, long begin, long end,
                                        long minOffset, long startOffset, long endOffsetExclusive,
                                        long maxOffsetExclusive) throws Exception {
        when(consumer.minOffset(queue)).thenReturn(minOffset);
        when(consumer.maxOffset(queue)).thenReturn(maxOffsetExclusive);
        when(consumer.searchOffset(queue, begin)).thenReturn(startOffset);
        when(consumer.searchOffset(queue, end + 1)).thenReturn(endOffsetExclusive);
    }

    private static String traceContext(String... fields) {
        return String.join(String.valueOf(TraceConstants.CONTENT_SPLITOR), fields);
    }

    private static String traceBody(String... contexts) {
        return String.join(String.valueOf(TraceConstants.FIELD_SPLITOR), contexts)
                + TraceConstants.FIELD_SPLITOR;
    }

    private static MessageExt topicMessage(String msgId, long storeTimestamp) {
        MessageExt message = new MessageExt();
        message.setMsgId(msgId);
        message.setTopic("TopicA");
        message.setStoreTimestamp(storeTimestamp);
        message.setBody(("body-" + msgId).getBytes(StandardCharsets.UTF_8));
        return message;
    }

    private static PullResult topicPullBatch(long offset, long endOffsetExclusive, long storeTimeBase) {
        long batchEnd = Math.min(offset + 32, endOffsetExclusive);
        List<MessageExt> messages = LongStream.range(offset, batchEnd)
                .mapToObj(index -> topicMessage("msg-" + index, storeTimeBase + index))
                .toList();
        return new PullResult(PullStatus.FOUND, batchEnd, 0L, endOffsetExclusive, messages);
    }
}

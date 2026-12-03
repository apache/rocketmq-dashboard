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

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.rocketmq.studio.common.domain.PageResult;
import org.apache.rocketmq.studio.common.domain.enums.TopicType;
import org.apache.rocketmq.studio.instance.topic.TopicProperties;
import org.apache.rocketmq.studio.provider.InstanceProviderRegistry;
import org.apache.rocketmq.studio.provider.InstanceProvider;
import org.apache.rocketmq.studio.cluster.metrics.collectors.ApacheRocketMqBusinessMetricsCollector;
import org.apache.rocketmq.studio.instance.InstanceVO;
import org.apache.rocketmq.studio.ops.alert.AlertRuleVO;
import org.apache.rocketmq.studio.ops.alert.AlertRuleEvaluator;
import org.apache.rocketmq.studio.cluster.metrics.MetricAvailability;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.rocketmq.studio.cluster.broker.MqAdminExtFactory;
import org.apache.rocketmq.common.message.MessageQueue;
import org.apache.rocketmq.remoting.protocol.admin.ConsumeStats;
import org.apache.rocketmq.remoting.protocol.admin.OffsetWrapper;
import org.apache.rocketmq.remoting.protocol.body.GroupList;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.remoting.protocol.ResponseCode;
import org.apache.rocketmq.remoting.protocol.route.BrokerData;
import org.apache.rocketmq.remoting.protocol.route.QueueData;
import org.apache.rocketmq.remoting.protocol.route.TopicRouteData;
import org.apache.rocketmq.studio.common.domain.enums.TopicPerm;
import org.apache.rocketmq.studio.common.domain.enums.ConsumeType;
import org.apache.rocketmq.studio.common.domain.enums.SubscriptionMode;
import org.apache.rocketmq.studio.common.exception.BusinessException;
import org.apache.rocketmq.tools.admin.DefaultMQAdminExt;
import org.apache.rocketmq.tools.admin.MQAdminExt;
import org.apache.rocketmq.studio.cluster.broker.RuntimeAdminClientResolver;
import org.apache.rocketmq.studio.instance.group.QueueProgressVO;
import org.apache.rocketmq.studio.instance.group.SubscriptionEntryVO;
import org.apache.rocketmq.studio.instance.topic.BrokerRouteVO;
import org.apache.rocketmq.studio.instance.topic.TopicConsumerVO;
import org.apache.rocketmq.studio.instance.topic.TopicConsumerPageVO;
import org.apache.rocketmq.studio.instance.group.ConsumerGroupVO;
import org.apache.rocketmq.studio.persistence.entity.RmqGroup;
import org.apache.rocketmq.studio.persistence.entity.RmqTopic;
import org.apache.rocketmq.studio.persistence.mapper.RmqGroupMapper;
import org.apache.rocketmq.studio.persistence.mapper.RmqTopicMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.ArgumentCaptor;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RocketMQMetadataProviderTest {

    @Mock
    private RmqTopicMapper topicMapper;

    @Mock
    private RmqGroupMapper groupMapper;

    @Mock
    private RuntimeAdminClientResolver runtimeAdminClientResolver;

    /**
     * Builds a provider without a configured NameServer, mirroring the former absent admin bean:
     * DB-backed listings work while live enrichment is skipped.
     */
    private RocketMQMetadataProvider newProvider() {
        return new RocketMQMetadataProvider(mock(MqAdminExtFactory.class), new RocketMQProperties(),
                topicMapper, groupMapper, runtimeAdminClientResolver, new TopicProperties());
    }

    @Test
    void listTopicsPageEscapesLikeMetacharactersInSystemTopicPrefixes() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), RmqTopic.class);
        when(topicMapper.selectPage(any(), any())).thenReturn(new Page<>(1, 20));
        RocketMQMetadataProvider provider = newProvider();

        provider.listTopicsPage("instance-a", null, null, null, 1, 20);

        ArgumentCaptor<LambdaQueryWrapper<RmqTopic>> captor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(topicMapper).selectPage(any(), captor.capture());
        LambdaQueryWrapper<RmqTopic> query = captor.getValue();
        assertThat(query.getSqlSegment()).contains("NOT LIKE");
        assertThat(query.getParamNameValuePairs().values())
                .contains("rmq\\_sys\\_%", "\\%RETRY\\%%", "\\%DLQ\\%%");
    }

    @Test
    void configuredTopicAndGroupQueriesRetainPhysicalClusterAndEmptyInstancePredicates() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), RmqTopic.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), RmqGroup.class);
        when(runtimeAdminClientResolver.configuredClusterName("DefaultCluster")).thenReturn("DefaultCluster");
        when(topicMapper.selectList(any())).thenReturn(List.of());
        when(groupMapper.selectList(any())).thenReturn(List.of());
        RocketMQMetadataProvider provider = newProvider();
        provider.listTopics("DefaultCluster", null, null, null);
        provider.listConsumerGroups("DefaultCluster", null, null);
        ArgumentCaptor<LambdaQueryWrapper<RmqTopic>> topics = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        ArgumentCaptor<LambdaQueryWrapper<RmqGroup>> groups = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(topicMapper).selectList(topics.capture());
        verify(groupMapper).selectList(groups.capture());
        for (LambdaQueryWrapper<?> query : List.of(topics.getValue(), groups.getValue())) {
            assertThat(query.getSqlSegment()).contains("instance_id =", "cluster_id =");
            assertThat(query.getParamNameValuePairs().values()).contains("", "DefaultCluster");
        }
    }

    @Test
    void listTopicsFallsBackToNormalForMixedTypeWhenTheFeatureIsDisabled() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), RmqTopic.class);
        RmqTopic entity = new RmqTopic();
        entity.setName("mixed-topic");
        entity.setClusterId("cluster-1");
        entity.setTopicType("MIXED");
        when(topicMapper.selectList(any())).thenReturn(List.of(entity));

        var topics = newProvider().listTopics("cluster-1", null, null, null);

        assertThat(topics).hasSize(1);
        assertThat(topics.get(0).getType()).isEqualTo(TopicType.NORMAL);
    }

    @Test
    void listTopicsKeepsMixedTypeWhenTheFeatureIsEnabled() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), RmqTopic.class);
        RmqTopic entity = new RmqTopic();
        entity.setName("mixed-topic");
        entity.setClusterId("cluster-1");
        entity.setTopicType("MIXED");
        when(topicMapper.selectList(any())).thenReturn(List.of(entity));

        TopicProperties topicProperties = new TopicProperties();
        topicProperties.setMixedTypeEnabled(true);
        RocketMQMetadataProvider provider = new RocketMQMetadataProvider(
                mock(MqAdminExtFactory.class), new RocketMQProperties(), topicMapper, groupMapper,
                runtimeAdminClientResolver, topicProperties);

        var topics = provider.listTopics("cluster-1", null, null, null);

        assertThat(topics).hasSize(1);
        assertThat(topics.get(0).getType()).isEqualTo(TopicType.MIXED);
    }

    @Test
    void normalTypeFilterAlsoMatchesStoredMixedRowsWhileTheFeatureIsDisabled() {
        RocketMQMetadataProvider provider = newProvider();

        assertThat(provider.resolveTopicTypeFilter("NORMAL")).containsExactly("NORMAL", "MIXED");
        assertThat(provider.resolveTopicTypeFilter("FIFO")).containsExactly("FIFO");
        assertThat(provider.resolveTopicTypeFilter(null)).isEmpty();
        assertThat(provider.resolveTopicTypeFilter(" ")).isEmpty();
    }

    @Test
    void typeFilterStaysNarrowWhenTheFeatureIsEnabled() {
        TopicProperties topicProperties = new TopicProperties();
        topicProperties.setMixedTypeEnabled(true);
        RocketMQMetadataProvider provider = new RocketMQMetadataProvider(
                mock(MqAdminExtFactory.class), new RocketMQProperties(), topicMapper, groupMapper,
                runtimeAdminClientResolver, topicProperties);

        assertThat(provider.resolveTopicTypeFilter("NORMAL")).containsExactly("NORMAL");
        assertThat(provider.resolveTopicTypeFilter("MIXED")).containsExactly("MIXED");
    }

    @Test
    void listConsumerGroupsReadsConsumeTypeColumn() {
        RmqGroup entity = new RmqGroup();
        entity.setName("group-broadcast");
        entity.setClusterId("cluster-1");
        entity.setConsumeType("BROADCASTING");
        entity.setMessageModel("Push");
        when(groupMapper.selectList(any())).thenReturn(List.of(entity));

        RocketMQMetadataProvider provider = newProvider();

        List<ConsumerGroupVO> groups = provider.listConsumerGroups("cluster-1", null);

        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).getConsumeType()).isEqualTo(ConsumeType.BROADCASTING);
        assertThat(groups.get(0).getSubscriptionMode()).isEqualTo(SubscriptionMode.Push);
    }

    @Test
    void listConsumerGroupsReadsPopSubscriptionMode() {
        RmqGroup entity = new RmqGroup();
        entity.setName("group-pop");
        entity.setClusterId("cluster-1");
        entity.setConsumeType("CLUSTERING");
        entity.setMessageModel("Pop");
        when(groupMapper.selectList(any())).thenReturn(List.of(entity));

        RocketMQMetadataProvider provider = newProvider();

        List<ConsumerGroupVO> groups = provider.listConsumerGroups("cluster-1", null);

        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).getSubscriptionMode()).isEqualTo(SubscriptionMode.Pop);
    }

    @Test
    void listConsumerGroupsFallsBackToClusteringWhenConsumeTypeIsBlank() {
        RmqGroup entity = new RmqGroup();
        entity.setName("group-legacy");
        entity.setClusterId("cluster-1");
        entity.setConsumeType(null);
        entity.setMessageModel("Push");
        when(groupMapper.selectList(any())).thenReturn(List.of(entity));

        RocketMQMetadataProvider provider = newProvider();

        List<ConsumerGroupVO> groups = provider.listConsumerGroups("cluster-1", null);

        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).getConsumeType()).isEqualTo(ConsumeType.CLUSTERING);
    }

    @Test
    void listConsumerGroupsShouldNotFetchLiveAdminInfoForEachGroup() {
        RmqGroup first = new RmqGroup();
        first.setName("group-a");
        first.setClusterId("cluster-1");
        first.setConsumeType("CLUSTERING");
        first.setMaxRetry(16);
        RmqGroup second = new RmqGroup();
        second.setName("group-b");
        second.setClusterId("cluster-1");
        second.setConsumeType("BROADCASTING");
        second.setMaxRetry(3);
        when(groupMapper.selectList(any())).thenReturn(List.of(first, second));

        RocketMQMetadataProvider provider = newProvider();

        List<ConsumerGroupVO> groups = provider.listConsumerGroups("cluster-1", null);

        assertThat(groups).extracting(ConsumerGroupVO::getName).containsExactly("group-a", "group-b");
        assertThat(groups).extracting(ConsumerGroupVO::getOnlineInstances).containsExactly(0, 0);
        assertThat(groups).extracting(ConsumerGroupVO::getTotalLag).containsExactly(0L, 0L);
        verify(groupMapper).selectList(any());
        verifyNoInteractions(runtimeAdminClientResolver);
    }

    @Test
    void listTopicsShouldScopeDatabaseQueryToSelectedInstance() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), RmqTopic.class);
        when(topicMapper.selectList(any())).thenReturn(List.of());
        RocketMQMetadataProvider provider = newProvider();

        assertThat(provider.listTopics("instance-a", "cluster-1", "NORMAL", "orders")).isEmpty();

        org.mockito.ArgumentCaptor<LambdaQueryWrapper<org.apache.rocketmq.studio.persistence.entity.RmqTopic>> captor =
                org.mockito.ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(topicMapper).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("instance_id", "cluster_id");
    }

    @Test
    void listConsumerGroupsShouldScopeDatabaseQueryToSelectedInstance() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), RmqGroup.class);
        when(groupMapper.selectList(any())).thenReturn(List.of());
        RocketMQMetadataProvider provider = newProvider();

        assertThat(provider.listConsumerGroups("instance-a", "cluster-1", "orders")).isEmpty();

        org.mockito.ArgumentCaptor<LambdaQueryWrapper<RmqGroup>> captor =
                org.mockito.ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(groupMapper, times(1)).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("instance_id", "cluster_id");
    }

    @Test
    void listConsumerGroupsPageShouldUseDatabasePaginationAndStableOrdering() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), RmqGroup.class);
        RmqGroup entity = new RmqGroup();
        entity.setId(21L);
        entity.setName("group-b");
        entity.setInstanceId("instance-a");
        entity.setClusterId("cluster-1");
        entity.setConsumeType("CLUSTERING");
        entity.setMessageModel("Pop");
        entity.setMaxRetry(5);
        Page<RmqGroup> databasePage = new Page<>(2, 1, 21);
        databasePage.setRecords(List.of(entity));
        when(groupMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(databasePage);
        RocketMQMetadataProvider provider = newProvider();

        PageResult<ConsumerGroupVO> result = provider.listConsumerGroupsPage(
                "instance-a", "cluster-1", "group", 2, 1);

        assertThat(result.getItems()).hasSize(1);
        assertThat(result.getItems().get(0).getName()).isEqualTo("group-b");
        assertThat(result.getItems().get(0).getSubscriptionMode()).isEqualTo(SubscriptionMode.Pop);
        assertThat(result.getTotal()).isEqualTo(21);
        assertThat(result.getPage()).isEqualTo(2);
        assertThat(result.getSize()).isEqualTo(1);

        org.mockito.ArgumentCaptor<LambdaQueryWrapper<RmqGroup>> captor =
                org.mockito.ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(groupMapper).selectPage(any(Page.class), captor.capture());
        assertThat(captor.getValue().getSqlSegment())
                .contains("instance_id", "cluster_id", "ORDER BY name ASC,id ASC");
        verify(groupMapper, never()).selectList(any());
        verify(runtimeAdminClientResolver, times(2)).execute(eq("instance-a"), any());
    }

    @Test
    void listConsumerGroupsPageShouldFilterTheSubscriptionModeTheWayItIsDisplayedTest() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), RmqGroup.class);
        when(groupMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                .thenReturn(new Page<>(1, 20, 0));
        RocketMQMetadataProvider provider = newProvider();

        provider.listConsumerGroupsPage("instance-a", null, null, "Pop", 1, 20);
        provider.listConsumerGroupsPage("instance-a", null, null, "Push", 1, 20);

        org.mockito.ArgumentCaptor<LambdaQueryWrapper<RmqGroup>> captor =
                org.mockito.ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(groupMapper, times(2)).selectPage(any(Page.class), captor.capture());
        // Pop is a stored value, so it stays an equality. Push is what the read path shows for
        // every row that is not Pop — a null, a blank, or a legacy "CLUSTERING" — so its filter
        // has to match that set; message_model = 'Push' would hide those rows while the list
        // still labels them Push.
        assertThat(captor.getAllValues().get(0).getSqlSegment()).contains("message_model =");
        assertThat(captor.getAllValues().get(1).getSqlSegment())
                .contains("message_model IS NULL", "message_model <>");
    }

    @Test
    void topicListAndPageShouldSearchLiteralNameCharactersTest() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), RmqTopic.class);
        when(topicMapper.selectList(any())).thenReturn(List.of());
        Page<RmqTopic> databasePage = new Page<>(1, 20, 0);
        databasePage.setRecords(List.of());
        when(topicMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(databasePage);
        RocketMQMetadataProvider provider = newProvider();

        assertThat(provider.listTopics(null, null, null, "orders_%\\west")).isEmpty();
        assertThat(provider.listTopicsPage(null, null, null, "orders_%\\west", 1, 20).getItems())
                .isEmpty();

        ArgumentCaptor<LambdaQueryWrapper<RmqTopic>> listQuery = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        ArgumentCaptor<LambdaQueryWrapper<RmqTopic>> pageQuery = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(topicMapper).selectList(listQuery.capture());
        verify(topicMapper).selectPage(any(Page.class), pageQuery.capture());
        for (LambdaQueryWrapper<RmqTopic> query : List.of(listQuery.getValue(), pageQuery.getValue())) {
            assertThat(query.getSqlSegment()).contains("name LIKE");
            assertThat(query.getParamNameValuePairs().values()).contains("%orders\\_\\%\\\\west%");
        }
    }

    @Test
    void groupListAndPageShouldSearchLiteralNameCharactersTest() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), RmqGroup.class);
        when(groupMapper.selectList(any())).thenReturn(List.of());
        Page<RmqGroup> databasePage = new Page<>(1, 20, 0);
        databasePage.setRecords(List.of());
        when(groupMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(databasePage);
        RocketMQMetadataProvider provider = newProvider();

        assertThat(provider.listConsumerGroups(null, null, "orders_%\\west")).isEmpty();
        assertThat(provider.listConsumerGroupsPage(null, null, "orders_%\\west", 1, 20).getItems())
                .isEmpty();

        ArgumentCaptor<LambdaQueryWrapper<RmqGroup>> listQuery = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        ArgumentCaptor<LambdaQueryWrapper<RmqGroup>> pageQuery = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(groupMapper).selectList(listQuery.capture());
        verify(groupMapper).selectPage(any(Page.class), pageQuery.capture());
        for (LambdaQueryWrapper<RmqGroup> query : List.of(listQuery.getValue(), pageQuery.getValue())) {
            assertThat(query.getSqlSegment()).contains("name LIKE");
            assertThat(query.getParamNameValuePairs().values()).contains("%orders\\_\\%\\\\west%");
        }
    }

    @Test
    void getTopicRoutesShouldUseSelectedInstanceRuntimeClient() {
        List<BrokerRouteVO> routes = List.of(BrokerRouteVO.builder().brokerName("broker-a").build());
        when(runtimeAdminClientResolver.execute(eq("instance-a"), any())).thenReturn(routes);
        RocketMQMetadataProvider provider = newProvider();

        assertThat(provider.getTopicRoutes("instance-a", "orders")).containsExactlyElementsOf(routes);
        verify(runtimeAdminClientResolver).execute(eq("instance-a"), any());
    }

    @ParameterizedTest
    @CsvSource({
        "0, RW",
        "2, WO",
        "3, WO",
        "4, RO",
        "5, RO",
        "6, RW",
        "7, RW"
    })
    void getTopicRoutesShouldInterpretPermissionBits(int permission, TopicPerm expected) throws Exception {
        DefaultMQAdminExt admin = mock(DefaultMQAdminExt.class);
        QueueData queueData = new QueueData();
        queueData.setBrokerName("broker-a");
        queueData.setReadQueueNums(4);
        queueData.setWriteQueueNums(2);
        queueData.setPerm(permission);
        BrokerData brokerData = new BrokerData();
        brokerData.setBrokerName("broker-a");
        brokerData.setBrokerAddrs(new HashMap<>(Map.of(0L, "10.0.0.1:10911")));
        TopicRouteData routeData = new TopicRouteData();
        routeData.setQueueDatas(List.of(queueData));
        routeData.setBrokerDatas(List.of(brokerData));
        when(admin.examineTopicRouteInfo("TopicA")).thenReturn(routeData);

        List<BrokerRouteVO> routes = newLiveProvider(admin).getTopicRoutes(null, "TopicA");

        assertThat(routes).singleElement().satisfies(route -> {
            assertThat(route.getBrokerName()).isEqualTo("broker-a");
            assertThat(route.getBrokerAddr()).isEqualTo("10.0.0.1:10911");
            assertThat(route.getReadQueues()).isEqualTo(4);
            assertThat(route.getWriteQueues()).isEqualTo(2);
            assertThat(route.getPerm()).isEqualTo(expected);
        });
    }

    @Test
    void getTopicRoutesShouldOrderRoutesByBrokerNameTest() throws Exception {
        DefaultMQAdminExt admin = mock(DefaultMQAdminExt.class);
        QueueData brokerZ = new QueueData();
        brokerZ.setBrokerName("broker-z");
        brokerZ.setPerm(6);
        QueueData brokerA = new QueueData();
        brokerA.setBrokerName("broker-a");
        brokerA.setPerm(6);
        TopicRouteData routeData = new TopicRouteData();
        // The route listing must order by broker name the way the queue stats view on the
        // same screen does.
        routeData.setQueueDatas(List.of(brokerZ, brokerA));
        when(admin.examineTopicRouteInfo("TopicA")).thenReturn(routeData);

        List<BrokerRouteVO> routes = newLiveProvider(admin).getTopicRoutes(null, "TopicA");

        assertThat(routes).extracting(BrokerRouteVO::getBrokerName)
                .containsExactly("broker-a", "broker-z");
    }

    @Test
    void getTopicRoutesShouldExposeBrokerTopologyDetails() throws Exception {
        DefaultMQAdminExt admin = mock(DefaultMQAdminExt.class);
        QueueData queueData = new QueueData();
        queueData.setBrokerName("broker-a");
        queueData.setReadQueueNums(4);
        queueData.setWriteQueueNums(6);
        queueData.setPerm(6);
        queueData.setTopicSysFlag(1);

        HashMap<Long, String> brokerAddrs = new LinkedHashMap<>();
        brokerAddrs.put(1L, "10.0.0.2:10911");
        brokerAddrs.put(0L, "10.0.0.1:10911");
        brokerAddrs.put(2L, "10.0.0.3:10911");
        BrokerData brokerData = new BrokerData();
        brokerData.setBrokerName("broker-a");
        brokerData.setBrokerAddrs(brokerAddrs);

        TopicRouteData routeData = new TopicRouteData();
        routeData.setQueueDatas(List.of(queueData));
        routeData.setBrokerDatas(List.of(brokerData));
        when(admin.examineTopicRouteInfo("TopicA")).thenReturn(routeData);

        List<BrokerRouteVO> routes = newLiveProvider(admin).getTopicRoutes(null, "TopicA");

        assertThat(routes).singleElement().satisfies(route -> {
            assertThat(route.getBrokerAddr()).isEqualTo("10.0.0.1:10911");
            assertThat(route.getMasterAddr()).isEqualTo("10.0.0.1:10911");
            assertThat(route.getBrokerAddrs()).containsExactly(
                    Map.entry(0L, "10.0.0.1:10911"),
                    Map.entry(1L, "10.0.0.2:10911"),
                    Map.entry(2L, "10.0.0.3:10911"));
            assertThat(route.getBrokerIds()).containsExactly(0L, 1L, 2L);
            assertThat(route.getReplicaCount()).isEqualTo(2);
            assertThat(route.getPermCode()).isEqualTo(6);
            assertThat(route.isReadable()).isTrue();
            assertThat(route.isWritable()).isTrue();
            assertThat(route.getTopicSysFlag()).isEqualTo(1);
        });
    }

    @Test
    void getTopicConsumersShouldUseSelectedInstanceRuntimeClient() {
        TopicConsumerPageVO consumers = TopicConsumerPageVO.builder()
                .items(List.of(TopicConsumerVO.builder().group("cg-orders").build()))
                .total(1).page(1).pageSize(Integer.MAX_VALUE).build();
        when(runtimeAdminClientResolver.execute(eq("instance-a"), any())).thenReturn(consumers);
        RocketMQMetadataProvider provider = newProvider();

        assertThat(provider.getTopicConsumers("instance-a", "orders"))
                .extracting(TopicConsumerVO::getGroup).containsExactly("cg-orders");
        verify(runtimeAdminClientResolver).execute(eq("instance-a"), any());
    }

    @Test
    void getTopicConsumersPageShouldOnlyFetchDiagnosticsForTheRequestedGroups() throws Exception {
        DefaultMQAdminExt admin = mock(DefaultMQAdminExt.class);
        GroupList groups = new GroupList();
        groups.setGroupList(new HashSet<>(List.of("group-a", "group-b", "group-c")));
        when(admin.queryTopicConsumeByWho("TopicA")).thenReturn(groups);

        TopicConsumerPageVO result = newLiveProvider(admin).getTopicConsumersPage(null, "TopicA", 2, 2);

        assertThat(result.getTotal()).isEqualTo(3);
        assertThat(result.getItems()).extracting(TopicConsumerVO::getGroup).containsExactly("group-c");
        verify(admin).examineConsumeStats("group-c", "TopicA");
        verify(admin).examineConsumerConnectionInfo("group-c");
        verify(admin, never()).examineConsumeStats("group-a", "TopicA");
        verify(admin, never()).examineConsumeStats("group-b", "TopicA");
    }

    @Test
    void getTopicConsumersPageShouldReturnEmptyPageForLargePageNumberTest() throws Exception {
        DefaultMQAdminExt admin = mock(DefaultMQAdminExt.class);
        GroupList groups = new GroupList();
        groups.setGroupList(new HashSet<>(List.of("group-a", "group-b")));
        when(admin.queryTopicConsumeByWho("TopicA")).thenReturn(groups);

        TopicConsumerPageVO result = newLiveProvider(admin)
                .getTopicConsumersPage(null, "TopicA", Integer.MAX_VALUE, 100);

        assertThat(result.getItems()).isEmpty();
        assertThat(result.getTotal()).isEqualTo(2);
        assertThat(result.getPage()).isEqualTo(Integer.MAX_VALUE);
        assertThat(result.getPageSize()).isEqualTo(100);
        verify(admin, never()).examineConsumeStats(anyString(), eq("TopicA"));
    }

    @Test
    void metadataProviderDefaultPageShouldReturnEmptyPageForLargePageNumberTest() {
        MetadataProvider provider = mock(MetadataProvider.class);
        when(provider.getTopicConsumers("instance-a", "orders")).thenReturn(List.of(
                TopicConsumerVO.builder().group("group-a").build(),
                TopicConsumerVO.builder().group("group-b").build()));
        when(provider.getTopicConsumersPage("instance-a", "orders", Integer.MAX_VALUE, 100))
                .thenCallRealMethod();

        TopicConsumerPageVO result = provider.getTopicConsumersPage(
                "instance-a", "orders", Integer.MAX_VALUE, 100);

        assertThat(result.getItems()).isEmpty();
        assertThat(result.getTotal()).isEqualTo(2);
        assertThat(result.getPage()).isEqualTo(Integer.MAX_VALUE);
        assertThat(result.getPageSize()).isEqualTo(100);
    }

    @Test
    void groupRuntimeDiagnosticsShouldUseSelectedInstanceRuntimeClient() {
        List<QueueProgressVO> progress = List.of(QueueProgressVO.builder().broker("broker-a").build());
        List<SubscriptionEntryVO> subscriptions = List.of(SubscriptionEntryVO.builder().topic("orders").build());
        when(runtimeAdminClientResolver.execute(eq("instance-a"), any()))
                .thenReturn(progress, subscriptions);
        RocketMQMetadataProvider provider = newProvider();

        assertThat(provider.getGroupProgress("instance-a", "cg-orders")).containsExactlyElementsOf(progress);
        assertThat(provider.getGroupSubscriptions("instance-a", "cg-orders"))
                .containsExactlyElementsOf(subscriptions);
        verify(runtimeAdminClientResolver, org.mockito.Mockito.times(2)).execute(eq("instance-a"), any());
    }

    @Test
    void getTopicRoutesSurfacesAdminFailure() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        when(admin.examineTopicRouteInfo("TopicA")).thenThrow(new IllegalStateException("broker unavailable"));

        assertThatThrownBy(() -> newLiveProvider(admin).getTopicRoutes(null, "TopicA"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Failed to get routes for topic TopicA: broker unavailable")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(502));
    }

    @Test
    void getTopicRoutesShouldReturnEmptyListWhenTopicHasNoBrokerRoute() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        // Exception shape captured against a live RocketMQ 5.5.0 name server:
        // MQClientException(responseCode=17, errorMessage="No topic route info in name
        // server for the topic: <topic>").
        when(admin.examineTopicRouteInfo("TopicA")).thenThrow(new MQClientException(
                ResponseCode.TOPIC_NOT_EXIST,
                "No topic route info in name server for the topic: TopicA"));

        assertThat(newLiveProvider(admin).getTopicRoutes(null, "TopicA")).isEmpty();
    }

    @Test
    void getTopicRoutesGradesByResponseCodeOnly() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        // A failure carrying route-absent-looking text but a different response code is
        // a real error and must surface, proving grading no longer keys on the message.
        when(admin.examineTopicRouteInfo("TopicA")).thenThrow(new MQClientException(
                ResponseCode.SYSTEM_ERROR,
                "No topic route info in name server for the topic: TopicA"));

        assertThatThrownBy(() -> newLiveProvider(admin).getTopicRoutes(null, "TopicA"))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(502));
    }

    @Test
    void getTopicConsumersShouldReturnEmptyPageWhenTopicHasNoBrokerRoute() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        when(admin.queryTopicConsumeByWho("TopicA")).thenThrow(new MQClientException(
                ResponseCode.TOPIC_NOT_EXIST,
                "No topic route info in name server for the topic: TopicA"));

        TopicConsumerPageVO page = newLiveProvider(admin).getTopicConsumersPage(null, "TopicA", 1, 20);

        assertThat(page.getItems()).isEmpty();
        assertThat(page.getTotal()).isZero();
        assertThat(page.getPage()).isEqualTo(1);
        assertThat(page.getPageSize()).isEqualTo(20);
    }

    @Test
    void getTopicConsumersGradesByResponseCodeOnly() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        when(admin.queryTopicConsumeByWho("TopicA")).thenThrow(new MQClientException(
                ResponseCode.SYSTEM_ERROR,
                "No topic route info in name server for the topic: TopicA"));

        assertThatThrownBy(() -> newLiveProvider(admin).getTopicConsumersPage(null, "TopicA", 1, 20))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(502));
    }

    @Test
    void getTopicConsumersSurfacesAdminFailure() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        when(admin.queryTopicConsumeByWho("TopicA")).thenThrow(new IllegalStateException("broker unavailable"));

        assertThatThrownBy(() -> newLiveProvider(admin).getTopicConsumers(null, "TopicA"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Failed to get consumers for topic TopicA: broker unavailable")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(502));
    }

    @Test
    void getTopicConsumersMarksMetricsUnavailableWhenGroupStatsCannotBeRead() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        GroupList groupList = new GroupList();
        groupList.setGroupList(new HashSet<>(List.of("cg-orders")));
        when(admin.queryTopicConsumeByWho("TopicA")).thenReturn(groupList);
        when(admin.examineConsumeStats("cg-orders", "TopicA"))
                .thenThrow(new IllegalStateException("broker unavailable"));

        List<TopicConsumerVO> consumers = newLiveProvider(admin).getTopicConsumers(null, "TopicA");

        assertThat(consumers).singleElement().satisfies(consumer -> {
            assertThat(consumer.getGroup()).isEqualTo("cg-orders");
            assertThat(consumer.isMetricsAvailable()).isFalse();
        });
    }

    @Test
    void getTopicConsumersKeepsUnknownWhenAnyQueueLagIsUnknown() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        mockTopicConsumeStats(admin, offset(20, 10), offset(0, 1));

        List<TopicConsumerVO> consumers = newLiveProvider(admin).getTopicConsumers(null, "TopicA");

        assertThat(consumers).singleElement().satisfies(consumer -> {
            assertThat(consumer.getDiffTotal()).isEqualTo(ConsumerLagResolver.UNKNOWN);
            // The sentinel must not be published as a real backlog of -1.
            assertThat(consumer.isMetricsAvailable()).isFalse();
        });
    }

    @Test
    void getTopicConsumersStillSumsKnownQueueLags() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        mockTopicConsumeStats(admin, offset(20, 10), offset(7, 4));

        List<TopicConsumerVO> consumers = newLiveProvider(admin).getTopicConsumers(null, "TopicA");

        assertThat(consumers).singleElement()
                .extracting(TopicConsumerVO::getDiffTotal)
                .isEqualTo(13L);
    }

    @Test
    void getGroupProgressSurfacesAdminFailure() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        when(admin.examineConsumeStats("group-a")).thenThrow(new IllegalStateException("broker unavailable"));

        assertThatThrownBy(() -> newLiveProvider(admin).getGroupProgress(null, "group-a"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Failed to get progress for group group-a: broker unavailable")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(502));
    }

    @Test
    void getGroupProgressOrdersQueuesWithinEachBrokerByTopicAndQueueId() throws Exception {
        DefaultMQAdminExt admin = mock(DefaultMQAdminExt.class);
        ConsumeStats stats = new ConsumeStats();
        Map<MessageQueue, OffsetWrapper> offsets = new LinkedHashMap<>();
        offsets.put(new MessageQueue("TopicB", "broker-a", 0), offset(20, 10));
        offsets.put(new MessageQueue("TopicA", "broker-a", 1), offset(20, 10));
        offsets.put(new MessageQueue("TopicA", "broker-a", 0), offset(20, 10));
        stats.setOffsetTable(offsets);
        when(admin.examineConsumeStats("group-a")).thenReturn(stats);

        List<QueueProgressVO> progress = newLiveProvider(admin).getGroupProgress(null, "group-a");

        assertThat(progress).extracting(QueueProgressVO::getTopic)
                .containsExactly("TopicA", "TopicA", "TopicB");
        assertThat(progress).extracting(QueueProgressVO::getQueueId)
                .containsExactly(0, 1, 0);
    }

    @Test
    void getGroupProgressShouldReturnEmptyWhenConsumerNotOnlineTest() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        when(admin.examineConsumeStats("group-offline")).thenThrow(
                new org.apache.rocketmq.client.exception.MQBrokerException(
                        org.apache.rocketmq.remoting.protocol.ResponseCode.CONSUMER_NOT_ONLINE,
                        "Not found the consumer group consume stats, because return offset table is empty, "
                                + "maybe the consumer not online"));

        assertThat(newLiveProvider(admin).getGroupProgress(null, "group-offline")).isEmpty();
    }

    @Test
    void getGroupProgressShouldReturnEmptyForBroadcastGroupTest() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        // rocketmq-tools examineConsumeStats throws MQClientException(BROADCAST_CONSUMPTION)
        // for a broadcast group with an empty offset table; the code only survives in the
        // message text ("CODE: 213  DESC: ... the consumer is under the broadcast mode").
        when(admin.examineConsumeStats("group-broadcast")).thenThrow(
                new org.apache.rocketmq.client.exception.MQClientException(
                        org.apache.rocketmq.remoting.protocol.ResponseCode.BROADCAST_CONSUMPTION,
                        "Not found the consumer group consume stats, because return offset table is empty, "
                                + "the consumer is under the broadcast mode"));

        assertThat(newLiveProvider(admin).getGroupProgress(null, "group-broadcast")).isEmpty();
    }

    @Test
    void getGroupSubscriptionsSurfacesAdminFailure() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        when(admin.examineConsumerConnectionInfo("group-a"))
                .thenThrow(new IllegalStateException("broker unavailable"));

        assertThatThrownBy(() -> newLiveProvider(admin).getGroupSubscriptions(null, "group-a"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Failed to get subscriptions for group group-a: broker unavailable")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(502));
    }

    @Test
    void getGroupSubscriptionsShouldNeverCreateRetryTopicTest() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);

        org.apache.rocketmq.remoting.protocol.body.ConsumerConnection connection =
                new org.apache.rocketmq.remoting.protocol.body.ConsumerConnection();
        java.util.concurrent.ConcurrentHashMap<String, org.apache.rocketmq.remoting.protocol.heartbeat.SubscriptionData> table =
                new java.util.concurrent.ConcurrentHashMap<>();
        org.apache.rocketmq.remoting.protocol.heartbeat.SubscriptionData subscription =
                new org.apache.rocketmq.remoting.protocol.heartbeat.SubscriptionData();
        subscription.setTopic("TopicA");
        subscription.setSubString("*");
        subscription.setExpressionType("TAG");
        table.put("TopicA", subscription);
        connection.setSubscriptionTable(table);
        when(admin.examineConsumerConnectionInfo("group-pop")).thenReturn(connection);

        List<SubscriptionEntryVO> subscriptions =
                newLiveProvider(admin).getGroupSubscriptions(null, "group-pop");

        assertThat(subscriptions).extracting(SubscriptionEntryVO::getTopic).containsExactly("TopicA");
        verify(admin).examineConsumerConnectionInfo("group-pop");
        org.mockito.Mockito.verifyNoMoreInteractions(admin);
    }

    @Test
    void groupReadsWithoutRetryRouteHaveNoWriteSideEffectsTest() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        var missing = new org.apache.rocketmq.client.exception.MQClientException(
                org.apache.rocketmq.remoting.protocol.ResponseCode.TOPIC_NOT_EXIST, "retry route missing");
        when(admin.examineConsumerConnectionInfo("group-pop")).thenThrow(missing);
        when(admin.examineConsumeStats("group-pop")).thenThrow(missing);
        RocketMQMetadataProvider provider = newLiveProvider(admin);

        assertThat(provider.getGroupSubscriptions(null, "group-pop")).isEmpty();
        assertThat(provider.getGroupProgress(null, "group-pop")).isEmpty();

        verify(admin).examineConsumerConnectionInfo("group-pop");
        verify(admin).examineConsumeStats("group-pop");
        org.mockito.Mockito.verifyNoMoreInteractions(admin);
    }

    @Test
    void getGroupSubscriptionsShouldReturnEmptyWhenGroupOnlyConnectsViaProxyTest() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        when(admin.examineConsumerConnectionInfo("group-proxy")).thenThrow(
                new org.apache.rocketmq.client.exception.MQBrokerException(
                        org.apache.rocketmq.remoting.protocol.ResponseCode.CONSUMER_NOT_ONLINE,
                        "the consumer group[group-proxy] not online BROKER: 10.0.0.11:10911"));

        assertThat(newLiveProvider(admin).getGroupSubscriptions(null, "group-proxy")).isEmpty();
    }

    @Test
    void getGroupSubscriptionsShouldReturnEmptyWhenClientReportsGroupOfflineTest() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        // rocketmq-tools examineConsumerConnectionInfo throws MQClientException(CONSUMER_NOT_ONLINE)
        // when the broker returns an empty connection set; the typed code only survives in the
        // message text ("CODE: 206  DESC: Not found the consumer group connection ...").
        when(admin.examineConsumerConnectionInfo("group-offline")).thenThrow(
                new org.apache.rocketmq.client.exception.MQClientException(
                        org.apache.rocketmq.remoting.protocol.ResponseCode.CONSUMER_NOT_ONLINE,
                        "Not found the consumer group connection"));

        assertThat(newLiveProvider(admin).getGroupSubscriptions(null, "group-offline")).isEmpty();
    }

    @Test
    void getGroupSubscriptionsShouldFallBackToProxyConnectionsTest() throws Exception {
        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        when(admin.examineConsumerConnectionInfo("group-proxy")).thenThrow(
                new org.apache.rocketmq.client.exception.MQBrokerException(
                        org.apache.rocketmq.remoting.protocol.ResponseCode.CONSUMER_NOT_ONLINE,
                        "the consumer group[group-proxy] not online BROKER: 10.0.0.11:10911"));

        ProxyConsumerResolver resolver = org.mockito.Mockito.mock(ProxyConsumerResolver.class);
        org.apache.rocketmq.remoting.protocol.body.ConsumerConnection viaProxy =
                new org.apache.rocketmq.remoting.protocol.body.ConsumerConnection();
        java.util.concurrent.ConcurrentHashMap<String,
                org.apache.rocketmq.remoting.protocol.heartbeat.SubscriptionData> table =
                new java.util.concurrent.ConcurrentHashMap<>();
        org.apache.rocketmq.remoting.protocol.heartbeat.SubscriptionData subscription =
                new org.apache.rocketmq.remoting.protocol.heartbeat.SubscriptionData();
        subscription.setTopic("studio-normal");
        subscription.setSubString("*");
        subscription.setExpressionType("TAG");
        table.put("studio-normal", subscription);
        viaProxy.setSubscriptionTable(table);
        java.util.HashSet<org.apache.rocketmq.remoting.protocol.body.Connection> proxyConnections =
                new java.util.HashSet<>();
        org.apache.rocketmq.remoting.protocol.body.Connection proxyConnection =
                new org.apache.rocketmq.remoting.protocol.body.Connection();
        proxyConnection.setClientId("client-1");
        proxyConnection.setClientAddr("10.0.3.104:50124");
        proxyConnections.add(proxyConnection);
        viaProxy.setConnectionSet(proxyConnections);
        when(resolver.resolveConsumerConnection(null, "group-proxy")).thenReturn(viaProxy);

        RocketMQMetadataProvider provider = newLiveProvider(admin);
        org.springframework.test.util.ReflectionTestUtils.setField(
                provider, "proxyConsumerResolver", resolver);

        List<SubscriptionEntryVO> subscriptions = provider.getGroupSubscriptions(null, "group-proxy");

        assertThat(subscriptions).extracting(SubscriptionEntryVO::getTopic)
                .containsExactly("studio-normal");
        assertThat(subscriptions).extracting(SubscriptionEntryVO::getConsistency)
                .containsExactly("consistent");
    }

    @Test
    void listConsumerGroupsShouldEnrichOnlineInstancesFromBrokerConnectionsTest() throws Exception {
        RmqGroup entity = new RmqGroup();
        entity.setName("cg-online");
        entity.setInstanceId("instance-a");
        when(groupMapper.selectList(any())).thenReturn(List.of(entity));

        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        org.apache.rocketmq.remoting.protocol.body.ConsumerConnection connection =
                new org.apache.rocketmq.remoting.protocol.body.ConsumerConnection();
        java.util.HashSet<org.apache.rocketmq.remoting.protocol.body.Connection> connections =
                new java.util.HashSet<>();
        org.apache.rocketmq.remoting.protocol.body.Connection connA =
                new org.apache.rocketmq.remoting.protocol.body.Connection();
        connA.setClientId("client-a");
        connA.setClientAddr("10.0.0.20:10000");
        connections.add(connA);
        org.apache.rocketmq.remoting.protocol.body.Connection connB =
                new org.apache.rocketmq.remoting.protocol.body.Connection();
        connB.setClientId("client-b");
        connB.setClientAddr("10.0.0.21:10000");
        connections.add(connB);
        connection.setConnectionSet(connections);
        when(admin.examineConsumerConnectionInfo("cg-online")).thenReturn(connection);
        when(runtimeAdminClientResolver.execute(org.mockito.ArgumentMatchers.eq("instance-a"), any()))
                .thenAnswer(invocation ->
                        invocation.<MqAdminExtFactory.AdminAction<Object>>getArgument(1).apply(admin));

        RocketMQMetadataProvider provider = newLiveProvider(admin);

        List<ConsumerGroupVO> groups = provider.listConsumerGroups("instance-a", null, null);

        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).getOnlineInstances()).isEqualTo(2);
        assertThat(groups.get(0).getInstances())
                .extracting(org.apache.rocketmq.studio.instance.group.ConsumerInstanceVO::getClientId)
                .containsExactlyInAnyOrder("client-a", "client-b");
    }

    @Test
    void listConsumerGroupsShouldBoundEnrichmentToABatchDeadlineTest() throws Exception {
        java.util.List<RmqGroup> entities = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            RmqGroup entity = new RmqGroup();
            entity.setName("cg-slow-" + i);
            entity.setInstanceId("instance-a");
            entities.add(entity);
        }
        when(groupMapper.selectList(any())).thenReturn(entities);

        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        when(admin.examineConsumerConnectionInfo(anyString())).thenAnswer(invocation -> {
            Thread.sleep(10_000);
            return new org.apache.rocketmq.remoting.protocol.body.ConsumerConnection();
        });
        when(runtimeAdminClientResolver.execute(eq("instance-a"), any()))
                .thenAnswer(invocation ->
                        invocation.<MqAdminExtFactory.AdminAction<Object>>getArgument(1).apply(admin));

        RocketMQMetadataProvider provider = newLiveProvider(admin);

        long startedNanos = System.nanoTime();
        provider.listConsumerGroups("instance-a", null, null);
        long elapsedMillis = (System.nanoTime() - startedNanos) / 1_000_000L;

        // The enrichment budget is one deadline for the whole batch (the
        // InstanceResourceCountRunner precedent), not a per-group timeout that
        // multiplies by the number of groups when a broker hangs.
        assertThat(elapsedMillis).isLessThan(6_000L);
    }

    @Test
    void timedOutGroupEnrichmentMustNotMutateReturnedGroupTest() throws Exception {
        RmqGroup entity = new RmqGroup();
        entity.setName("cg-late");
        entity.setInstanceId("instance-a");
        when(groupMapper.selectList(any())).thenReturn(List.of(entity));

        CountDownLatch connectionStarted = new CountDownLatch(1);
        CountDownLatch releaseConnection = new CountDownLatch(1);
        CountDownLatch statsRead = new CountDownLatch(1);
        DefaultMQAdminExt admin = mock(DefaultMQAdminExt.class);
        org.apache.rocketmq.remoting.protocol.body.ConsumerConnection connection =
                new org.apache.rocketmq.remoting.protocol.body.ConsumerConnection();
        org.apache.rocketmq.remoting.protocol.body.Connection client =
                new org.apache.rocketmq.remoting.protocol.body.Connection();
        client.setClientId("late-client");
        connection.setConnectionSet(new HashSet<>(List.of(client)));
        when(admin.examineConsumerConnectionInfo("cg-late")).thenAnswer(invocation -> {
            connectionStarted.countDown();
            while (releaseConnection.getCount() > 0) {
                try {
                    releaseConnection.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    // Simulate a broker call that ignores cancellation and returns later.
                }
            }
            return connection;
        });
        when(admin.examineConsumeStats("cg-late")).thenAnswer(invocation -> {
            statsRead.countDown();
            return null;
        });
        when(runtimeAdminClientResolver.execute(eq("instance-a"), any()))
                .thenAnswer(invocation ->
                        invocation.<MqAdminExtFactory.AdminAction<Object>>getArgument(1).apply(admin));
        RocketMQMetadataProvider provider = newLiveProvider(admin);

        try {
            ConsumerGroupVO returned = provider.listConsumerGroups("instance-a", null, null).get(0);
            assertThat(connectionStarted.getCount()).isZero();
            // A cancelled enrichment is an unread inventory, not a measured zero: the group must
            // carry the documented -1 sentinel instead of claiming no clients are online.
            assertThat(returned.getOnlineInstances()).isEqualTo(-1);

            releaseConnection.countDown();
            assertThat(statsRead.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(returned.getOnlineInstances()).isEqualTo(-1);
            assertThat(returned.getInstances()).isEmpty();
        } finally {
            releaseConnection.countDown();
            provider.shutdownOnlineEnrichmentExecutor();
        }
    }

    @Test
    void timedOutConsumeStatsKeepsCompletedConnectionInfoTest() throws Exception {
        RmqGroup entity = new RmqGroup();
        entity.setName("cg-partial");
        entity.setInstanceId("instance-a");
        when(groupMapper.selectList(any())).thenReturn(List.of(entity));

        CountDownLatch statsStarted = new CountDownLatch(1);
        CountDownLatch releaseStats = new CountDownLatch(1);
        DefaultMQAdminExt admin = mock(DefaultMQAdminExt.class);
        org.apache.rocketmq.remoting.protocol.body.ConsumerConnection connection =
                new org.apache.rocketmq.remoting.protocol.body.ConsumerConnection();
        org.apache.rocketmq.remoting.protocol.body.Connection client =
                new org.apache.rocketmq.remoting.protocol.body.Connection();
        client.setClientId("online-client");
        connection.setConnectionSet(new HashSet<>(List.of(client)));
        when(admin.examineConsumerConnectionInfo("cg-partial")).thenReturn(connection);
        ConsumeStats stats = new ConsumeStats();
        OffsetWrapper wrapper = new OffsetWrapper();
        wrapper.setBrokerOffset(100L);
        wrapper.setConsumerOffset(60L);
        stats.getOffsetTable().put(new MessageQueue("orders", "broker-a", 0), wrapper);
        when(admin.examineConsumeStats("cg-partial")).thenAnswer(invocation -> {
            statsStarted.countDown();
            while (releaseStats.getCount() > 0) {
                try {
                    releaseStats.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    // Simulate a broker call that does not stop immediately on cancellation.
                }
            }
            return stats;
        });
        when(runtimeAdminClientResolver.execute(eq("instance-a"), any()))
                .thenAnswer(invocation ->
                        invocation.<MqAdminExtFactory.AdminAction<Object>>getArgument(1).apply(admin));
        RocketMQMetadataProvider provider = newLiveProvider(admin);
        ExecutorService executor = (ExecutorService) org.springframework.test.util.ReflectionTestUtils.getField(
                provider, "onlineEnrichmentExecutor");

        try {
            ConsumerGroupVO returned = provider.listConsumerGroups("instance-a", null, null).get(0);
            assertThat(statsStarted.getCount()).isZero();
            assertThat(returned.getOnlineInstances()).isEqualTo(1);
            assertThat(returned.getInstances())
                    .extracting(org.apache.rocketmq.studio.instance.group.ConsumerInstanceVO::getClientId)
                    .containsExactly("online-client");
            assertThat(returned.isConsumeStatsAvailable()).isFalse();
            releaseStats.countDown();
            provider.shutdownOnlineEnrichmentExecutor();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            assertThat(returned.isConsumeStatsAvailable()).isFalse();
            assertThat(returned.getTotalLag()).isZero();
        } finally {
            releaseStats.countDown();
            provider.shutdownOnlineEnrichmentExecutor();
        }
    }

    @Test
    void listConsumerGroupsShouldMarkOnlineInstancesUnknownWhenConnectionLookupFailsTest() throws Exception {
        RmqGroup entity = new RmqGroup();
        entity.setName("cg-unknown-connections");
        entity.setInstanceId("instance-a");
        when(groupMapper.selectList(any())).thenReturn(List.of(entity));

        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        when(admin.examineConsumerConnectionInfo("cg-unknown-connections"))
                .thenThrow(new IllegalStateException("nameserver unavailable"));
        ConsumeStats stats = new ConsumeStats();
        MessageQueue queue = new MessageQueue("orders", "broker-a", 0);
        OffsetWrapper wrapper = new OffsetWrapper();
        wrapper.setBrokerOffset(100L);
        wrapper.setConsumerOffset(60L);
        stats.getOffsetTable().put(queue, wrapper);
        when(admin.examineConsumeStats("cg-unknown-connections")).thenReturn(stats);
        when(runtimeAdminClientResolver.execute(eq("instance-a"), any()))
                .thenAnswer(invocation ->
                        invocation.<MqAdminExtFactory.AdminAction<Object>>getArgument(1).apply(admin));

        RocketMQMetadataProvider provider = newLiveProvider(admin);

        List<ConsumerGroupVO> groups = provider.listConsumerGroups("instance-a", null, null);

        assertThat(groups).singleElement().satisfies(group -> {
            assertThat(group.getOnlineInstances()).isEqualTo(-1);
            assertThat(group.getTotalLag()).isEqualTo(40L);
            assertThat(group.getInstances()).isEmpty();
        });
    }

    @Test
    void listConsumerGroupsShouldEnrichOnlineInstancesViaProxyFallbackTest() throws Exception {
        RmqGroup entity = new RmqGroup();
        entity.setName("cg-proxy");
        entity.setInstanceId("instance-a");
        when(groupMapper.selectList(any())).thenReturn(List.of(entity));

        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        when(admin.examineConsumerConnectionInfo("cg-proxy")).thenThrow(
                new org.apache.rocketmq.client.exception.MQBrokerException(
                        org.apache.rocketmq.remoting.protocol.ResponseCode.CONSUMER_NOT_ONLINE,
                        "the consumer group[cg-proxy] not online BROKER: 10.0.0.11:10911"));
        when(runtimeAdminClientResolver.execute(org.mockito.ArgumentMatchers.eq("instance-a"), any()))
                .thenAnswer(invocation ->
                        invocation.<MqAdminExtFactory.AdminAction<Object>>getArgument(1).apply(admin));

        ProxyConsumerResolver resolver = org.mockito.Mockito.mock(ProxyConsumerResolver.class);
        org.apache.rocketmq.remoting.protocol.body.ConsumerConnection viaProxy =
                new org.apache.rocketmq.remoting.protocol.body.ConsumerConnection();
        java.util.HashSet<org.apache.rocketmq.remoting.protocol.body.Connection> connections =
                new java.util.HashSet<>();
        org.apache.rocketmq.remoting.protocol.body.Connection conn =
                new org.apache.rocketmq.remoting.protocol.body.Connection();
        conn.setClientId("client-1");
        conn.setClientAddr("10.0.3.104:50124");
        connections.add(conn);
        viaProxy.setConnectionSet(connections);
        when(resolver.resolveConsumerConnectionStatus("instance-a", "cg-proxy"))
                .thenReturn(ProxyConsumerResolver.ConsumerConnectionResolution.available(viaProxy));

        RocketMQMetadataProvider provider = newLiveProvider(admin);
        org.springframework.test.util.ReflectionTestUtils.setField(
                provider, "proxyConsumerResolver", resolver);

        List<ConsumerGroupVO> groups = provider.listConsumerGroups("instance-a", null, null);

        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).getOnlineInstances()).isEqualTo(1);
        assertThat(groups.get(0).getInstances())
                .extracting(org.apache.rocketmq.studio.instance.group.ConsumerInstanceVO::getAddress)
                .containsExactly("10.0.3.104:50124");
    }

    @Test
    void listConsumerGroupsShouldEnrichLagAndDelayFromConsumeStatsTest() throws Exception {
        RmqGroup entity = new RmqGroup();
        entity.setName("cg-lag");
        entity.setInstanceId("instance-a");
        when(groupMapper.selectList(any())).thenReturn(List.of(entity));

        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        org.apache.rocketmq.remoting.protocol.body.ConsumerConnection connection =
                new org.apache.rocketmq.remoting.protocol.body.ConsumerConnection();
        connection.setConnectionSet(new java.util.HashSet<>());
        when(admin.examineConsumerConnectionInfo("cg-lag")).thenReturn(connection);

        org.apache.rocketmq.remoting.protocol.admin.ConsumeStats stats =
                new org.apache.rocketmq.remoting.protocol.admin.ConsumeStats();
        org.apache.rocketmq.common.message.MessageQueue queue =
                new org.apache.rocketmq.common.message.MessageQueue("studio-normal", "broker-a", 0);
        org.apache.rocketmq.remoting.protocol.admin.OffsetWrapper wrapper =
                new org.apache.rocketmq.remoting.protocol.admin.OffsetWrapper();
        wrapper.setBrokerOffset(100);
        wrapper.setConsumerOffset(60);
        wrapper.setLastTimestamp(System.currentTimeMillis() - 5_000);
        stats.getOffsetTable().put(queue, wrapper);
        when(admin.examineConsumeStats("cg-lag")).thenReturn(stats);
        when(runtimeAdminClientResolver.execute(org.mockito.ArgumentMatchers.eq("instance-a"), any()))
                .thenAnswer(invocation ->
                        invocation.<MqAdminExtFactory.AdminAction<Object>>getArgument(1).apply(admin));

        RocketMQMetadataProvider provider = newLiveProvider(admin);

        List<ConsumerGroupVO> groups = provider.listConsumerGroups("instance-a", null, null);

        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).getTotalLag()).isEqualTo(40);
        assertThat(groups.get(0).getDelaySeconds()).isBetween(4, 30);
    }

    @ParameterizedTest
    @CsvSource({"100,100,3600000,0", "100,99,3600000,3600", "99,100,3600000,3600", "100,100,0,0"})
    void listConsumerGroupsDoesNotTreatCaughtUpIdleQueuesAsDelayedTest(
            long brokerOffset, long consumerOffset, long ageMillis, int minimumDelay) throws Exception {
        ConsumerGroupVO group = groupWithIdleQueueStats(brokerOffset, consumerOffset, ageMillis);

        assertThat(group.isConsumeStatsAvailable()).isTrue();
        assertThat(group.isConsumptionTimestampAvailable()).isEqualTo(ageMillis > 0);
        assertThat(group.getTotalLag()).isEqualTo(brokerOffset - consumerOffset);
        if (minimumDelay == 0) {
            assertThat(group.getDelaySeconds()).isZero();
        } else {
            assertThat(group.getDelaySeconds()).isBetween(minimumDelay, minimumDelay + 30);
        }
    }

    @Test
    void caughtUpIdleGroupDoesNotTriggerNativeDelayAlertTest() throws Exception {
        ConsumerGroupVO group = groupWithIdleQueueStats(100, 100, 3_600_000L);
        var registry = mock(InstanceProviderRegistry.class);
        var instanceProvider = mock(InstanceProvider.class);
        when(registry.byInstanceId("instance-a")).thenReturn(Optional.of(instanceProvider));
        when(instanceProvider.listConsumerGroups("instance-a", null)).thenReturn(List.of(group));
        var collector = new ApacheRocketMqBusinessMetricsCollector(registry);
        var instance = InstanceVO.builder().name("instance-a").build();
        var sample = collector.collect(instance).stream()
                .filter(item -> "consumer.delay.seconds".equals(item.metricKey())).findFirst().orElseThrow();
        var rule = AlertRuleVO.builder()
                .metric("consumer.delay.seconds").operator(">").threshold(300).build();

        assertThat(sample.availability()).isEqualTo(MetricAvailability.AVAILABLE);
        assertThat(new AlertRuleEvaluator().evaluate(rule, sample).conditionMet()).isFalse();
        assertThat(sample.value()).isZero();
    }

    private ConsumerGroupVO groupWithIdleQueueStats(long brokerOffset, long consumerOffset, long ageMillis)
            throws Exception {
        RmqGroup entity = new RmqGroup();
        entity.setName("cg-idle");
        entity.setInstanceId("instance-a");
        when(groupMapper.selectList(any())).thenReturn(List.of(entity));
        DefaultMQAdminExt admin = mock(DefaultMQAdminExt.class);
        ConsumeStats stats = new ConsumeStats();
        OffsetWrapper wrapper = offset(brokerOffset, consumerOffset);
        wrapper.setLastTimestamp(ageMillis == 0 ? 0 : System.currentTimeMillis() - ageMillis);
        stats.getOffsetTable().put(new MessageQueue("orders-topic", "broker-a", 0), wrapper);
        stats.getOffsetTable().put(new MessageQueue("orders-topic", "broker-b", 1), offset(50, 50));
        when(admin.examineConsumeStats("cg-idle")).thenReturn(stats);
        when(runtimeAdminClientResolver.execute(eq("instance-a"), any()))
                .thenAnswer(invocation -> invocation.<MqAdminExtFactory.AdminAction<Object>>getArgument(1).apply(admin));
        RocketMQMetadataProvider provider = newLiveProvider(admin);
        try {
            return provider.listConsumerGroups("instance-a", null, null).getFirst();
        } finally {
            provider.shutdownOnlineEnrichmentExecutor();
        }
    }

    @Test
    void listConsumerGroupsShouldReportUnknownTotalLagWhenAnyQueueOffsetIsUnknownTest() throws Exception {
        RmqGroup entity = new RmqGroup();
        entity.setName("cg-unknown");
        entity.setInstanceId("instance-a");
        when(groupMapper.selectList(any())).thenReturn(List.of(entity));

        DefaultMQAdminExt admin = org.mockito.Mockito.mock(DefaultMQAdminExt.class);
        org.apache.rocketmq.remoting.protocol.body.ConsumerConnection connection =
                new org.apache.rocketmq.remoting.protocol.body.ConsumerConnection();
        connection.setConnectionSet(new java.util.HashSet<>());
        when(admin.examineConsumerConnectionInfo("cg-unknown")).thenReturn(connection);

        org.apache.rocketmq.remoting.protocol.admin.ConsumeStats stats =
                new org.apache.rocketmq.remoting.protocol.admin.ConsumeStats();
        stats.getOffsetTable().put(new MessageQueue("studio-normal", "broker-a", 0), offset(100, 60));
        stats.getOffsetTable().put(new MessageQueue("studio-normal", "broker-b", 1), offset(0, 1));
        when(admin.examineConsumeStats("cg-unknown")).thenReturn(stats);
        when(runtimeAdminClientResolver.execute(org.mockito.ArgumentMatchers.eq("instance-a"), any()))
                .thenAnswer(invocation ->
                        invocation.<MqAdminExtFactory.AdminAction<Object>>getArgument(1).apply(admin));

        RocketMQMetadataProvider provider = newLiveProvider(admin);

        List<ConsumerGroupVO> groups = provider.listConsumerGroups("instance-a", null, null);

        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).isConsumeStatsAvailable()).isTrue();
        assertThat(groups.get(0).getTotalLag()).isEqualTo(ConsumerLagResolver.UNKNOWN);
    }

    private RocketMQMetadataProvider newLiveProvider(MQAdminExt admin) throws Exception {
        MqAdminExtFactory factory = mock(MqAdminExtFactory.class);
        RocketMQProperties liveProperties = new RocketMQProperties();
        liveProperties.setNamesrvAddr("10.0.0.1:9876");
        lenient().when(factory.execute(anyString(), any(), any())).thenAnswer(invocation ->
                invocation.<MqAdminExtFactory.AdminAction<Object>>getArgument(2).apply(admin));
        return new RocketMQMetadataProvider(factory, liveProperties, topicMapper, groupMapper,
                runtimeAdminClientResolver, new TopicProperties());
    }

    private void mockTopicConsumeStats(DefaultMQAdminExt admin, OffsetWrapper... queueOffsets) throws Exception {
        mockTopicGroup(admin);
        Map<MessageQueue, OffsetWrapper> offsets = new LinkedHashMap<>();
        for (int queueId = 0; queueId < queueOffsets.length; queueId++) {
            offsets.put(new MessageQueue("TopicA", "broker-a", queueId), queueOffsets[queueId]);
        }
        ConsumeStats stats = new ConsumeStats();
        stats.setOffsetTable(offsets);
        when(admin.examineConsumeStats("group-a", "TopicA")).thenReturn(stats);
    }

    private void mockTopicGroup(DefaultMQAdminExt admin) throws Exception {
        GroupList groupList = new GroupList();
        groupList.setGroupList(new HashSet<>(List.of("group-a")));
        when(admin.queryTopicConsumeByWho("TopicA")).thenReturn(groupList);
    }

    private OffsetWrapper offset(long brokerOffset, long consumerOffset) {
        OffsetWrapper offset = new OffsetWrapper();
        offset.setBrokerOffset(brokerOffset);
        offset.setConsumerOffset(consumerOffset);
        return offset;
    }
}

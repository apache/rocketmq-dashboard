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

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.rocketmq.common.constant.PermName;
import org.apache.rocketmq.common.message.MessageQueue;
import org.apache.rocketmq.common.MixAll;
import org.apache.rocketmq.remoting.protocol.ResponseCode;
import org.apache.rocketmq.remoting.protocol.admin.ConsumeStats;
import org.apache.rocketmq.remoting.protocol.admin.OffsetWrapper;
import org.apache.rocketmq.remoting.protocol.body.ConsumerConnection;
import org.apache.rocketmq.remoting.protocol.body.GroupList;
import org.apache.rocketmq.remoting.protocol.heartbeat.SubscriptionData;
import org.apache.rocketmq.remoting.protocol.route.BrokerData;
import org.apache.rocketmq.remoting.protocol.route.QueueData;
import org.apache.rocketmq.remoting.protocol.route.TopicRouteData;
import org.apache.rocketmq.studio.common.util.LikePatterns;
import org.apache.rocketmq.studio.cluster.broker.MqAdminExtFactory;
import org.apache.rocketmq.studio.cluster.broker.RuntimeAdminClientResolver;
import org.apache.rocketmq.studio.common.exception.BusinessException;
import org.apache.rocketmq.studio.common.domain.PageResult;
import org.apache.rocketmq.tools.admin.MQAdminExt;
import org.apache.rocketmq.studio.common.domain.enums.ConsumeType;
import org.apache.rocketmq.studio.common.domain.enums.SubscriptionMode;
import org.apache.rocketmq.studio.common.domain.enums.TopicPerm;
import org.apache.rocketmq.studio.common.util.Pagination;
import org.apache.rocketmq.studio.common.util.MqResponseCodes;
import org.apache.rocketmq.studio.common.util.SubscriptionFilterModes;
import org.apache.rocketmq.studio.common.util.SystemGroupFilter;
import org.apache.rocketmq.studio.common.util.SystemTopicFilter;
import org.apache.rocketmq.common.topic.TopicValidator;
import org.apache.rocketmq.studio.common.domain.enums.TopicType;
import org.apache.rocketmq.studio.instance.group.ConsumerGroupVO;
import org.apache.rocketmq.studio.instance.group.ConsumerInstanceVO;
import org.apache.rocketmq.studio.instance.group.QueueProgressVO;
import org.apache.rocketmq.studio.instance.group.SubscriptionEntryVO;
import org.apache.rocketmq.studio.instance.topic.BrokerRouteVO;
import org.apache.rocketmq.studio.instance.topic.TopicConsumerVO;
import org.apache.rocketmq.studio.instance.topic.TopicConsumerPageVO;
import org.apache.rocketmq.studio.instance.topic.TopicProperties;
import org.apache.rocketmq.studio.instance.topic.TopicVO;
import org.apache.rocketmq.studio.persistence.entity.RmqGroup;
import org.apache.rocketmq.studio.persistence.entity.RmqTopic;
import org.apache.rocketmq.studio.persistence.mapper.RmqGroupMapper;
import org.apache.rocketmq.studio.persistence.mapper.RmqTopicMapper;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Real MetadataProvider implementation.
 *
 * <p>Topic and consumer group listings are served from the studio metadata database, which is the
 * source of record: creation writes there and reads never fall back to the broker. Route,
 * consumer, progress and subscription queries stay live through the RocketMQ admin API, so a
 * record without a broker route surfaces as an empty route list instead of being hidden.
 */
@Slf4j
@Service
@Primary
@RequiredArgsConstructor
public class RocketMQMetadataProvider implements MetadataProvider {

    private static final Set<String> SYSTEM_TOPIC_PREFIXES = Set.of(
            "RMQ_SYS_", "SCHEDULE_TOPIC_", "%RETRY%", "%DLQ%", "CID_"
    );

    private static final Set<String> SYSTEM_TOPICS = Set.of(
            "TBW102", "SELF_TEST_TOPIC", "DefaultCluster", "OFFSET_MOVED_EVENT",
            "broker", "SCHEDULE_TOPIC_XXXX", "RMQ_SYS_TRANS_HALF_TOPIC",
            "RMQ_SYS_TRACE_TOPIC", "RMQ_SYS_TRANS_OP_HALF_TOPIC"
    );

    // Upper bound on groups scanned by the non-paginated getTopicConsumers. Without this the
    // call used Integer.MAX_VALUE, fanning out one examineConsumeStats + one
    // examineConsumerConnectionInfo RPC per group (an unbounded N+1 against the broker).
    // Topics with more groups should use the paginated /consumers/page endpoint instead.
    private static final int TOPIC_CONSUMER_SCAN_LIMIT = 1000;

    private final MqAdminExtFactory adminFactory;
    private final RocketMQProperties properties;
    private final RmqTopicMapper topicMapper;
    private final RmqGroupMapper groupMapper;
    private final RuntimeAdminClientResolver runtimeAdminClientResolver;
    private final TopicProperties topicProperties;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ProxyConsumerResolver proxyConsumerResolver;

    /**
     * Default proxy stats source until a real proxy transport is wired in. It reports the unknown
     * sentinel ({@link ConsumerLagResolver#UNKNOWN}) so a {@code -1} gRPC lag is surfaced instead of
     * being silently clamped to zero.
     */
    private final ProxyStatsProvider proxyStatsProvider = new NoopProxyStatsProvider();

    /** Whether a default NameServer is configured and live queries are therefore possible. */
    private boolean hasAdmin() {
        return StringUtils.hasText(properties.getNamesrvAddr());
    }

    private <T> T adminExecute(MqAdminExtFactory.AdminAction<T> action) {
        return adminFactory.execute(properties.getNamesrvAddr(), null, action);
    }

    @Override
    public List<TopicVO> listTopics(String clusterId, String type, String search) {
        return listTopics(null, clusterId, type, search);
    }

    @Override
    public List<TopicVO> listTopics(String instanceId, String clusterId, String type, String search) {
        String configuredCluster = StringUtils.hasText(instanceId)
                ? runtimeAdminClientResolver.configuredClusterName(instanceId) : null;
        String literalSearch = LikePatterns.escape(search);
        List<String> typeFilter = resolveTopicTypeFilter(type);
        LambdaQueryWrapper<RmqTopic> query = new LambdaQueryWrapper<RmqTopic>()
                .and(instanceId != null, scope -> {
                    scope.eq(RmqTopic::getInstanceId, normalizeMetadataScope(instanceId));
                    if (configuredCluster != null) {
                        scope.or(legacy -> legacy.eq(RmqTopic::getClusterId, configuredCluster)
                                .and(empty -> empty.eq(RmqTopic::getInstanceId, "")
                                        .or().isNull(RmqTopic::getInstanceId)));
                    }
                })
                .eq(StringUtils.hasText(clusterId), RmqTopic::getClusterId, clusterId)
                .in(!typeFilter.isEmpty(), RmqTopic::getTopicType, typeFilter)
                .like(StringUtils.hasText(search), RmqTopic::getName, literalSearch)
                .orderByAsc(RmqTopic::getName);

        List<TopicVO> result = new ArrayList<>();
        for (RmqTopic entity : topicMapper.selectList(query)) {
            if (isSystemTopic(entity.getName(), Collections.emptySet())) {
                continue;
            }
            result.add(toTopicVO(entity));
        }
        return result;
    }

    @Override
    public PageResult<TopicVO> listTopicsPage(String instanceId, String clusterId, String type,
            String search, int page, int pageSize) {
        String configuredCluster = StringUtils.hasText(instanceId)
                ? runtimeAdminClientResolver.configuredClusterName(instanceId) : null;
        String literalSearch = LikePatterns.escape(search);
        List<String> typeFilter = resolveTopicTypeFilter(type);
        LambdaQueryWrapper<RmqTopic> query = new LambdaQueryWrapper<RmqTopic>()
                .and(instanceId != null, scope -> {
                    scope.eq(RmqTopic::getInstanceId, normalizeMetadataScope(instanceId));
                    if (configuredCluster != null) {
                        scope.or(legacy -> legacy.eq(RmqTopic::getClusterId, configuredCluster)
                                .and(empty -> empty.eq(RmqTopic::getInstanceId, "")
                                        .or().isNull(RmqTopic::getInstanceId)));
                    }
                })
                .eq(StringUtils.hasText(clusterId), RmqTopic::getClusterId, clusterId)
                .in(!typeFilter.isEmpty(), RmqTopic::getTopicType, typeFilter)
                .like(StringUtils.hasText(search), RmqTopic::getName, literalSearch)
                .notIn(RmqTopic::getName, TopicValidator.getSystemTopicSet())
                // Escape the LIKE metacharacters inside the literal system prefixes so the
                // trailing wildcard added by notLikeRight is the only pattern character; this
                // keeps paged listings aligned with the literal prefix checks in SystemTopicFilter.
                .notLikeRight(RmqTopic::getName, "rmq\\_sys\\_")
                .notLikeRight(RmqTopic::getName, "\\%RETRY\\%")
                .notLikeRight(RmqTopic::getName, "\\%DLQ\\%")
                .orderByAsc(RmqTopic::getName, RmqTopic::getId);
        Page<RmqTopic> result = topicMapper.selectPage(new Page<>(page, pageSize), query);
        return PageResult.of(result.getRecords().stream().map(this::toTopicVO).toList(),
                result.getTotal(), page, pageSize);
    }

    private TopicVO toTopicVO(RmqTopic entity) {
        TopicVO vo = new TopicVO();
        vo.setId(entity.getId());
        vo.setName(entity.getName());
        vo.setClusterId(entity.getClusterId());
        vo.setInstanceId(entity.getInstanceId());
        vo.setType(parseTopicType(entity.getTopicType()));
        vo.setReadQueues(entity.getReadQueueNums() == null ? 0 : entity.getReadQueueNums());
        vo.setWriteQueues(entity.getWriteQueueNums() == null ? 0 : entity.getWriteQueueNums());
        vo.setPerm(parseTopicPerm(entity.getPerm()));
        vo.setRemark(entity.getRemark());
        vo.setGmtCreate(entity.getGmtCreate());
        vo.setGmtModified(entity.getGmtModified());
        return vo;
    }

    /**
     * Rows keep the raw broker type, while {@link #parseTopicType(String)} collapses MIXED to NORMAL
     * when the switch is off, so filtering by NORMAL must also match the stored MIXED rows.
     */
    List<String> resolveTopicTypeFilter(String type) {
        if (!StringUtils.hasText(type)) {
            return List.of();
        }
        if (!topicProperties.isMixedTypeEnabled() && TopicType.NORMAL.name().equalsIgnoreCase(type)) {
            return List.of(TopicType.NORMAL.name(), TopicType.MIXED.name());
        }
        return List.of(type);
    }

    private TopicType parseTopicType(String type) {
        if (!StringUtils.hasText(type)) {
            return TopicType.NORMAL;
        }
        try {
            TopicType parsed = TopicType.valueOf(type);
            if (parsed == TopicType.MIXED && !topicProperties.isMixedTypeEnabled()) {
                log.debug("MIXED topic type is disabled, falling back to NORMAL");
                return TopicType.NORMAL;
            }
            return parsed;
        } catch (IllegalArgumentException ex) {
            log.debug("Unknown topic type {}, falling back to NORMAL", type);
            return TopicType.NORMAL;
        }
    }

    private TopicPerm parseTopicPerm(Integer perm) {
        if (perm == null) {
            return TopicPerm.RW;
        }
        return switch (perm) {
            case 2 -> TopicPerm.WO;
            case 4 -> TopicPerm.RO;
            default -> TopicPerm.RW;
        };
    }

    @Override
    public List<ConsumerGroupVO> listConsumerGroups(String clusterId, String search) {
        return listConsumerGroups(null, clusterId, search);
    }

    @Override
    public List<ConsumerGroupVO> listConsumerGroups(String instanceId, String clusterId, String search) {
        String configuredCluster = StringUtils.hasText(instanceId)
                ? runtimeAdminClientResolver.configuredClusterName(instanceId) : null;
        String literalSearch = LikePatterns.escape(search);
        LambdaQueryWrapper<RmqGroup> query = new LambdaQueryWrapper<RmqGroup>()
                .and(instanceId != null, scope -> {
                    scope.eq(RmqGroup::getInstanceId, normalizeMetadataScope(instanceId));
                    if (configuredCluster != null) {
                        scope.or(legacy -> legacy.eq(RmqGroup::getClusterId, configuredCluster)
                                .and(empty -> empty.eq(RmqGroup::getInstanceId, "")
                                        .or().isNull(RmqGroup::getInstanceId)));
                    }
                })
                .eq(StringUtils.hasText(clusterId), RmqGroup::getClusterId, clusterId)
                .like(StringUtils.hasText(search), RmqGroup::getName, literalSearch)
                .orderByAsc(RmqGroup::getName);

        List<ConsumerGroupVO> result = new ArrayList<>();
        for (RmqGroup entity : groupMapper.selectList(query)) {
            result.add(toConsumerGroupVO(entity));
        }
        enrichLiveStats(instanceId, result);
        return result;
    }

    @Override
    public PageResult<ConsumerGroupVO> listConsumerGroupsPage(String instanceId, String clusterId,
            String search, int page, int pageSize) {
        return listConsumerGroupsPage(instanceId, clusterId, search, null, page, pageSize);
    }

    @Override
    public PageResult<ConsumerGroupVO> listConsumerGroupsPage(String instanceId, String clusterId,
            String search, String subscriptionMode, int page, int pageSize) {
        String configuredCluster = StringUtils.hasText(instanceId)
                ? runtimeAdminClientResolver.configuredClusterName(instanceId) : null;
        String literalSearch = LikePatterns.escape(search);
        // message_model stores the subscription mode ("Push"/"Pop"); blank and "ALL" mean no
        // restriction, so the count and the page both describe the filtered result set.
        boolean modeRestricted = StringUtils.hasText(subscriptionMode)
                && !"ALL".equals(subscriptionMode);
        boolean popOnly = modeRestricted && SubscriptionMode.Pop.name().equalsIgnoreCase(subscriptionMode);
        LambdaQueryWrapper<RmqGroup> query = new LambdaQueryWrapper<RmqGroup>()
                .and(instanceId != null, scope -> {
                    scope.eq(RmqGroup::getInstanceId, normalizeMetadataScope(instanceId));
                    if (configuredCluster != null) {
                        scope.or(legacy -> legacy.eq(RmqGroup::getClusterId, configuredCluster)
                                .and(empty -> empty.eq(RmqGroup::getInstanceId, "")
                                        .or().isNull(RmqGroup::getInstanceId)));
                    }
                })
                .eq(StringUtils.hasText(clusterId), RmqGroup::getClusterId, clusterId)
                .like(StringUtils.hasText(search), RmqGroup::getName, literalSearch)
                .and(modeRestricted, scope -> {
                    if (popOnly) {
                        scope.eq(RmqGroup::getMessageModel, SubscriptionMode.Pop.name());
                    } else {
                        // parseSubscriptionMode answers Push for every value that is not Pop — a
                        // null, a blank, or a legacy "CLUSTERING" — so the Push filter has to match
                        // that same set. message_model = 'Push' would drop exactly the rows the
                        // list shows as Push, and the page total would disagree with the page.
                        scope.isNull(RmqGroup::getMessageModel)
                                .or().ne(RmqGroup::getMessageModel, SubscriptionMode.Pop.name());
                    }
                })
                .orderByAsc(RmqGroup::getName, RmqGroup::getId);
        Page<RmqGroup> result = groupMapper.selectPage(new Page<>(page, pageSize), query);
        List<ConsumerGroupVO> groups = result.getRecords().stream()
                .map(this::toConsumerGroupVO)
                .toList();
        enrichLiveStats(instanceId, groups);
        return PageResult.of(groups, result.getTotal(), page, pageSize);
    }

    private static final int ONLINE_ENRICHMENT_THREADS = 8;
    private static final long ONLINE_ENRICHMENT_TIMEOUT_SECONDS = 3;

    private record GroupLiveSnapshot(List<ConsumerInstanceVO> instances, int onlineInstances,
            boolean consumeStatsAvailable, long totalLag, int delaySeconds,
            boolean consumptionTimestampAvailable) {
        private static GroupLiveSnapshot empty() {
            // The snapshot every group starts from. It is also what is applied when the batch
            // deadline cancels the future before it runs, so the online count must stay the
            // documented -1 "inventory unavailable" sentinel (see ConsumerGroupVO) instead of a
            // fabricated 0 that reads as "no clients online". Workers overwrite it with real data.
            return new GroupLiveSnapshot(List.of(), -1, false, 0L, 0, false);
        }
    }

    private final ExecutorService onlineEnrichmentExecutor = Executors.newFixedThreadPool(
            ONLINE_ENRICHMENT_THREADS, runnable -> {
                Thread thread = new Thread(runnable, "group-online-enrichment");
                thread.setDaemon(true);
                return thread;
            });

    @jakarta.annotation.PreDestroy
    void shutdownOnlineEnrichmentExecutor() {
        onlineEnrichmentExecutor.shutdownNow();
    }

    private ConsumerGroupVO toConsumerGroupVO(RmqGroup entity) {
        ConsumerGroupVO vo = new ConsumerGroupVO();
        vo.setId(entity.getId());
        vo.setName(entity.getName());
        vo.setClusterId(entity.getClusterId());
        vo.setInstanceId(entity.getInstanceId());
        // consumeType stores the real ConsumeType ("CLUSTERING"/"BROADCASTING"); messageModel
        // holds the subscription mode ("Push"/"Pop") and is not a ConsumeType.
        vo.setConsumeType(parseConsumeType(entity.getConsumeType()));
        // messageModel stores the subscription mode ("Push"/"Pop"); surface it so read paths
        // (web detail, AI rmq.group.list) never see a null subscriptionMode.
        vo.setSubscriptionMode(parseSubscriptionMode(entity.getMessageModel()));
        vo.setRetryMaxTimes(entity.getMaxRetry() == null ? 0 : entity.getMaxRetry());
        vo.setGmtCreate(entity.getGmtCreate());
        vo.setGmtModified(entity.getGmtModified());
        return vo;
    }

    private void enrichLiveStats(String instanceId, List<ConsumerGroupVO> groups) {
        boolean noLiveSource = !StringUtils.hasText(instanceId) && !hasAdmin();
        if (groups.isEmpty() || noLiveSource) {
            return;
        }
        List<Future<?>> futures = new ArrayList<>(groups.size());
        List<AtomicReference<GroupLiveSnapshot>> snapshots = new ArrayList<>(groups.size());
        for (ConsumerGroupVO vo : groups) {
            String groupName = vo.getName();
            AtomicReference<GroupLiveSnapshot> snapshot = new AtomicReference<>(GroupLiveSnapshot.empty());
            snapshots.add(snapshot);
            futures.add(onlineEnrichmentExecutor.submit(() -> enrichGroupLiveStats(instanceId, groupName, snapshot)));
        }
        // One absolute deadline for the whole batch (the InstanceResourceCountRunner
        // precedent): a hanging broker must not multiply the wait by the number of
        // groups, so each future only gets the time the batch has left.
        long startedNanos = System.nanoTime();
        long timeoutNanos = TimeUnit.SECONDS.toNanos(ONLINE_ENRICHMENT_TIMEOUT_SECONDS);
        try {
            for (Future<?> future : futures) {
                long remainingNanos = timeoutNanos - (System.nanoTime() - startedNanos);
                try {
                    if (remainingNanos <= 0) {
                        throw new TimeoutException("enrichment batch deadline reached");
                    }
                    future.get(remainingNanos, TimeUnit.NANOSECONDS);
                } catch (TimeoutException e) {
                    future.cancel(true);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (ExecutionException e) {
                    // leave the stats at the last completed phase
                }
            }
        } finally {
            // A canceled broker call may continue, but it can only update its private snapshot.
            for (int index = 0; index < groups.size(); index++) {
                GroupLiveSnapshot liveStats = snapshots.get(index).get();
                ConsumerGroupVO vo = groups.get(index);
                vo.setInstances(liveStats.instances());
                vo.setOnlineInstances(liveStats.onlineInstances());
                vo.setConsumeStatsAvailable(liveStats.consumeStatsAvailable());
                vo.setTotalLag(liveStats.totalLag());
                vo.setDelaySeconds(liveStats.delaySeconds());
                vo.setConsumptionTimestampAvailable(liveStats.consumptionTimestampAvailable());
            }
        }
    }

    private void enrichGroupLiveStats(String instanceId, String groupName,
            AtomicReference<GroupLiveSnapshot> snapshot) {
        // The detail modal reuses the listed group as-is, so the online instance list has to be
        // filled here too; both fields come from the same connection set to stay consistent.
        ProxyConsumerResolver.ConsumerConnectionResolution connection =
                resolveConsumerConnection(instanceId, groupName);
        List<ConsumerInstanceVO> instances = ConsumerConnections.toInstances(connection.connection());
        int onlineInstances = connection.available() ? instances.size() : -1;
        snapshot.set(new GroupLiveSnapshot(instances, onlineInstances, false, 0L, 0, false));
        try {
            ConsumeStats stats;
            if (StringUtils.hasText(instanceId)) {
                stats = runtimeAdminClientResolver.execute(instanceId,
                        admin -> admin.examineConsumeStats(groupName));
            } else {
                stats = adminExecute(admin -> admin.examineConsumeStats(groupName));
            }
            if (stats == null) {
                return;
            }
            snapshot.set(new GroupLiveSnapshot(instances, onlineInstances, true, 0L, 0, false));
            if (stats.getOffsetTable() == null || stats.getOffsetTable().isEmpty()) {
                return;
            }
            long totalLag = 0;
            boolean lagUnknown = false;
            long newestConsumedTimestamp = 0;
            for (OffsetWrapper wrapper : stats.getOffsetTable().values()) {
                long queueDiff = resolveDiff(wrapper.getBrokerOffset(), wrapper.getConsumerOffset());
                if (queueDiff == ConsumerLagResolver.UNKNOWN) {
                    // a queue with the -1 sentinel (5.0 gRPC consumers) must not be summed
                    // away as zero lag; report the whole total as unknown instead
                    lagUnknown = true;
                } else {
                    totalLag += queueDiff;
                }
                long lastTimestamp = wrapper.getLastTimestamp();
                if (lastTimestamp > newestConsumedTimestamp) {
                    newestConsumedTimestamp = lastTimestamp;
                }
            }
            int delaySeconds = 0;
            boolean timestampAvailable = false;
            if (newestConsumedTimestamp > 0) {
                // An old last-message timestamp measures inactivity once every queue is caught up.
                long elapsedSeconds = !lagUnknown && totalLag == 0 ? 0
                        : (System.currentTimeMillis() - newestConsumedTimestamp) / 1000;
                delaySeconds = (int) Math.max(elapsedSeconds, 0);
                timestampAvailable = true;
            }
            snapshot.set(new GroupLiveSnapshot(instances, onlineInstances, true,
                    lagUnknown ? ConsumerLagResolver.UNKNOWN : totalLag, delaySeconds, timestampAvailable));
        } catch (Exception e) {
            // No consume stats (e.g. POP-only group without an offset table): keep zeros.
        }
    }

    private ProxyConsumerResolver.ConsumerConnectionResolution resolveConsumerConnection(
            String instanceId, String group) {
        try {
            ConsumerConnection connection = StringUtils.hasText(instanceId)
                    ? runtimeAdminClientResolver.execute(instanceId, admin -> admin.examineConsumerConnectionInfo(group))
                    : adminExecute(admin -> admin.examineConsumerConnectionInfo(group));
            return ProxyConsumerResolver.ConsumerConnectionResolution.available(connection);
        } catch (Exception e) {
            if (isGroupNotOnline(e)) {
                return proxyConsumerResolver == null
                        ? ProxyConsumerResolver.ConsumerConnectionResolution.available(null)
                        : proxyConsumerResolver.resolveConsumerConnectionStatus(instanceId, group);
            }
            log.debug("Consumer connection lookup unavailable for group {}: {}", group, e.getMessage());
            return ProxyConsumerResolver.ConsumerConnectionResolution.unavailable();
        }
    }

    private String normalizeMetadataScope(String instanceId) {
        return StringUtils.hasText(instanceId) ? instanceId.trim() : "";
    }

    private ConsumeType parseConsumeType(String messageModel) {
        if (!StringUtils.hasText(messageModel)) {
            return ConsumeType.CLUSTERING;
        }
        try {
            return ConsumeType.valueOf(messageModel);
        } catch (IllegalArgumentException ex) {
            log.debug("Unknown message model {}, falling back to CLUSTERING", messageModel);
            return ConsumeType.CLUSTERING;
        }
    }

    private SubscriptionMode parseSubscriptionMode(String messageModel) {
        if ("Pop".equalsIgnoreCase(messageModel)) {
            return SubscriptionMode.Pop;
        }
        return SubscriptionMode.Push;
    }

    @Override
    public List<BrokerRouteVO> getTopicRoutes(String instanceId, String name) {
        if (StringUtils.hasText(instanceId)) {
            return runtimeAdminClientResolver.execute(instanceId, admin -> getTopicRoutes(admin, name));
        }
        if (!hasAdmin()) {
            return Collections.emptyList();
        }
        return adminExecute(admin -> getTopicRoutes(admin, name));
    }

    private List<BrokerRouteVO> getTopicRoutes(MQAdminExt admin, String name) {
        try {
            TopicRouteData routeData = admin.examineTopicRouteInfo(name);
            if (routeData == null) {
                return Collections.emptyList();
            }

            Map<String, BrokerData> brokerDataMap = new HashMap<>();
            if (routeData.getBrokerDatas() != null) {
                for (BrokerData bd : routeData.getBrokerDatas()) {
                    brokerDataMap.put(bd.getBrokerName(), bd);
                }
            }

            List<BrokerRouteVO> routes = new ArrayList<>();
            if (routeData.getQueueDatas() != null) {
                // The route rows come straight off the broker's table walk; order them by
                // broker name so the route table agrees with the queue stats view on the same screen.
                List<QueueData> orderedQueueDatas = new ArrayList<>(routeData.getQueueDatas());
                orderedQueueDatas.sort(Comparator.comparing(QueueData::getBrokerName,
                        Comparator.nullsLast(Comparator.naturalOrder())));
                for (QueueData qd : orderedQueueDatas) {
                    BrokerData bd = brokerDataMap.get(qd.getBrokerName());
                    Map<Long, String> brokerAddrs = orderedBrokerAddrs(bd);
                    String masterAddr = brokerAddrs.get(MixAll.MASTER_ID);
                    int perm = qd.getPerm();

                    routes.add(BrokerRouteVO.builder()
                            .brokerName(qd.getBrokerName())
                            .brokerAddr(selectBrokerAddr(brokerAddrs))
                            .masterAddr(masterAddr)
                            .brokerAddrs(brokerAddrs)
                            .brokerIds(new ArrayList<>(brokerAddrs.keySet()))
                            .replicaCount(countReplicaAddrs(brokerAddrs))
                            .writeQueues(qd.getWriteQueueNums())
                            .readQueues(qd.getReadQueueNums())
                            .perm(mapPerm(perm))
                            .permCode(perm)
                            .readable(PermName.isReadable(perm))
                            .writable(PermName.isWriteable(perm))
                            .topicSysFlag(qd.getTopicSysFlag())
                            .build());
                }
            }
            return routes;
        } catch (Exception e) {
            if (MqResponseCodes.hasResponseCode(e, ResponseCode.TOPIC_NOT_EXIST)) {
                // A record created in the metadata database without a broker route is a
                // normal "not synced yet" state — surface an empty route list, not a 502.
                log.info("Topic {} has no broker route yet: {}", name, e.getMessage());
                return Collections.emptyList();
            }
            log.warn("Failed to get routes for topic {}: {}", name, e.getMessage());
            throw new BusinessException(502, "Failed to get routes for topic " + name + ": " + e.getMessage());
        }
    }

    private Map<Long, String> orderedBrokerAddrs(BrokerData brokerData) {
        if (brokerData == null || brokerData.getBrokerAddrs() == null
                || brokerData.getBrokerAddrs().isEmpty()) {
            return Map.of();
        }
        Map<Long, String> sorted = new LinkedHashMap<>();
        brokerData.getBrokerAddrs().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> sorted.put(entry.getKey(), entry.getValue()));
        return sorted;
    }

    private String selectBrokerAddr(Map<Long, String> brokerAddrs) {
        String masterAddr = brokerAddrs.get(MixAll.MASTER_ID);
        if (masterAddr != null) {
            return masterAddr;
        }
        return brokerAddrs.values().stream().findFirst().orElse("");
    }

    private int countReplicaAddrs(Map<Long, String> brokerAddrs) {
        return (int) brokerAddrs.keySet().stream()
                .filter(id -> !Long.valueOf(MixAll.MASTER_ID).equals(id))
                .count();
    }

    @Override
    public List<TopicConsumerVO> getTopicConsumers(String instanceId, String name) {
        return getTopicConsumersPage(instanceId, name, 1, TOPIC_CONSUMER_SCAN_LIMIT).getItems();
    }

    @Override
    public TopicConsumerPageVO getTopicConsumersPage(String instanceId, String name, int page, int pageSize) {
        if (StringUtils.hasText(instanceId)) {
            return runtimeAdminClientResolver.execute(instanceId,
                    admin -> getTopicConsumersPage(admin, name, page, pageSize));
        }
        if (!hasAdmin()) {
            return TopicConsumerPageVO.builder().items(List.of()).total(0).page(page).pageSize(pageSize).build();
        }
        return adminExecute(admin -> getTopicConsumersPage(admin, name, page, pageSize));
    }

    private TopicConsumerPageVO getTopicConsumersPage(MQAdminExt admin, String name, int page, int pageSize) {
        try {
            // Ask the broker who consumes this topic instead of scanning every subscription
            // group, which floods the result with system groups.
            GroupList groupList = admin.queryTopicConsumeByWho(name);
            Set<String> subscribingGroups = new HashSet<>();
            if (groupList != null && groupList.getGroupList() != null) {
                for (String group : groupList.getGroupList()) {
                    if (!isSystemConsumerGroup(group)) {
                        subscribingGroups.add(group);
                    }
                }
            }

            List<String> sortedGroups = new ArrayList<>(subscribingGroups);
            sortedGroups.sort(String::compareToIgnoreCase);
            int total = sortedGroups.size();
            long offset = Pagination.pageOffset(page, pageSize);
            int from = (int) Math.min(offset, total);
            int to = from + (int) Math.min(pageSize, total - from);
            List<TopicConsumerVO> consumers = new ArrayList<>();
            for (String group : sortedGroups.subList(from, to)) {
                try {
                    ConsumeStats stats = admin.examineConsumeStats(group, name);
                    long diffTotal = 0;
                    double consumeTps = 0;
                    if (stats != null && stats.getOffsetTable() != null) {
                        for (Map.Entry<MessageQueue, OffsetWrapper> entry : stats.getOffsetTable().entrySet()) {
                            OffsetWrapper ow = entry.getValue();
                            long queueDiff = resolveDiff(ow.getBrokerOffset(), ow.getConsumerOffset());
                            if (queueDiff == ConsumerLagResolver.UNKNOWN) {
                                diffTotal = ConsumerLagResolver.UNKNOWN;
                                break;
                            }
                            diffTotal += queueDiff;
                        }
                        consumeTps = stats.getConsumeTps();
                    }

                    ConsumeType consumeType = ConsumeType.CLUSTERING;
                    String messageModel = "CLUSTERING";
                    try {
                        ConsumerConnection conn = admin.examineConsumerConnectionInfo(group);
                        if (conn != null && conn.getMessageModel() != null) {
                            messageModel = conn.getMessageModel().name();
                            consumeType = parseConsumeType(messageModel);
                        }
                    } catch (Exception ignored) {
                        // group may be offline
                        log.debug("Skipping consumer connection info for group {}: {}", group, ignored.getMessage());
                    }

                    consumers.add(TopicConsumerVO.builder()
                            .group(group)
                            .consumeType(consumeType)
                            .messageModel(messageModel)
                            .consumeTps(consumeTps)
                            .diffTotal(diffTotal)
                            // Unknown lag is a sentinel, not a backlog of -1: keep the
                            // metricsAvailable flag consistent with the exception path below.
                            .metricsAvailable(diffTotal != ConsumerLagResolver.UNKNOWN)
                            .build());
                } catch (Exception ignored) {
                    // stats unavailable for this group, still list it below without numbers
                    log.debug("Skipping consume stats for group {}: {}", group, ignored.getMessage());
                    consumers.add(TopicConsumerVO.builder()
                            .group(group)
                            .consumeType(ConsumeType.CLUSTERING)
                            .messageModel("CLUSTERING")
                            .consumeTps(0)
                            .diffTotal(0)
                            .metricsAvailable(false)
                            .build());
                }
            }
            return TopicConsumerPageVO.builder()
                    .items(consumers)
                    .total(total)
                    .page(page)
                    .pageSize(pageSize)
                    .build();
        } catch (Exception e) {
            if (MqResponseCodes.hasResponseCode(e, ResponseCode.TOPIC_NOT_EXIST)) {
                // Same as routes: a metadata record without a broker route is a normal
                // "not synced yet" state, so the consumer page comes back empty.
                log.info("Topic {} has no broker route yet: {}", name, e.getMessage());
                return TopicConsumerPageVO.builder()
                        .items(List.of())
                        .total(0)
                        .page(page)
                        .pageSize(pageSize)
                        .build();
            }
            log.warn("Failed to get consumers for topic {}: {}", name, e.getMessage());
            throw new BusinessException(502, "Failed to get consumers for topic " + name + ": " + e.getMessage());
        }
    }

    private boolean isSystemConsumerGroup(String group) {
        return SystemGroupFilter.isSystem(group);
    }

    @Override
    public List<QueueProgressVO> getGroupProgress(String instanceId, String name) {
        if (StringUtils.hasText(instanceId)) {
            return runtimeAdminClientResolver.execute(instanceId, admin -> getGroupProgress(admin, name));
        }
        if (!hasAdmin()) {
            return Collections.emptyList();
        }
        return adminExecute(admin -> getGroupProgress(admin, name));
    }

    private List<QueueProgressVO> getGroupProgress(MQAdminExt admin, String name) {
        try {
            // Reads do not create retry topics; a missing route is treated as an empty business state.
            ConsumeStats stats = admin.examineConsumeStats(name);
            if (stats == null || stats.getOffsetTable() == null) {
                return Collections.emptyList();
            }

            List<QueueProgressVO> progress = new ArrayList<>();
            for (Map.Entry<MessageQueue, OffsetWrapper> entry : stats.getOffsetTable().entrySet()) {
                MessageQueue mq = entry.getKey();
                OffsetWrapper ow = entry.getValue();
                long diff = resolveDiff(ow.getBrokerOffset(), ow.getConsumerOffset());

                progress.add(QueueProgressVO.builder()
                        .topic(mq.getTopic())
                        .broker(mq.getBrokerName())
                        .queueId(mq.getQueueId())
                        .brokerOffset(ow.getBrokerOffset())
                        .consumerOffset(ow.getConsumerOffset())
                        .diffTotal(diff)
                        .build());
            }

            progress.sort(Comparator.comparing(QueueProgressVO::getBroker, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(QueueProgressVO::getBroker)
                    .thenComparing(QueueProgressVO::getTopic, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(QueueProgressVO::getTopic)
                    .thenComparingInt(QueueProgressVO::getQueueId));
            return progress;
        } catch (Exception e) {
            if (isGroupNotOnline(e)) {
                // The group has no consume stats on the broker (consumer not online);
                // that is a business state, not a connectivity failure.
                log.info("Consumer group {} not online, no consume stats: {}", name, e.getMessage());
                return Collections.emptyList();
            }
            log.warn("Failed to get progress for group {}: {}", name, e.getMessage());
            throw new BusinessException(502, "Failed to get progress for group " + name + ": " + e.getMessage());
        }
    }

    @Override
    public List<SubscriptionEntryVO> getGroupSubscriptions(String instanceId, String name) {
        if (StringUtils.hasText(instanceId)) {
            return runtimeAdminClientResolver.execute(instanceId,
                    admin -> getGroupSubscriptions(admin, instanceId, name));
        }
        if (!hasAdmin()) {
            return Collections.emptyList();
        }
        return adminExecute(admin -> getGroupSubscriptions(admin, null, name));
    }

    private List<SubscriptionEntryVO> getGroupSubscriptions(MQAdminExt admin, String instanceId, String name) {
        try {
            // Reads do not create retry topics; a missing route is treated as an empty business state.
            ConsumerConnection conn = admin.examineConsumerConnectionInfo(name);
            if (conn == null || conn.getSubscriptionTable() == null) {
                return Collections.emptyList();
            }

            return toSubscriptionEntries(conn, conn.getConnectionSet() != null && !conn.getConnectionSet().isEmpty());
        } catch (Exception e) {
            if (isGroupNotOnline(e)) {
                // Consumers connected through a proxy never register with the broker, so the
                // broker reports the group as offline; the proxy's client manager still knows
                // them, so fall back to it before surfacing an empty subscription list.
                log.info("Consumer group {} not online on broker (likely proxy-connected): {}",
                        name, e.getMessage());
                List<SubscriptionEntryVO> viaProxy = subscriptionsViaProxy(instanceId, name);
                if (!viaProxy.isEmpty()) {
                    return viaProxy;
                }
                return Collections.emptyList();
            }
            log.warn("Failed to get subscriptions for group {}: {}", name, e.getMessage());
            throw new BusinessException(502,
                    "Failed to get subscriptions for group " + name + ": " + e.getMessage());
        }
    }

    private List<SubscriptionEntryVO> subscriptionsViaProxy(String instanceId, String group) {
        if (proxyConsumerResolver == null) {
            return Collections.emptyList();
        }
        ConsumerConnection conn = proxyConsumerResolver.resolveConsumerConnection(instanceId, group);
        if (conn == null || conn.getSubscriptionTable() == null) {
            return Collections.emptyList();
        }
        return toSubscriptionEntries(conn, conn.getConnectionSet() != null && !conn.getConnectionSet().isEmpty());
    }

    private List<SubscriptionEntryVO> toSubscriptionEntries(ConsumerConnection conn, boolean anyClientOnline) {
        List<SubscriptionEntryVO> subscriptions = new ArrayList<>();
        for (Map.Entry<String, SubscriptionData> entry : conn.getSubscriptionTable().entrySet()) {
            SubscriptionData sd = entry.getValue();
            subscriptions.add(SubscriptionEntryVO.builder()
                    .topic(sd.getTopic())
                    .expression(sd.getSubString())
                    .type(sd.getExpressionType())
                    .filterMode(SubscriptionFilterModes.fromExpressionType(sd.getExpressionType()))
                    // The broker/proxy expose the group's merged subscription set only; with at
                    // least one client connected that merged view is the consistent observable
                    // state. Without connections the consistency status stays unknown (null).
                    .consistency(anyClientOnline ? "consistent" : null)
                    .build());
        }
        return subscriptions;
    }

    private boolean isGroupNotOnline(Exception e) {
        if (MqResponseCodes.hasResponseCode(e, ResponseCode.TOPIC_NOT_EXIST)) {
            return true;
        }
        if (e instanceof org.apache.rocketmq.client.exception.MQBrokerException brokerException) {
            return brokerException.getResponseCode()
                    == org.apache.rocketmq.remoting.protocol.ResponseCode.CONSUMER_NOT_ONLINE;
        }
        // rocketmq-tools grades these business states as MQClientException, so the typed code
        // only survives in the message text: examineConsumerConnectionInfo throws
        // CONSUMER_NOT_ONLINE for a group whose clients all disconnected, and
        // examineConsumeStats throws BROADCAST_CONSUMPTION for a broadcast group with an
        // empty offset table. Both mean "no live data", not a connectivity failure
        // (same grading as RocketMQClientProvider.isGroupConnectionAbsent).
        if (MqResponseCodes.hasResponseCode(e,
                org.apache.rocketmq.remoting.protocol.ResponseCode.CONSUMER_NOT_ONLINE,
                org.apache.rocketmq.remoting.protocol.ResponseCode.BROADCAST_CONSUMPTION)) {
            return true;
        }
        String message = e.getMessage();
        return message != null && (message.contains("not online")
                || message.contains("Not found the consumer group connection"));
    }

    // ── Helper methods ──────────────────────────────────────────────────

    /**
     * Resolves the lag for a single queue without clamping the broker's {@code -1} "unknown"
     * sentinel to zero. A negative raw diff (typical for RocketMQ 5.0 gRPC consumers) is passed
     * through {@link ConsumerLagResolver} so the unknown state stays visible.
     */
    private long resolveDiff(long brokerOffset, long consumerOffset) {
        return ConsumerLagResolver.resolve(brokerOffset - consumerOffset, proxyStatsProvider);
    }

    private boolean isSystemTopic(String topicName, Set<String> brokerNames) {
        return SystemTopicFilter.isSystem(topicName, brokerNames);
    }

    private TopicPerm mapPerm(int perm) {
        if (PermName.isReadable(perm)) {
            return PermName.isWriteable(perm) ? TopicPerm.RW : TopicPerm.RO;
        }
        if (PermName.isWriteable(perm)) {
            return TopicPerm.WO;
        }
        // TopicPerm has no inaccessible value; retain the historical fallback for invalid masks.
        return TopicPerm.RW;
    }
}

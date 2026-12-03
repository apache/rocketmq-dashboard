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

package org.apache.rocketmq.studio.instance.acl;

import org.apache.rocketmq.studio.common.domain.PageResult;
import org.apache.rocketmq.studio.common.exception.BusinessException;
import org.apache.rocketmq.studio.audit.OperationAuditService;
import org.apache.rocketmq.studio.model.Acl2PolicyContext;
import org.apache.rocketmq.studio.common.domain.enums.InstanceType;
import org.apache.rocketmq.studio.common.domain.enums.InstanceVendor;
import org.apache.rocketmq.studio.cluster.broker.BrokerVO;
import org.apache.rocketmq.studio.cluster.broker.ClusterProvider;
import org.apache.rocketmq.studio.cluster.broker.MqAdminExtFactory;
import org.apache.rocketmq.studio.cluster.broker.RuntimeAdminClientResolver;
import org.apache.rocketmq.client.exception.MQBrokerException;
import org.apache.rocketmq.remoting.protocol.body.AclInfo;
import org.apache.rocketmq.remoting.protocol.body.ClusterInfo;
import org.apache.rocketmq.remoting.protocol.route.BrokerData;
import org.apache.rocketmq.tools.admin.DefaultMQAdminExt;
import org.apache.rocketmq.studio.instance.InstanceResolver;
import org.apache.rocketmq.studio.instance.InstanceVO;
import org.apache.rocketmq.studio.provider.tencent.TencentAclService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.TimeZone;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AclServiceTest {

    @Mock
    private AclRepository aclRepository;

    @Mock
    private OperationAuditService operationAuditService;

    @Mock
    private InstanceResolver instanceResolver;

    @Mock
    private TencentAclService tencentAclService;

    @Mock
    private ClusterProvider clusterProvider;

    @Mock
    private RuntimeAdminClientResolver runtimeAdminClientResolver;

    @InjectMocks
    private AclService aclService;

    private AclUserVO existingUser;

    @BeforeEach
    void setUp() {
        existingUser = AclUserVO.builder()
                .id(1L)
                .username("orders")
                .accessKey("access-key-123456")
                .secretKey("secret-key-987654")
                .admin(false)
                .clusters(List.of("cluster-a"))
                .build();
    }

    @Test
    void listRulesShouldReturnRulesFromRepository() {
        List<AclRuleVO> rules = List.of(
                AclRuleVO.builder().principal("user1").resource("topic-1").decision("ALLOW").build(),
                AclRuleVO.builder().principal("user2").resource("topic-2").decision("DENY").build()
        );
        when(aclRepository.findRulePage("user1", "topic", "cluster", "ALLOW", null, 2, 5))
                .thenReturn(PageResult.of(rules, 12, 2, 5));

        PageResult<AclRuleVO> result = aclService.listRules("user1", "topic", "cluster",
                "ALLOW", null, 2, 5);

        assertThat(result.getItems()).hasSize(2);
        assertThat(result.getItems().get(0).getPrincipal()).isEqualTo("user1");
        assertThat(result.getTotal()).isEqualTo(12);
        verify(aclRepository).findRulePage("user1", "topic", "cluster", "ALLOW", null, 2, 5);
    }

    @Test
    void listRulesShouldForwardTheAclVersionFilterToTheRepositoryTest() {
        when(aclRepository.findRulePage(null, null, null, null, "1.0", 1, 20))
                .thenReturn(PageResult.of(List.of(
                        AclRuleVO.builder().principal("user1").aclVersion("1.0").build()), 1, 1, 20));

        PageResult<AclRuleVO> result = aclService.listRules(null, null, null, null, "1.0",
                null, 1, 20);

        assertThat(result.getItems()).hasSize(1);
        verify(aclRepository).findRulePage(null, null, null, null, "1.0", 1, 20);
    }

    @Test
    void listRulesShouldFilterTencentRulesByAclVersionTest() {
        InstanceVO instance = InstanceVO.builder()
                .name("tencent-instance")
                .vendor(InstanceVendor.TENCENT)
                .type(InstanceType.CLOUD)
                .build();
        when(instanceResolver.findByIdentifier("tencent-instance")).thenReturn(Optional.of(instance));
        when(tencentAclService.listRules("tencent-instance", null)).thenReturn(List.of(
                AclRuleVO.builder().principal("role-legacy").aclVersion("1.0").build(),
                AclRuleVO.builder().principal("role-acl2").aclVersion("2.0").build()));

        PageResult<AclRuleVO> result = aclService.listRules(null, null, null, null, "2.0",
                "tencent-instance", 1, 20);

        assertThat(result.getItems()).extracting(AclRuleVO::getPrincipal).containsExactly("role-acl2");
        assertThat(result.getTotal()).isEqualTo(1);
    }

    @Test
    void capabilitiesShouldDescribeApacheRemoteReadSupport() {
        InstanceVO instance = InstanceVO.builder()
                .name("instance-1")
                .vendor(InstanceVendor.APACHE)
                .type(InstanceType.DIRECT)
                .build();
        instance.setId(1L);
        when(instanceResolver.findByIdentifier("instance-1")).thenReturn(Optional.of(instance));

        AclCapabilitiesVO capabilities = aclService.capabilities("instance-1");

        assertThat(capabilities.instanceId()).isEqualTo(1L);
        assertThat(capabilities.vendor()).isEqualTo(InstanceVendor.APACHE);
        assertThat(capabilities.instanceType()).isEqualTo(InstanceType.DIRECT);
        assertThat(capabilities.stateSource()).isEqualTo("APACHE_ACL2");
        assertThat(capabilities.remoteReadSupported()).isTrue();
        assertThat(capabilities.remoteWriteSupported()).isFalse();
    }

    @Test
    void capabilitiesShouldRejectUnknownInstance() {
        when(instanceResolver.findByIdentifier("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> aclService.capabilities("missing"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Instance not found: missing");
    }

    @Test
    void listRulesShouldPassNullFilters() {
        when(aclRepository.findRulePage(null, null, null, null, null, 1, 20))
                .thenReturn(PageResult.empty(1, 20));

        PageResult<AclRuleVO> result = aclService.listRules(null, null, null, null, null,
                null, null);

        assertThat(result.getItems()).isEmpty();
        verify(aclRepository).findRulePage(null, null, null, null, null, 1, 20);
    }

    @Test
    void listRulesShouldRejectInvalidPaginationBeforeQueryingRules() {
        assertThatThrownBy(() -> aclService.listRules(null, null, null, null, null,
                0, 20))
                .isInstanceOf(BusinessException.class)
                .hasMessage("page must be >= 1 and pageSize must be between 1 and 100")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(400));
        assertThatThrownBy(() -> aclService.listRules(null, null, null, null, null,
                1, 0))
                .isInstanceOf(BusinessException.class)
                .hasMessage("page must be >= 1 and pageSize must be between 1 and 100");
        assertThatThrownBy(() -> aclService.listRules(null, null, null, null, null,
                1, 101))
                .isInstanceOf(BusinessException.class)
                .hasMessage("page must be >= 1 and pageSize must be between 1 and 100");

        verifyNoInteractions(aclRepository);
    }

    @Test
    void listRulesShouldAcceptTheMaximumPageSizeForApacheRules() {
        when(aclRepository.findRulePage(null, null, null, null, null, 1, 100))
                .thenReturn(PageResult.empty(1, 100));

        aclService.listRules(null, null, null, null, null, 1, 100);

        verify(aclRepository).findRulePage(null, null, null, null, null, 1, 100);
    }

    @Test
    void listRulesShouldRejectInvalidPaginationBeforeTencentRuleDiscovery() {
        assertThatThrownBy(() -> aclService.listRules(null, null, null, null,
                "tencent-instance", 1, 101))
                .isInstanceOf(BusinessException.class)
                .hasMessage("page must be >= 1 and pageSize must be between 1 and 100");

        verifyNoInteractions(instanceResolver);
        verifyNoInteractions(tencentAclService);
    }

    @Test
    void pageUsersShouldUseDatabasePaginationForApacheUsers() {
        AclUserVO user = AclUserVO.builder()
                .id(1L)
                .username("orders")
                .accessKey("access-key-123456")
                .secretKey("secret-key-987654")
                .admin(false)
                .clusters(List.of("cluster-a"))
                .gmtCreate(LocalDateTime.now())
                .build();
        when(aclRepository.findUserPage("orders", 2, 20))
                .thenReturn(PageResult.of(List.of(user), 21, 2, 20));

        PageResult<AclUserVO> result = aclService.pageUsers(null, 2, 20, " orders ");

        assertThat(result.getItems()).singleElement().satisfies(listed -> {
            assertThat(listed.getUsername()).isEqualTo("orders");
            assertThat(listed.getAccessKey()).isEqualTo("acce****3456");
            assertThat(listed.getSecretKey()).isEqualTo("secr****7654");
        });
        assertThat(result.getTotal()).isEqualTo(21);
        verify(aclRepository).findUserPage("orders", 2, 20);
        verify(aclRepository, never()).findUsers();
        verifyNoInteractions(instanceResolver, tencentAclService);
    }

    @Test
    void listRulesShouldReturnEmptyPageWhenTencentPageOffsetExceedsIntegerRange() {
        InstanceVO instance = InstanceVO.builder()
                .name("tencent-instance")
                .vendor(InstanceVendor.TENCENT)
                .type(InstanceType.CLOUD)
                .build();
        when(instanceResolver.findByIdentifier("tencent-instance")).thenReturn(Optional.of(instance));
        when(tencentAclService.listRules("tencent-instance", null)).thenReturn(List.of(
                AclRuleVO.builder().principal("role-a").resource("topic-a").build()));

        PageResult<AclRuleVO> result = aclService.listRules(null, null, null, null,
                "tencent-instance", Integer.MAX_VALUE, 100);

        assertThat(result.getItems()).isEmpty();
        assertThat(result.getTotal()).isEqualTo(1);
        assertThat(result.getPage()).isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    void createRuleShouldSetIdAndTimestamp() {
        AclRuleVO input = AclRuleVO.builder()
                .principal("user1")
                .resource("topic-1")
                .resourceType("TOPIC")
                .decision("ALLOW")
                .build();

        when(aclRepository.saveRule(any(AclRuleVO.class))).thenAnswer(invocation -> {
            AclRuleVO rule = invocation.getArgument(0);
            if (rule.getId() == null) {
                rule.setId(1L);
            }
            return rule;
        });

        AclRuleVO result = aclService.createRule(input, null);

        assertThat(result.getId()).isNotNull();
        assertThat(result.getGmtCreate()).isNotNull();
        assertThat(result.getPrincipal()).isEqualTo("user1");
        assertThat(result.getResource()).isEqualTo("topic-1");
        verify(aclRepository).saveRule(any(AclRuleVO.class));
        verify(operationAuditService).record(eq("CREATE_ACL_RULE"), eq("ACL_RULE"), eq("1"), eq(null),
                eq("principal=user1"), eq("SUCCESS"), eq(null));
    }

    @Test
    void deleteRuleShouldDelegateToRepository() {
        when(aclRepository.deleteRule(1L)).thenReturn(true);
        aclService.deleteRule("1", null);

        verify(aclRepository).deleteRule(1L);
        verify(operationAuditService).record(eq("DELETE_ACL_RULE"), eq("ACL_RULE"), eq("1"), eq(null),
                eq(null), eq("SUCCESS"), eq(null));
    }

    @Test
    void updateRuleShouldRequireId() {
        AclRuleVO input = AclRuleVO.builder()
                .principal("user1")
                .resource("topic-1")
                .build();

        assertThatThrownBy(() -> aclService.updateRule(input, null))
                .hasMessage("ACL rule id is required");
    }

    @Test
    void updateRuleShouldReplaceExistingRule() {
        LocalDateTime createdAt = LocalDateTime.of(2026, 1, 1, 0, 0);
        AclRuleVO input = AclRuleVO.builder()
                .id(1L)
                .principal("user1")
                .resource("topic-1")
                .decision("DENY")
                .gmtCreate(createdAt)
                .build();

        when(aclRepository.replaceRule(input)).thenReturn(Optional.of(input));

        AclRuleVO result = aclService.updateRule(input, null);

        assertThat(result.getId()).isEqualTo(1L);
        assertThat(result.getGmtCreate()).isEqualTo(createdAt);
        assertThat(result.getDecision()).isEqualTo("DENY");
        verify(aclRepository).replaceRule(input);
        verify(aclRepository, never()).saveRule(any(AclRuleVO.class));
        verify(operationAuditService).record(eq("UPDATE_ACL_RULE"), eq("ACL_RULE"), eq("1"), eq(null),
                eq("principal=user1"), eq("SUCCESS"), eq(null));
    }

    @Test
    void updateRuleShouldRejectUnknownIdInsteadOfCreatingRule() {
        when(aclRepository.replaceRule(any(AclRuleVO.class))).thenReturn(Optional.empty());
        when(aclRepository.findRulePage(null, null, null, null, null, 1, 20))
                .thenReturn(PageResult.empty(1, 20));
        AclRuleVO update = AclRuleVO.builder()
                .id(999L)
                .principal("orders")
                .resource("orders-topic")
                .decision("DENY")
                .build();

        assertThatThrownBy(() -> aclService.updateRule(update, null))
                .isInstanceOf(BusinessException.class)
                .hasMessage("ACL rule not found: 999")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(404));
        assertThat(aclService.listRules(null, null, null, null, null, 1, 20).getItems()).isEmpty();
        verify(aclRepository, never()).saveRule(any(AclRuleVO.class));
    }

    @Test
    void updateRuleShouldPreserveStoredCreationTimestamp() {
        java.util.concurrent.atomic.AtomicReference<AclRuleVO> stored = new java.util.concurrent.atomic.AtomicReference<>();
        when(aclRepository.saveRule(any(AclRuleVO.class))).thenAnswer(invocation -> {
            AclRuleVO rule = invocation.getArgument(0);
            if (rule.getId() == null) {
                rule.setId(1L);
            }
            stored.set(rule);
            return rule;
        });
        when(aclRepository.replaceRule(any(AclRuleVO.class))).thenAnswer(invocation -> {
            AclRuleVO rule = invocation.getArgument(0);
            // Repository contract: keep the original creation timestamp on replace.
            return Optional.of(AclRuleVO.builder()
                    .id(rule.getId())
                    .principal(rule.getPrincipal())
                    .resource(rule.getResource())
                    .resourceType(rule.getResourceType())
                    .resourcePattern(rule.getResourcePattern())
                    .actions(rule.getActions())
                    .decision(rule.getDecision())
                    .scope(rule.getScope())
                    .aclVersion(rule.getAclVersion())
                    .gmtCreate(stored.get().getGmtCreate())
                    .build());
        });
        AclRuleVO created = aclService.createRule(AclRuleVO.builder()
                .principal("orders")
                .resource("orders-topic")
                .decision("ALLOW")
                .build(), null);
        LocalDateTime originalCreatedAt = created.getGmtCreate();

        LocalDateTime clientCreatedAt = originalCreatedAt.plusDays(1);
        AclRuleVO update = AclRuleVO.builder()
                .id(created.getId())
                .principal("orders")
                .resource("orders-topic")
                .decision("DENY")
                .gmtCreate(clientCreatedAt)
                .build();

        AclRuleVO updated = aclService.updateRule(update, null);

        assertThat(updated.getGmtCreate()).isEqualTo(originalCreatedAt);
        assertThat(updated.getDecision()).isEqualTo("DENY");
        assertThat(update.getGmtCreate()).isEqualTo(clientCreatedAt);
    }

    @Test
    void listUsersShouldMaskCredentialsWithoutChangingStoredUsers() {
        List<AclUserVO> users = List.of(
                AclUserVO.builder()
                        .username("admin")
                        .accessKey("access-key-123456")
                        .secretKey("secret-key-987654")
                        .admin(true)
                        .build(),
                AclUserVO.builder()
                        .username("reader")
                        .accessKey("access-key-654321")
                        .secretKey("secret-key-456789")
                        .admin(false)
                        .build()
        );
        when(aclRepository.findUsers()).thenReturn(users);

        List<AclUserVO> result = aclService.listUsers(null);

        assertThat(result).hasSize(2);
        assertThat(result.get(0).getUsername()).isEqualTo("admin");
        assertThat(result.get(0).getAccessKey()).isEqualTo("acce****3456");
        assertThat(result.get(0).getSecretKey()).isEqualTo("secr****7654");
        assertThat(users.get(0).getAccessKey()).isEqualTo("access-key-123456");
        assertThat(users.get(0).getSecretKey()).isEqualTo("secret-key-987654");
        verify(aclRepository).findUsers();
    }

    @Test
    void listUsersShouldApplyKeywordToTheUnpagedDirectory() {
        when(aclRepository.findUsers()).thenReturn(List.of(
                AclUserVO.builder().username("orders-admin").accessKey("ak-orders").build(),
                AclUserVO.builder().username("billing-reader").accessKey("ak-billing").build()));

        List<AclUserVO> result = aclService.listUsers(null, " BILLING ");

        assertThat(result).singleElement().satisfies(user ->
                assertThat(user.getUsername()).isEqualTo("billing-reader"));
        verify(aclRepository).findUsers();
    }

    @Test
    void listUsersShouldSerializeGmtCreateAsUtcWallTimeTest() {
        // gmtCreate is stored as a zone-less server-local wall clock and the page renders it in
        // the viewer's zone, so the wire carries UTC — the same convention the audit page uses.
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            AclUserVO stored = AclUserVO.builder()
                    .username("orders")
                    .accessKey("access-key-123456")
                    .secretKey("secret-key-987654")
                    .gmtCreate(LocalDateTime.of(2026, 7, 23, 10, 0, 0))
                    .build();
            when(aclRepository.findUsers()).thenReturn(List.of(stored));

            List<AclUserVO> result = aclService.listUsers(null);

            assertThat(result.get(0).getGmtCreate())
                    .isEqualTo(LocalDateTime.of(2026, 7, 23, 2, 0, 0));
            // The stored row itself keeps the server-local base.
            assertThat(stored.getGmtCreate()).isEqualTo(LocalDateTime.of(2026, 7, 23, 10, 0, 0));
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    void listRulesShouldSerializeGmtCreateAsUtcWallTimeTest() {
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            AclRuleVO stored = AclRuleVO.builder()
                    .principal("user1")
                    .resource("topic-1")
                    .decision("ALLOW")
                    .gmtCreate(LocalDateTime.of(2026, 7, 23, 10, 0, 0))
                    .build();
            when(aclRepository.findRulePage(null, null, null, null, null, 1, 20))
                    .thenReturn(PageResult.of(List.of(stored), 1, 1, 20));

            PageResult<AclRuleVO> result = aclService.listRules(null, null, null, null, null,
                    null, null);

            assertThat(result.getItems().get(0).getGmtCreate())
                    .isEqualTo(LocalDateTime.of(2026, 7, 23, 2, 0, 0));
            assertThat(stored.getGmtCreate()).isEqualTo(LocalDateTime.of(2026, 7, 23, 10, 0, 0));
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    void listRulesShouldSerializeTencentGmtCreateAsUtcWallTimeTest() {
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            InstanceVO instance = InstanceVO.builder()
                    .name("tencent-instance")
                    .vendor(InstanceVendor.TENCENT)
                    .type(InstanceType.CLOUD)
                    .build();
            when(instanceResolver.findByIdentifier("tencent-instance")).thenReturn(Optional.of(instance));
            AclRuleVO stored = AclRuleVO.builder()
                    .principal("role-a")
                    .resource("topic-a")
                    .gmtCreate(LocalDateTime.of(2026, 7, 23, 10, 0, 0))
                    .build();
            when(tencentAclService.listRules("tencent-instance", null)).thenReturn(List.of(stored));

            PageResult<AclRuleVO> result = aclService.listRules(null, null, null, null,
                    "tencent-instance", 1, 20);

            assertThat(result.getItems().get(0).getGmtCreate())
                    .isEqualTo(LocalDateTime.of(2026, 7, 23, 2, 0, 0));
            assertThat(stored.getGmtCreate()).isEqualTo(LocalDateTime.of(2026, 7, 23, 10, 0, 0));
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    void getRuleShouldSerializeTheStoredCreationStampAsUtcWallTimeTest() {
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            AclRuleVO stored = AclRuleVO.builder()
                    .principal("user1")
                    .resource("topic-1")
                    .decision("ALLOW")
                    .gmtCreate(LocalDateTime.of(2026, 7, 23, 10, 0, 0))
                    .build();
            stored.setId(7L);
            when(aclRepository.findRuleById(7L)).thenReturn(Optional.of(stored));

            AclRuleVO result = aclService.getRule("7", null);

            assertThat(result.getGmtCreate()).isEqualTo(LocalDateTime.of(2026, 7, 23, 2, 0, 0));
            assertThat(stored.getGmtCreate()).isEqualTo(LocalDateTime.of(2026, 7, 23, 10, 0, 0));
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    void pageUsersShouldMaskAndSerializeGmtCreateAsUtcWallTimeTest() {
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            AclUserVO stored = AclUserVO.builder()
                    .id(11L)
                    .username("orders")
                    .accessKey("access-key-123456")
                    .secretKey("secret-key-987654")
                    .gmtCreate(LocalDateTime.of(2026, 7, 23, 10, 0, 0))
                    .build();
            when(aclRepository.findUserPage(isNull(), eq(1), eq(20)))
                    .thenReturn(PageResult.of(List.of(stored), 1, 1, 20));

            PageResult<AclUserVO> result = aclService.pageUsers(null, 1, 20, null);

            assertThat(result.getItems().get(0).getGmtCreate())
                    .isEqualTo(LocalDateTime.of(2026, 7, 23, 2, 0, 0));
            assertThat(result.getItems().get(0).getAccessKey()).isEqualTo("acce****3456");
            assertThat(stored.getGmtCreate()).isEqualTo(LocalDateTime.of(2026, 7, 23, 10, 0, 0));
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    void listUsersShouldSerializeTencentGmtCreateAsUtcWallTimeTest() {
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            InstanceVO instance = InstanceVO.builder()
                    .name("tencent-instance")
                    .vendor(InstanceVendor.TENCENT)
                    .type(InstanceType.CLOUD)
                    .build();
            when(instanceResolver.findByIdentifier("tencent-instance")).thenReturn(Optional.of(instance));
            AclUserVO stored = AclUserVO.builder()
                    .username("role-user")
                    .accessKey("access-key-123456")
                    .secretKey("secret-key-987654")
                    .gmtCreate(LocalDateTime.of(2026, 7, 23, 10, 0, 0))
                    .build();
            when(tencentAclService.listUsers("tencent-instance")).thenReturn(List.of(stored));

            List<AclUserVO> result = aclService.listUsers("tencent-instance");

            assertThat(result.get(0).getGmtCreate()).isEqualTo(LocalDateTime.of(2026, 7, 23, 2, 0, 0));
            assertThat(stored.getGmtCreate()).isEqualTo(LocalDateTime.of(2026, 7, 23, 10, 0, 0));
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    void getUserCredentialsShouldKeepTheSecretRawAndShiftTheCreationStampTest() {
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            AclUserVO stored = AclUserVO.builder()
                    .id(1L)
                    .username("orders")
                    .accessKey("access-key-123456")
                    .secretKey("secret-key-987654")
                    .gmtCreate(LocalDateTime.of(2026, 7, 23, 10, 0, 0))
                    .build();
            when(aclRepository.findUserById(1L)).thenReturn(Optional.of(stored));

            AclUserVO result = aclService.getUserCredentials("1", null);

            // The reveal dialog shows the raw credentials exactly once; only the creation stamp
            // moves to the UTC wire, and the stored row keeps its server-local base.
            assertThat(result.getAccessKey()).isEqualTo("access-key-123456");
            assertThat(result.getSecretKey()).isEqualTo("secret-key-987654");
            assertThat(result.getGmtCreate()).isEqualTo(LocalDateTime.of(2026, 7, 23, 2, 0, 0));
            assertThat(stored.getGmtCreate()).isEqualTo(LocalDateTime.of(2026, 7, 23, 10, 0, 0));
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    void updateUserShouldEchoTheStoredCreationStampUnshiftedTest() {
        // The write paths echo the stored row (masked) so create and update agree: an update
        // response must not carry a UTC stamp next to a create response's server-local one.
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            AclUserVO saved = AclUserVO.builder()
                    .id(1L)
                    .username("orders")
                    .accessKey("access-key-123456")
                    .secretKey("secret-key-987654")
                    .gmtCreate(LocalDateTime.of(2026, 7, 23, 10, 0, 0))
                    .build();
            when(aclRepository.findUserById(1L)).thenReturn(Optional.of(saved));
            when(aclRepository.replaceUser(any(AclUserVO.class)))
                    .thenAnswer(invocation -> Optional.of(invocation.getArgument(0)));

            UpdateAclUserDTO command = new UpdateAclUserDTO();
            command.setId("1");
            command.setUsername("orders");
            AclUserVO result = aclService.updateUser(command, null);

            assertThat(result.getAccessKey()).isEqualTo("acce****3456");
            assertThat(result.getGmtCreate()).isEqualTo(LocalDateTime.of(2026, 7, 23, 10, 0, 0));
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @ParameterizedTest
    @MethodSource("credentialMasks")
    void listUsersShouldMaskCredentialLengthBoundaries(String credential, String expected) {
        when(aclRepository.findUsers()).thenReturn(List.of(AclUserVO.builder()
                .username("boundary")
                .accessKey(credential)
                .secretKey(credential)
                .build()));

        AclUserVO result = aclService.listUsers(null).get(0);

        assertThat(result.getAccessKey()).isEqualTo(expected);
        assertThat(result.getSecretKey()).isEqualTo(expected);
    }

    @Test
    void listUsersShouldCopyClustersWhenMaskingCredentials() {
        List<String> clusters = new java.util.ArrayList<>(List.of("cluster-a"));
        when(aclRepository.findUsers()).thenReturn(List.of(AclUserVO.builder()
                .username("admin")
                .accessKey("access-key-123456")
                .secretKey("secret-key-987654")
                .clusters(clusters)
                .build()));

        AclUserVO result = aclService.listUsers(null).get(0);

        assertThat(result.getClusters()).containsExactly("cluster-a");
        assertThatThrownBy(() -> result.getClusters().add("cluster-b"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(clusters).containsExactly("cluster-a");
    }

    static Stream<Arguments> credentialMasks() {
        return Stream.of(
                Arguments.of(null, null),
                Arguments.of("", ""),
                Arguments.of("12345678", "****"),
                Arguments.of("123456789", "****"),
                Arguments.of("1234567890123456", "****"),
                Arguments.of("access-key-123456", "acce****3456")
        );
    }

    @Test
    void createUserShouldGenerateKeysAndSetTimestamp() {
        AclUserVO input = AclUserVO.builder()
                .username("newuser")
                .admin(false)
                .build();

        when(aclRepository.saveUser(any(AclUserVO.class))).thenAnswer(invocation -> {
            AclUserVO user = invocation.getArgument(0);
            if (user.getId() == null) {
                user.setId(1L);
            }
            return user;
        });

        AclUserVO result = aclService.createUser(input, null);

        assertThat(result.getId()).isNotNull();
        assertThat(result.getAccessKey()).isNotBlank();
        assertThat(result.getSecretKey()).isNotBlank();
        assertThat(result.getAccessKey()).doesNotContain("-");
        assertThat(result.getSecretKey()).doesNotContain("-");
        assertThat(result.getGmtCreate()).isNotNull();
        assertThat(result.getUsername()).isEqualTo("newuser");
        verify(aclRepository).saveUser(any(AclUserVO.class));
        verify(operationAuditService).record(eq("CREATE_ACL_USER"), eq("ACL_USER"), eq("1"), eq(null),
                argThat(detail -> detail.equals("username=newuser, admin=false")
                        && !detail.contains(result.getAccessKey()) && !detail.contains(result.getSecretKey())),
                eq("SUCCESS"), eq(null));
    }

    @Test
    void deleteUserShouldDelegateToRepository() {
        when(aclRepository.deleteUser(1L)).thenReturn(true);
        aclService.deleteUser("1", null);

        verify(aclRepository).deleteUser(1L);
        verify(operationAuditService).record(eq("DELETE_ACL_USER"), eq("ACL_USER"), eq("1"), eq(null),
                eq(null), eq("SUCCESS"), eq(null));
    }

    @Test
    void deleteRuleShouldRejectUnknownRule() {
        when(aclRepository.deleteRule(999L)).thenReturn(false);

        assertThatThrownBy(() -> aclService.deleteRule("999", null))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(404));
    }

    @Test
    void deleteUserShouldRejectUnknownUser() {
        when(aclRepository.deleteUser(999L)).thenReturn(false);

        assertThatThrownBy(() -> aclService.deleteUser("999", null))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(404));
    }

    @Test
    void updateUserShouldRequireId() {
        UpdateAclUserDTO input = new UpdateAclUserDTO();
        input.setUsername("newuser");

        assertThatThrownBy(() -> aclService.updateUser(input, null))
                .hasMessage("ACL user id is required");
    }

    @Test
    void updateUserShouldSaveExistingUser() {
        UpdateAclUserDTO input = new UpdateAclUserDTO();
        input.setId("1");
        input.setUsername("newuser");
        input.setAdmin(true);

        ArgumentCaptor<AclUserVO> captor = ArgumentCaptor.forClass(AclUserVO.class);
        when(aclRepository.findUserById(1L)).thenReturn(Optional.of(existingUser));
        when(aclRepository.replaceUser(any(AclUserVO.class))).thenAnswer(inv -> Optional.of(inv.getArgument(0)));

        AclUserVO result = aclService.updateUser(input, null);

        assertThat(result.getId()).isEqualTo(1L);
        assertThat(result.getUsername()).isEqualTo("newuser");
        assertThat(result.getAccessKey()).isEqualTo("acce****3456");
        assertThat(result.getSecretKey()).isEqualTo("secr****7654");
        assertThat(result.isAdmin()).isTrue();
        verify(aclRepository).replaceUser(captor.capture());
        assertThat(captor.getValue().getAccessKey()).isEqualTo("access-key-123456");
        assertThat(captor.getValue().getSecretKey()).isEqualTo("secret-key-987654");
        verify(operationAuditService).record(eq("UPDATE_ACL_USER"), eq("ACL_USER"), eq("1"), eq(null),
                eq("username=newuser, admin=true"), eq("SUCCESS"), eq(null));
    }

    @Test
    void updateUserShouldKeepTheExistingWhiteRemoteAddress() {
        existingUser.setWhiteRemoteAddress("10.0.1.0/24");
        UpdateAclUserDTO input = new UpdateAclUserDTO();
        input.setId("1");
        input.setUsername("renamed");

        when(aclRepository.findUserById(1L)).thenReturn(Optional.of(existingUser));
        when(aclRepository.replaceUser(any(AclUserVO.class))).thenAnswer(inv -> Optional.of(inv.getArgument(0)));

        AclUserVO result = aclService.updateUser(input, null);

        assertThat(result.getWhiteRemoteAddress()).isEqualTo("10.0.1.0/24");
    }

    @Test
    void updateUserShouldPreserveAdminWhenNotProvided() {
        AclUserVO adminUser = AclUserVO.builder()
                .id(1L)
                .username("orders")
                .accessKey("access-key-123456")
                .secretKey("secret-key-987654")
                .admin(true)
                .clusters(List.of("cluster-a"))
                .build();
        UpdateAclUserDTO input = new UpdateAclUserDTO();
        input.setId("1");
        input.setUsername("renamed");
        // admin intentionally left null: the existing admin flag must survive the partial update.

        ArgumentCaptor<AclUserVO> captor = ArgumentCaptor.forClass(AclUserVO.class);
        when(aclRepository.findUserById(1L)).thenReturn(Optional.of(adminUser));
        when(aclRepository.replaceUser(any(AclUserVO.class))).thenAnswer(inv -> Optional.of(inv.getArgument(0)));

        AclUserVO result = aclService.updateUser(input, null);

        assertThat(result.getUsername()).isEqualTo("renamed");
        assertThat(result.isAdmin()).isTrue();
        verify(aclRepository).replaceUser(captor.capture());
        assertThat(captor.getValue().isAdmin()).isTrue();
    }

    @Test
    void getUserCredentialsShouldAuditTheRevealedSecretWithoutRecordingItTest() {
        when(aclRepository.findUserById(1L)).thenReturn(Optional.of(existingUser));

        AclUserVO revealed = aclService.getUserCredentials("1", null);

        assertThat(revealed.getSecretKey()).isEqualTo("secret-key-987654");
        verify(operationAuditService).record(eq("REVEAL_ACL_USER_CREDENTIALS"), eq("ACL_USER"), eq("1"),
                eq(null), argThat((String detail) -> !detail.contains("secret-key-987654")
                        && !detail.contains("access-key-123456")),
                eq("SUCCESS"), eq(null));
    }

    @Test
    void getUserCredentialsShouldAuditTheSecretRevealedThroughTheTencentPathTest() {
        InstanceVO tencent = InstanceVO.builder()
                .name("tencent-instance")
                .vendor(InstanceVendor.TENCENT)
                .type(InstanceType.CLOUD)
                .build();
        when(instanceResolver.findByIdentifier("tencent-instance")).thenReturn(Optional.of(tencent));
        when(tencentAclService.getUserCredentials("tencent-instance", "1")).thenReturn(existingUser);

        AclUserVO revealed = aclService.getUserCredentials("1", "tencent-instance");

        assertThat(revealed.getSecretKey()).isEqualTo("secret-key-987654");
        verify(operationAuditService).record(eq("REVEAL_ACL_USER_CREDENTIALS"), eq("ACL_USER"), eq("1"),
                eq("tencent-instance"), argThat((String detail) -> detail.contains("tencent-instance")
                        && !detail.contains("secret-key-987654")),
                eq("SUCCESS"), eq(null));
    }

    @Test
    void updateUserShouldRejectBlankUsernameWithoutSaving() {
        UpdateAclUserDTO input = new UpdateAclUserDTO();
        input.setId("1");
        input.setUsername("   ");

        when(aclRepository.findUserById(1L)).thenReturn(Optional.of(existingUser));

        assertThatThrownBy(() -> aclService.updateUser(input, null))
                .isInstanceOf(BusinessException.class)
                .hasMessage("ACL username is required")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));
        verify(aclRepository, never()).saveUser(any(AclUserVO.class));
    }

    @Test
    void updateUserShouldThrowWhenUserDoesNotExist() {
        UpdateAclUserDTO input = new UpdateAclUserDTO();
        input.setId("999");
        input.setUsername("ghost");

        when(aclRepository.findUserById(999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> aclService.updateUser(input, null))
                .isInstanceOf(BusinessException.class)
                .hasMessage("ACL user not found: 999")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(404));
        verify(aclRepository, never()).replaceUser(any(AclUserVO.class));
    }

    @Test
    void updateUserShouldRejectConcurrentDeletion() {
        UpdateAclUserDTO input = new UpdateAclUserDTO();
        input.setId("1");
        input.setUsername("renamed");
        when(aclRepository.findUserById(1L)).thenReturn(Optional.of(existingUser));
        when(aclRepository.replaceUser(any(AclUserVO.class))).thenReturn(Optional.empty());

        assertThatThrownBy(() -> aclService.updateUser(input, null))
                .isInstanceOf(BusinessException.class)
                .hasMessage("ACL user not found: 1")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(404));

        verify(operationAuditService, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void createRuleShouldRequirePrincipal() {
        AclRuleVO input = AclRuleVO.builder()
                .principal(" ")
                .resource("topic-1")
                .build();

        assertThatThrownBy(() -> aclService.createRule(input, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400))
                .hasMessage("ACL principal is required");
        verify(aclRepository, never()).saveRule(any(AclRuleVO.class));
    }

    @Test
    void createRuleShouldRequireResource() {
        AclRuleVO input = AclRuleVO.builder()
                .principal("user1")
                .resource(" ")
                .build();

        assertThatThrownBy(() -> aclService.createRule(input, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400))
                .hasMessage("ACL resource is required");
        verify(aclRepository, never()).saveRule(any(AclRuleVO.class));
    }

    @Test
    void createUserShouldRequireUsername() {
        AclUserVO input = AclUserVO.builder()
                .username(" ")
                .admin(false)
                .build();

        assertThatThrownBy(() -> aclService.createUser(input, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400))
                .hasMessage("ACL username is required");
        verify(aclRepository, never()).saveUser(any(AclUserVO.class));
    }

    @Test
    void createListUpdateShouldPreserveStoredCredentials() {
        java.util.concurrent.atomic.AtomicReference<AclUserVO> stored = new java.util.concurrent.atomic.AtomicReference<>();
        when(aclRepository.saveUser(any(AclUserVO.class))).thenAnswer(invocation -> {
            AclUserVO user = invocation.getArgument(0);
            if (user.getId() == null) {
                user.setId(1L);
            }
            stored.set(user);
            return user;
        });
        when(aclRepository.findUserById(any())).thenAnswer(invocation -> Optional.ofNullable(stored.get()));
        when(aclRepository.replaceUser(any(AclUserVO.class))).thenAnswer(invocation -> {
            AclUserVO incoming = invocation.getArgument(0);
            stored.set(incoming);
            return Optional.of(incoming);
        });
        when(aclRepository.findUsers()).thenAnswer(invocation -> List.of(stored.get()));

        AclUserVO created = aclService.createUser(AclUserVO.builder()
                .username("orders")
                .admin(false)
                .clusters(List.of("cluster-a"))
                .build(), null);
        String accessKey = created.getAccessKey();
        String secretKey = created.getSecretKey();
        AclUserVO listed = aclService.listUsers(null).get(0);

        UpdateAclUserDTO update = new UpdateAclUserDTO();
        update.setId(String.valueOf(listed.getId()));
        update.setUsername("orders-admin");
        update.setAdmin(true);
        update.setClusters(listed.getClusters());
        AclUserVO updated = aclService.updateUser(update, null);

        assertThat(listed.getAccessKey()).isNotEqualTo(accessKey);
        assertThat(listed.getSecretKey()).isNotEqualTo(secretKey);
        assertThat(updated.getAccessKey()).isEqualTo(mask(accessKey));
        assertThat(updated.getSecretKey()).isEqualTo(mask(secretKey));
        AclUserVO storedUser = stored.get();
        assertThat(storedUser.getAccessKey()).isEqualTo(accessKey);
        assertThat(storedUser.getSecretKey()).isEqualTo(secretKey);
        assertThat(storedUser.getUsername()).isEqualTo("orders-admin");
        assertThat(storedUser.isAdmin()).isTrue();
    }

    // ── Plain access / cluster config inspection (PR-7) ──────────────

    @Test
    void examineBrokerClusterAclConfigShouldRequireClusterId() {
        assertThatThrownBy(() -> aclService.examineBrokerClusterAclConfig(null))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));
        verify(aclRepository, never()).examineBrokerClusterAclConfig(any());
    }

    @Test
    void examineBrokerClusterAclConfigShouldDelegateToRepository() {
        AclClusterConfigVO expected = AclClusterConfigVO.builder()
                .clusterId("c1")
                .aclEnabled(true)
                .aclVersion("ACL 2.0")
                .accounts(List.of())
                .accountCount(0)
                .build();
        when(aclRepository.examineBrokerClusterAclConfig("c1")).thenReturn(expected);

        AclClusterConfigVO result = aclService.examineBrokerClusterAclConfig("c1");

        assertThat(result).isSameAs(expected);
        verify(aclRepository).examineBrokerClusterAclConfig("c1");
    }

    @Test
    void createAndUpdatePlainAccessConfigShouldRequireAccessKey() {
        PlainAccessConfigVO blank = PlainAccessConfigVO.builder().accessKey(" ").build();
        assertThatThrownBy(() -> aclService.createAndUpdatePlainAccessConfig(blank))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));
        verify(aclRepository, never()).createAndUpdatePlainAccessConfig(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"999.999.999.999", "10.0.0.0/8", "192.168.100-1.*", "192.168.1.{}",
        "192.168.1.0-0", "192.168.0-0.*", "192.168.1.000-000", "192.168.000-000.*",
        "2001:db8::0-0", "2001:db8::0-0:*", "2001:db8::0000-0000", "2001:db8::0000-0000:*"})
    void createAndUpdatePlainAccessConfigShouldRejectInvalidWhiteRemoteAddress(String whiteRemoteAddress) {
        PlainAccessConfigVO config = PlainAccessConfigVO.builder()
                .accessKey("ak-1")
                .whiteRemoteAddress(whiteRemoteAddress)
                .build();

        assertThatThrownBy(() -> aclService.createAndUpdatePlainAccessConfig(config))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("whiteRemoteAddress is not a valid plain ACL address expression")
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));
        verify(aclRepository, never()).createAndUpdatePlainAccessConfig(any());
        verify(operationAuditService, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"*", "192.168.*.*", "192.168.1-100.*", "192.168.1.{1,2,3}",
        "192.168.1.10,192.168.1.11", "2001:db8::1",
        "192.168.0.*", "192.168.0-1.*", "192.168.1-1.*", "192.168.1.0",
        "2001:db8::0:*", "2001:db8::0-1:*", "2001:db8::1-1:*", "2001:db8::0"})
    void createAndUpdatePlainAccessConfigShouldAcceptValidWhiteRemoteAddress(String whiteRemoteAddress) {
        PlainAccessConfigVO config = PlainAccessConfigVO.builder()
                .accessKey("ak-1")
                .whiteRemoteAddress(whiteRemoteAddress)
                .build();
        when(aclRepository.createAndUpdatePlainAccessConfig(config)).thenReturn(config);

        PlainAccessConfigVO result = aclService.createAndUpdatePlainAccessConfig(config);

        assertThat(result).isSameAs(config);
        verify(aclRepository).createAndUpdatePlainAccessConfig(config);
    }

    @Test
    void createAndUpdatePlainAccessConfigShouldNormalizeWhiteRemoteAddressBeforePersistence() {
        PlainAccessConfigVO config = PlainAccessConfigVO.builder()
                .accessKey("ak-1")
                .whiteRemoteAddress(" 192.168.1.10 ")
                .build();
        when(aclRepository.createAndUpdatePlainAccessConfig(config)).thenReturn(config);

        PlainAccessConfigVO result = aclService.createAndUpdatePlainAccessConfig(config);

        assertThat(result.getWhiteRemoteAddress()).isEqualTo("192.168.1.10");
        verify(aclRepository).createAndUpdatePlainAccessConfig(argThat(saved ->
                "192.168.1.10".equals(saved.getWhiteRemoteAddress())));
    }

    @Test
    void createAndUpdatePlainAccessConfigShouldNormalizeBlankWhiteRemoteAddressToNull() {
        PlainAccessConfigVO config = PlainAccessConfigVO.builder()
                .accessKey("ak-1")
                .whiteRemoteAddress("   ")
                .build();
        when(aclRepository.createAndUpdatePlainAccessConfig(config)).thenReturn(config);

        PlainAccessConfigVO result = aclService.createAndUpdatePlainAccessConfig(config);

        assertThat(result.getWhiteRemoteAddress()).isNull();
        verify(aclRepository).createAndUpdatePlainAccessConfig(argThat(saved ->
                saved.getWhiteRemoteAddress() == null));
    }

    @Test
    void createAndUpdatePlainAccessConfigShouldDelegateToRepository() {
        PlainAccessConfigVO config = PlainAccessConfigVO.builder()
                .accessKey("ak-1")
                .secretKey("sk-1")
                .admin(false)
                .build();
        when(aclRepository.createAndUpdatePlainAccessConfig(config)).thenReturn(config);

        PlainAccessConfigVO result = aclService.createAndUpdatePlainAccessConfig(config);

        assertThat(result).isSameAs(config);
        verify(aclRepository).createAndUpdatePlainAccessConfig(config);
    }

    @Test
    void createAndUpdatePlainAccessConfigShouldAuditWithoutSensitiveValues() {
        PlainAccessConfigVO config = PlainAccessConfigVO.builder()
                .accessKey("ak-sensitive")
                .secretKey("secret-value")
                .whiteRemoteAddress("192.168.*.*")
                .admin(true)
                .build();
        when(aclRepository.createAndUpdatePlainAccessConfig(config)).thenReturn(config);

        aclService.createAndUpdatePlainAccessConfig(config);

        verify(operationAuditService).record(eq("UPSERT_PLAIN_ACCESS_CONFIG"), eq("ACL_USER"),
                eq("ak-sensitive"), eq(null),
                argThat(detail -> detail.equals("admin=true, whiteRemoteAddressConfigured=true")
                        && !detail.contains("secret-value") && !detail.contains("192.168.*.*")),
                eq("SUCCESS"), eq(null));
    }

    @Test
    void createAndUpdatePlainAccessConfigShouldNotFailWhenAuditRecordingFails() {
        PlainAccessConfigVO config = PlainAccessConfigVO.builder()
                .accessKey("ak-1")
                .admin(false)
                .build();
        when(aclRepository.createAndUpdatePlainAccessConfig(config)).thenReturn(config);
        doThrow(new IllegalStateException("audit unavailable")).when(operationAuditService)
                .record(any(), any(), any(), any(), any(), any(), any());

        assertThatCode(() -> aclService.createAndUpdatePlainAccessConfig(config))
                .doesNotThrowAnyException();

        verify(operationAuditService).record(eq("UPSERT_PLAIN_ACCESS_CONFIG"), eq("ACL_USER"),
                eq("ak-1"), eq(null),
                eq("admin=false, whiteRemoteAddressConfigured=false"),
                eq("SUCCESS"), eq(null));
    }

    @Test
    void createRuleShouldAuditTencentRoleMutationsWithTheRoleName() {
        when(instanceResolver.findByIdentifier("tencent-1")).thenReturn(Optional.of(tencentInstance("tencent-1")));
        AclRuleVO input = AclRuleVO.builder()
                .principal("role-a")
                .resource("topic-1")
                .decision("ALLOW")
                .build();
        when(tencentAclService.createRule("tencent-1", input)).thenReturn(input);

        AclRuleVO result = aclService.createRule(input, "tencent-1");

        assertThat(result).isSameAs(input);
        verify(operationAuditService).record(eq("CREATE_ACL_RULE"), eq("ACL_RULE"), eq("role-a"), eq("tencent-1"),
                eq("principal=role-a"), eq("SUCCESS"), eq(null));
    }

    @Test
    void createRuleShouldUseTheResolvedInstanceNameForAuditTest() {
        when(instanceResolver.findByIdentifier("tencent-alias"))
                .thenReturn(Optional.of(tencentInstance("tencent-cluster")));
        AclRuleVO input = AclRuleVO.builder()
                .principal("role-a")
                .resource("topic-1")
                .decision("ALLOW")
                .build();
        when(tencentAclService.createRule("tencent-alias", input)).thenReturn(input);

        aclService.createRule(input, "tencent-alias");

        verify(operationAuditService).record(eq("CREATE_ACL_RULE"), eq("ACL_RULE"), eq("role-a"),
                eq("tencent-cluster"), eq("principal=role-a"), eq("SUCCESS"), eq(null));
    }

    @Test
    void createUserShouldAuditTheTencentRoleNameAndTheInstanceState() {
        when(instanceResolver.findByIdentifier("tencent-1")).thenReturn(Optional.of(tencentInstance("tencent-1")));
        AclUserVO input = AclUserVO.builder().username("role-b").build();
        AclUserVO created = AclUserVO.builder().username("role-b").admin(false).build();
        when(tencentAclService.createUser("tencent-1", input)).thenReturn(created);

        aclService.createUser(input, "tencent-1");

        verify(operationAuditService).record(eq("CREATE_ACL_USER"), eq("ACL_USER"), eq("role-b"), eq("tencent-1"),
                eq("username=role-b, admin=false"), eq("SUCCESS"), eq(null));
    }

    @Test
    void deleteUserShouldAuditTencentRoleDeletionWithTheInstanceState() {
        when(instanceResolver.findByIdentifier("tencent-1")).thenReturn(Optional.of(tencentInstance("tencent-1")));

        aclService.deleteUser("role-a", "tencent-1");

        verify(tencentAclService).deleteUser("tencent-1", "role-a");
        verify(operationAuditService).record(eq("DELETE_ACL_USER"), eq("ACL_USER"), eq("role-a"), eq("tencent-1"),
                eq(null), eq("SUCCESS"), eq(null));
    }

    @Test
    void updateRuleShouldAuditTheInstanceContextForApacheInstances() {
        when(instanceResolver.findByIdentifier("apache-1")).thenReturn(Optional.of(apacheInstance("apache-1")));
        AclRuleVO input = AclRuleVO.builder()
                .id(1L)
                .principal("user1")
                .resource("topic-1")
                .decision("DENY")
                .build();
        when(aclRepository.replaceRule(input)).thenReturn(Optional.of(input));

        aclService.updateRule(input, "apache-1");

        verify(operationAuditService).record(eq("UPDATE_ACL_RULE"), eq("ACL_RULE"), eq("1"), eq("apache-1"),
                eq("principal=user1"), eq("SUCCESS"), eq(null));
    }

    private String mask(String credential) {
        return credential.substring(0, 4) + "****" + credential.substring(credential.length() - 4);
    }

    @Test
    void validateAcl2PolicyShouldAcceptValidPolicy() {
        Acl2PolicyContext policy = new Acl2PolicyContext();
        policy.setPolicyName("orders-policy");
        policy.setBoundType("Topic");
        policy.setRules(List.of(Acl2PolicyContext.AuthorizationRule.defaultAllowRule("orders-*")));
        policy.setWhiteSet(List.of("192.168.1.0/24", "10.0.0.1"));

        aclService.validateAcl2Policy(policy);
    }

    @Test
    void validateAcl2PolicyShouldIgnoreTheJvmDefaultLocaleWhenNormalizingBoundType() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            Acl2PolicyContext policy = new Acl2PolicyContext();
            policy.setPolicyName("orders-policy");
            policy.setBoundType("topic");
            policy.setRules(List.of(Acl2PolicyContext.AuthorizationRule.defaultAllowRule("orders-*")));

            aclService.validateAcl2Policy(policy);
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    void validateAcl2PolicyShouldRejectNullPolicy() {
        assertThatThrownBy(() -> aclService.validateAcl2Policy(null))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));
    }

    @Test
    void validateAcl2PolicyShouldRequirePolicyName() {
        Acl2PolicyContext policy = new Acl2PolicyContext();
        policy.setBoundType("Group");
        policy.setRules(List.of(Acl2PolicyContext.AuthorizationRule.defaultAllowRule("*")));

        assertThatThrownBy(() -> aclService.validateAcl2Policy(policy))
                .isInstanceOf(BusinessException.class)
                .hasMessage("ACL 2.0 policyName is required");
    }

    @Test
    void validateAcl2PolicyShouldRejectInvalidBoundType() {
        Acl2PolicyContext policy = new Acl2PolicyContext();
        policy.setPolicyName("p");
        policy.setBoundType("NONSENSE");
        policy.setRules(List.of(Acl2PolicyContext.AuthorizationRule.defaultAllowRule("*")));

        assertThatThrownBy(() -> aclService.validateAcl2Policy(policy))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("boundType must be one of");
    }

    @Test
    void validateAcl2PolicyShouldAcceptWildcardBoundType() {
        Acl2PolicyContext policy = new Acl2PolicyContext();
        policy.setPolicyName("p");
        policy.setBoundType("*");
        policy.setRules(List.of(Acl2PolicyContext.AuthorizationRule.defaultAllowRule("*")));

        aclService.validateAcl2Policy(policy);
    }

    @Test
    void validateAcl2PolicyShouldRequireRules() {
        Acl2PolicyContext policy = new Acl2PolicyContext();
        policy.setPolicyName("p");
        policy.setBoundType("Topic");

        assertThatThrownBy(() -> aclService.validateAcl2Policy(policy))
                .isInstanceOf(BusinessException.class)
                .hasMessage("ACL 2.0 policy rules are required");
    }

    @Test
    void validateAcl2PolicyShouldAcceptZeroDotZeroWildcardInWhiteSet() {
        Acl2PolicyContext policy = new Acl2PolicyContext();
        policy.setPolicyName("p");
        policy.setBoundType("Group");
        policy.setRules(List.of(Acl2PolicyContext.AuthorizationRule.defaultAllowRule("*")));
        policy.setWhiteSet(List.of("0.0.0.0"));

        aclService.validateAcl2Policy(policy);
    }

    @Test
    void validateAcl2PolicyShouldRejectMalformedWhiteSetEntry() {
        Acl2PolicyContext policy = new Acl2PolicyContext();
        policy.setPolicyName("p");
        policy.setBoundType("Group");
        policy.setRules(List.of(Acl2PolicyContext.AuthorizationRule.defaultAllowRule("*")));
        policy.setWhiteSet(List.of("192.168.1.0/24", "not-an-ip"));

        assertThatThrownBy(() -> aclService.validateAcl2Policy(policy))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("whiteSet entry is not a valid IP/CIDR range");
    }

    // ── ACL 2.0 broker version guard (§15) ─────────────────────────────

    private InstanceVO tencentInstance(String identifier) {
        InstanceVO instance = InstanceVO.builder()
                .name(identifier)
                .vendor(InstanceVendor.TENCENT)
                .type(InstanceType.DIRECT)
                .build();
        instance.setId(2L);
        return instance;
    }

    private InstanceVO apacheInstance(String identifier) {
        InstanceVO instance = InstanceVO.builder()
                .name(identifier)
                .vendor(InstanceVendor.APACHE)
                .type(InstanceType.DIRECT)
                .build();
        instance.setId(1L);
        return instance;
    }

    @Test
    void listRulesShouldRejectOldBrokerWithUpgradeHint() {
        when(instanceResolver.findByIdentifier("apache-instance"))
                .thenReturn(Optional.of(apacheInstance("apache-instance")));
        when(clusterProvider.discoverBrokers("apache-instance", null))
                .thenReturn(List.of(BrokerVO.builder().name("broker-a").version("V5_1_0").build()));

        assertThatThrownBy(() -> aclService.listRules(null, null, null, null,
                "apache-instance", 1, 20))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("ACL 2.0 requires broker >= 5.3.0")
                .hasMessageContaining("please upgrade the broker")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(426));

        verifyNoInteractions(aclRepository);
    }

    @Test
    void createRuleShouldRejectOldBrokerWithUpgradeHint() {
        when(instanceResolver.findByIdentifier("apache-instance"))
                .thenReturn(Optional.of(apacheInstance("apache-instance")));
        when(clusterProvider.discoverBrokers("apache-instance", null))
                .thenReturn(List.of(BrokerVO.builder().name("broker-a").version("5.2.0").build()));

        AclRuleVO input = AclRuleVO.builder().principal("user1").resource("topic-1").build();

        assertThatThrownBy(() -> aclService.createRule(input, "apache-instance"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("please upgrade the broker")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(426));

        verifyNoInteractions(aclRepository);
    }

    @Test
    void listRulesShouldUseTheLowestBrokerVersionWhenSeveralBrokersExist() {
        when(instanceResolver.findByIdentifier("apache-instance"))
                .thenReturn(Optional.of(apacheInstance("apache-instance")));
        when(clusterProvider.discoverBrokers("apache-instance", null))
                .thenReturn(List.of(
                        BrokerVO.builder().name("broker-a").version("V5_3_1").build(),
                        BrokerVO.builder().name("broker-b").version("V5_2_9").build()));

        assertThatThrownBy(() -> aclService.listRules(null, null, null, null,
                "apache-instance", 1, 20))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("detected 5.2.9");
    }

    @Test
    void listRulesShouldAllowModernBrokerVersion() {
        when(instanceResolver.findByIdentifier("apache-instance"))
                .thenReturn(Optional.of(apacheInstance("apache-instance")));
        when(clusterProvider.discoverBrokers("apache-instance", null))
                .thenReturn(List.of(BrokerVO.builder().name("broker-a").version("V5_3_0").build()));
        when(aclRepository.findRulePage(null, null, null, null, null, 1, 20))
                .thenReturn(PageResult.empty(1, 20));

        PageResult<AclRuleVO> result = aclService.listRules(null, null, null, null,
                "apache-instance", 1, 20);

        assertThat(result.getItems()).isEmpty();
        verify(aclRepository).findRulePage(null, null, null, null, null, 1, 20);
    }

    @Test
    void listRulesShouldPassWhenBrokerVersionCannotBeResolved() {
        when(instanceResolver.findByIdentifier("apache-instance"))
                .thenReturn(Optional.of(apacheInstance("apache-instance")));
        when(clusterProvider.discoverBrokers("apache-instance", null))
                .thenReturn(List.of(BrokerVO.builder().name("broker-a").version(null).build()));
        when(aclRepository.findRulePage(null, null, null, null, null, 1, 20))
                .thenReturn(PageResult.empty(1, 20));

        PageResult<AclRuleVO> result = aclService.listRules(null, null, null, null,
                "apache-instance", 1, 20);

        assertThat(result.getItems()).isEmpty();
        verify(aclRepository).findRulePage(null, null, null, null, null, 1, 20);
    }

    @Test
    void listRulesShouldSkipVersionGuardForTencentInstances() {
        InstanceVO tencent = InstanceVO.builder()
                .name("tencent-instance")
                .vendor(InstanceVendor.TENCENT)
                .type(InstanceType.CLOUD)
                .build();
        when(instanceResolver.findByIdentifier("tencent-instance")).thenReturn(Optional.of(tencent));
        when(tencentAclService.listRules("tencent-instance", null)).thenReturn(List.of(
                AclRuleVO.builder().principal("role-a").resource("topic-a").build()));

        PageResult<AclRuleVO> result = aclService.listRules(null, null, null, null,
                "tencent-instance", 1, 20);

        assertThat(result.getItems()).hasSize(1);
        verify(clusterProvider, never()).discoverBrokers(any(), any());
    }

    @ParameterizedTest
    @MethodSource("brokerVersionDescriptors")
    void parseVersionShouldNormalizeBrokerVersionDescriptors(String raw, int[] expected) {
        assertThat(AclService.parseVersion(raw)).isEqualTo(expected);
    }

    private static Stream<Arguments> brokerVersionDescriptors() {
        return Stream.of(
                Arguments.of("V5_3_3", new int[] {5, 3, 3}),
                Arguments.of("5.3.0", new int[] {5, 3, 0}),
                Arguments.of("V4_9_8", new int[] {4, 9, 8}),
                Arguments.of("5.3", new int[] {5, 3, 0}),
                Arguments.of(null, null),
                Arguments.of("", null),
                Arguments.of("unknown", null));
    }

    @Test
    void pushAclToBrokerUpsertsAccountsAndPoliciesOnEveryMasterTest() throws Exception {
        AclUserVO stored = AclUserVO.builder()
                .id(7L)
                .username("orders")
                .secretKey("secret-1")
                .admin(false)
                .whiteRemoteAddress("10.0.0.0/8, 192.168.1.5")
                .build();
        when(aclRepository.findUsers()).thenReturn(List.of(stored));
        when(aclRepository.findUserById(7L)).thenReturn(Optional.of(stored));
        when(aclRepository.findRulePage("user:orders", null, null, null, null, 1, 200))
                .thenReturn(PageResult.of(List.of(
                        AclRuleVO.builder().principal("user:orders").resource("topic-a")
                                .resourceType("Topic").resourcePattern("LITERAL")
                                .actions(List.of("PUB")).decision("ALLOW").build(),
                        AclRuleVO.builder().principal("user:orders").resource("topic-")
                                .resourceType("Topic").resourcePattern("PREFIXED")
                                .actions(List.of("SUB")).decision("ALLOW").build()),
                        2, 1, 200));
        when(clusterProvider.discoverBrokers("instance-a", null)).thenReturn(List.of());

        DefaultMQAdminExt admin = mock(DefaultMQAdminExt.class);
        when(admin.examineBrokerClusterInfo()).thenReturn(clusterInfoWithMaster("10.0.0.1:10911"));
        when(admin.getUser("10.0.0.1:10911", "orders"))
                .thenThrow(new MQBrokerException(207, "no such user"));
        when(runtimeAdminClientResolver.execute(eq("instance-a"), any(MqAdminExtFactory.AdminAction.class)))
                .thenAnswer(call -> call.getArgument(1, MqAdminExtFactory.AdminAction.class).apply(admin));

        PushAclToBrokerResultVO result = aclService.pushAclToBroker("instance-a");

        assertThat(result.getPushed()).isEqualTo(1);
        assertThat(result.getFailed()).isZero();
        assertThat(result.getBrokers()).containsExactly("10.0.0.1:10911");
        PushAclToBrokerResultVO.AccountOutcome account = result.getAccounts().get(0);
        assertThat(account.getSubject()).isEqualTo("User:orders");
        assertThat(account.getPolicyCount()).isEqualTo(1);
        assertThat(account.getSkipped()).hasSize(1);
        assertThat(account.getBrokers())
                .allSatisfy(broker -> assertThat(broker.isSuccess()).isTrue());
        verify(admin).createUser(eq("10.0.0.1:10911"), argThat(info ->
                "orders".equals(info.getUsername())
                        && "secret-1".equals(info.getPassword())
                        && "Normal".equals(info.getUserType())));
        ArgumentCaptor<AclInfo> aclCaptor = ArgumentCaptor.forClass(AclInfo.class);
        verify(admin).updateAcl(eq("10.0.0.1:10911"), aclCaptor.capture());
        AclInfo pushed = aclCaptor.getValue();
        assertThat(pushed.getSubject()).isEqualTo("User:orders");
        assertThat(pushed.getPolicies()).hasSize(1);
        AclInfo.PolicyEntryInfo entry = pushed.getPolicies().get(0).getEntries().get(0);
        assertThat(entry.getResource()).isEqualTo("Topic:topic-a");
        assertThat(entry.getActions()).containsExactly("PUB");
        assertThat(entry.getDecision()).isEqualTo("ALLOW");
        assertThat(entry.getSourceIps()).containsExactly("10.0.0.0/8", "192.168.1.5");
    }

    @Test
    void pushAclToBrokerSkipsRulesWithoutAResourceTypeInsteadOfWideningThemTest() throws Exception {
        // A rule whose resourceType is absent does not say whether its resource names a topic or a
        // group. The push used to map every such rule to the ANY resource ("*"), widening a named
        // grant (e.g. "Allow SUB on topic-a") to the whole cluster on the broker, while rules with
        // an unrepresentable pattern were already skipped with a reason.
        AclUserVO stored = AclUserVO.builder()
                .id(11L)
                .username("orders")
                .secretKey("secret-4")
                .build();
        when(aclRepository.findUsers()).thenReturn(List.of(stored));
        when(aclRepository.findUserById(11L)).thenReturn(Optional.of(stored));
        when(aclRepository.findRulePage("user:orders", null, null, null, null, 1, 200))
                .thenReturn(PageResult.of(List.of(
                        AclRuleVO.builder().principal("user:orders").resource("topic-a")
                                .resourceType("Topic").resourcePattern("LITERAL")
                                .actions(List.of("PUB")).decision("ALLOW").build(),
                        AclRuleVO.builder().principal("user:orders").resource("topic-a")
                                .resourcePattern("LITERAL")
                                .actions(List.of("SUB")).decision("ALLOW").build(),
                        AclRuleVO.builder().principal("user:orders").resource("*")
                                .resourceType("Cluster").resourcePattern("LITERAL")
                                .actions(List.of("GET")).decision("ALLOW").build()),
                        3, 1, 200));
        when(clusterProvider.discoverBrokers("instance-a", null)).thenReturn(List.of());

        DefaultMQAdminExt admin = mock(DefaultMQAdminExt.class);
        when(admin.examineBrokerClusterInfo()).thenReturn(clusterInfoWithMaster("10.0.0.1:10911"));
        when(admin.getUser("10.0.0.1:10911", "orders"))
                .thenThrow(new MQBrokerException(207, "no such user"));
        when(runtimeAdminClientResolver.execute(eq("instance-a"), any(MqAdminExtFactory.AdminAction.class)))
                .thenAnswer(call -> call.getArgument(1, MqAdminExtFactory.AdminAction.class).apply(admin));

        PushAclToBrokerResultVO result = aclService.pushAclToBroker("instance-a");

        PushAclToBrokerResultVO.AccountOutcome account = result.getAccounts().get(0);
        assertThat(account.getPolicyCount()).isEqualTo(2);
        assertThat(account.getSkipped()).singleElement()
                .asString().contains("topic-a").contains("no broker ACL equivalent");
        ArgumentCaptor<AclInfo> aclCaptor = ArgumentCaptor.forClass(AclInfo.class);
        verify(admin).updateAcl(eq("10.0.0.1:10911"), aclCaptor.capture());
        assertThat(aclCaptor.getValue().getPolicies().get(0).getEntries())
                .extracting(AclInfo.PolicyEntryInfo::getResource)
                .containsExactly("Topic:topic-a", "*");
    }

    @Test
    void pushAclToBrokerReportsBrokerFailuresWithoutHidingOtherAccountsTest() throws Exception {
        AclUserVO stored = AclUserVO.builder().id(8L).username("reader").secretKey("secret-2").build();
        when(aclRepository.findUsers()).thenReturn(List.of(stored));
        when(aclRepository.findUserById(8L)).thenReturn(Optional.of(stored));
        when(aclRepository.findRulePage("user:reader", null, null, null, null, 1, 200))
                .thenReturn(PageResult.of(List.of(), 0, 1, 200));
        when(clusterProvider.discoverBrokers("instance-a", null)).thenReturn(List.of());

        DefaultMQAdminExt admin = mock(DefaultMQAdminExt.class);
        when(admin.examineBrokerClusterInfo()).thenReturn(clusterInfoWithMaster("10.0.0.1:10911"));
        doThrow(new MQBrokerException(207, "acl disabled")).when(admin)
                .createUser(eq("10.0.0.1:10911"), any());
        when(runtimeAdminClientResolver.execute(eq("instance-a"), any(MqAdminExtFactory.AdminAction.class)))
                .thenAnswer(call -> call.getArgument(1, MqAdminExtFactory.AdminAction.class).apply(admin));

        PushAclToBrokerResultVO result = aclService.pushAclToBroker("instance-a");

        assertThat(result.getPushed()).isZero();
        assertThat(result.getFailed()).isEqualTo(1);
        PushAclToBrokerResultVO.BrokerOutcome broker =
                result.getAccounts().get(0).getBrokers().get(0);
        assertThat(broker.isSuccess()).isFalse();
        assertThat(broker.getError()).contains("acl disabled");
        verify(admin, never()).updateAcl(any(), any(AclInfo.class));
    }

    @Test
    void pushAclToBrokerTouchesOnlyTheConfiguredClusterOfASharedNameServerTest() throws Exception {
        AclUserVO stored = AclUserVO.builder().id(11L).username("orders").secretKey("secret-4").build();
        when(aclRepository.findUsers()).thenReturn(List.of(stored));
        when(aclRepository.findUserById(11L)).thenReturn(Optional.of(stored));
        when(aclRepository.findRulePage("user:orders", null, null, null, null, 1, 200))
                .thenReturn(PageResult.of(List.of(), 0, 1, 200));
        when(clusterProvider.discoverBrokers("instance-a", null)).thenReturn(List.of());

        DefaultMQAdminExt admin = mock(DefaultMQAdminExt.class);
        when(admin.examineBrokerClusterInfo()).thenReturn(sharedNameServerTopology());
        when(runtimeAdminClientResolver.configuredClusterName("instance-a")).thenReturn("cluster-a");
        when(runtimeAdminClientResolver.execute(eq("instance-a"), any(MqAdminExtFactory.AdminAction.class)))
                .thenAnswer(call -> call.getArgument(1, MqAdminExtFactory.AdminAction.class).apply(admin));

        PushAclToBrokerResultVO result = aclService.pushAclToBroker("instance-a");

        // The instance is bound to cluster-a; the other cluster behind the same NameServer must not
        // receive this instance's accounts, policies or pre-flight config reads.
        assertThat(result.getBrokers()).containsExactly("10.0.0.1:10911");
        assertThat(result.getAccounts().get(0).getBrokers())
                .allSatisfy(broker -> assertThat(broker.getBroker()).isEqualTo("10.0.0.1:10911"));
        verify(admin).createUser(eq("10.0.0.1:10911"), any());
        verify(admin, never()).createUser(eq("10.0.0.2:10911"), any());
        verify(admin, never()).updateUser(eq("10.0.0.2:10911"), any());
        verify(admin, never()).updateAcl(eq("10.0.0.2:10911"), any(AclInfo.class));
        verify(admin, never()).getBrokerConfig("10.0.0.2:10911");
    }

    @Test
    void pushAclToBrokerKeepsEveryMasterWhenTheInstanceNamesNoClusterTest() throws Exception {
        AclUserVO stored = AclUserVO.builder().id(12L).username("reader").secretKey("secret-5").build();
        when(aclRepository.findUsers()).thenReturn(List.of(stored));
        when(aclRepository.findUserById(12L)).thenReturn(Optional.of(stored));
        when(aclRepository.findRulePage("user:reader", null, null, null, null, 1, 200))
                .thenReturn(PageResult.of(List.of(), 0, 1, 200));
        when(clusterProvider.discoverBrokers("instance-a", null)).thenReturn(List.of());

        DefaultMQAdminExt admin = mock(DefaultMQAdminExt.class);
        when(admin.examineBrokerClusterInfo()).thenReturn(sharedNameServerTopology());
        when(runtimeAdminClientResolver.configuredClusterName("instance-a")).thenReturn(null);
        when(runtimeAdminClientResolver.execute(eq("instance-a"), any(MqAdminExtFactory.AdminAction.class)))
                .thenAnswer(call -> call.getArgument(1, MqAdminExtFactory.AdminAction.class).apply(admin));

        PushAclToBrokerResultVO result = aclService.pushAclToBroker("instance-a");

        assertThat(result.getBrokers()).containsExactlyInAnyOrder("10.0.0.1:10911", "10.0.0.2:10911");
    }

    private ClusterInfo sharedNameServerTopology() {
        BrokerData first = new BrokerData("cluster-a", "broker-a", new HashMap<>(Map.of(0L, "10.0.0.1:10911")));
        BrokerData second = new BrokerData("cluster-b", "broker-b", new HashMap<>(Map.of(0L, "10.0.0.2:10911")));
        ClusterInfo clusterInfo = new ClusterInfo();
        clusterInfo.setBrokerAddrTable(new HashMap<>(Map.of("broker-a", first, "broker-b", second)));
        clusterInfo.setClusterAddrTable(new HashMap<>(Map.of(
                "cluster-a", new TreeSet<>(Set.of("broker-a")),
                "cluster-b", new TreeSet<>(Set.of("broker-b")))));
        return clusterInfo;
    }

    private ClusterInfo clusterInfoWithMaster(String address) {
        ClusterInfo clusterInfo = new ClusterInfo();
        BrokerData broker = new BrokerData("cluster-a", "broker-a", new HashMap<>(Map.of(0L, address)));
        clusterInfo.setBrokerAddrTable(new HashMap<>(Map.of("broker-a", broker)));
        return clusterInfo;
    }

    @Test
    void pushAclToBrokerAnswersWithAnActionableErrorWhenTheBrokerAuthModuleIsOffTest() throws Exception {
        AclUserVO stored = AclUserVO.builder().id(9L).username("silent").secretKey("secret-3").build();
        when(aclRepository.findUsers()).thenReturn(List.of(stored));
        when(aclRepository.findUserById(9L)).thenReturn(Optional.of(stored));
        when(aclRepository.findRulePage("user:silent", null, null, null, null, 1, 200))
                .thenReturn(PageResult.of(List.of(), 0, 1, 200));
        when(clusterProvider.discoverBrokers("instance-a", null)).thenReturn(List.of());

        DefaultMQAdminExt admin = mock(DefaultMQAdminExt.class);
        when(admin.examineBrokerClusterInfo()).thenReturn(clusterInfoWithMaster("10.0.0.1:10911"));
        Properties config = new Properties();
        config.setProperty("authenticationEnabled", "false");
        config.setProperty("authorizationEnabled", "false");
        when(admin.getBrokerConfig("10.0.0.1:10911")).thenReturn(config);
        when(runtimeAdminClientResolver.execute(eq("instance-a"), any(MqAdminExtFactory.AdminAction.class)))
                .thenAnswer(call -> call.getArgument(1, MqAdminExtFactory.AdminAction.class).apply(admin));

        assertThatThrownBy(() -> aclService.pushAclToBroker("instance-a"))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getCode()).isEqualTo(409);
                    assertThat(error.getMessage()).contains("authenticationEnabled");
                });
        verify(admin, never()).createUser(any(), any());
        verify(admin, never()).updateAcl(any(), any(AclInfo.class));
    }

    @Test
    void createUserShouldRejectAUsernameThatCannotFitItsColumnTest() {
        String tooLong = "u".repeat(129);

        assertThatThrownBy(() -> aclService.createUser(
                AclUserVO.builder().username(tooLong).build(), null))
                .isInstanceOfSatisfying(BusinessException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(400);
                    assertThat(exception.getMessage())
                            .isEqualTo("username must not exceed 128 characters");
                });

        // The column counts characters, not UTF-16 units, so 128 code points still fit even when
        // they are surrogate pairs; the guard is counted in code points for that reason.
        String astral = "\uD83D\uDE00".repeat(128);
        when(aclRepository.saveUser(any(AclUserVO.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        assertThat(aclService.createUser(AclUserVO.builder().username(astral).build(), null)
                .getUsername()).isEqualTo(astral);
    }

    @Test
    void updateUserShouldRejectAUsernameThatCannotFitItsColumnTest() {
        UpdateAclUserDTO request = new UpdateAclUserDTO();
        request.setId("1");
        request.setUsername("u".repeat(129));

        assertThatThrownBy(() -> aclService.updateUser(request, null))
                .isInstanceOfSatisfying(BusinessException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(400);
                    assertThat(exception.getMessage())
                            .isEqualTo("username must not exceed 128 characters");
                });
        verify(aclRepository, never()).replaceUser(any(AclUserVO.class));
    }

    @Test
    void createRuleShouldRejectAPrincipalThatCannotFitItsColumnTest() {
        AclRuleVO input = AclRuleVO.builder()
                .principal("p".repeat(129))
                .resource("topic-1")
                .build();

        assertThatThrownBy(() -> aclService.createRule(input, null))
                .isInstanceOfSatisfying(BusinessException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(400);
                    assertThat(exception.getMessage())
                            .isEqualTo("principal must not exceed 128 characters");
                });
    }

    @Test
    void updateRuleShouldRejectAPrincipalThatCannotFitItsColumnTest() {
        AclRuleVO input = AclRuleVO.builder()
                .id(1L)
                .principal("p".repeat(129))
                .resource("topic-1")
                .build();

        assertThatThrownBy(() -> aclService.updateRule(input, null))
                .isInstanceOfSatisfying(BusinessException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(400);
                    assertThat(exception.getMessage())
                            .isEqualTo("principal must not exceed 128 characters");
                });
        verifyNoInteractions(aclRepository);
    }
}

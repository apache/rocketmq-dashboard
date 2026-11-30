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

import { useCallback, useEffect, useMemo, useRef, useState, type Key } from 'react';
import { createPortal } from 'react-dom';
import {
  Copy,
  DownloadSimple,
  Plus,
  Pencil,
  Trash,
  UploadSimple,
  Info,
} from '@phosphor-icons/react';
import {
  Alert,
  Button,
  Card,
  Collapse,
  Table,
  Switch,
  Tag,
  Modal,
  Form,
  Input,
  Select,
  Space,
  InputNumber,
  Checkbox,
  Flex,
  message,
  Popconfirm,
  Tooltip,
  Typography,
  theme,
  Pagination,
} from 'antd';
import type { ColumnsType, TableRowSelection } from 'antd/es/table/interface';
import PageHeader from '../../components/PageHeader';
import TagList from '../../components/TagList';
import { useLang } from '../../i18n/LangContext';
import type {
  AlertRule,
  AlertRuleDomain,
  AlertRuleTestResult,
  AlertRuleRuntime,
  NativeAlertMetricInfo,
} from '../../api/ops';
import type { AlertRuleTransfer } from '../../api/ops';
import {
  createAlertRule,
  bulkDeleteAlertRules,
  bulkToggleAlertRules,
  deleteAlertRule,
  exportAlertRulesTransfer,
  importAlertRulesTransfer,
  listAlertRulesPage,
  listAlertRuleRuntime,
  listNativeAlertMetrics,
  toggleAlertRule,
  testAlertRule,
  updateAlertRule,
} from '../../services/opsService';
import { attachThresholdUnit, normalizeDuration, normalizeMetric } from './alertRulePayload';
import { tableScrollX } from '../../utils/table';
import { formatUtcDateTime, parseAlertTimestamp, ratioToPercent } from '../../utils/format';
import { listInstances } from '../../services/instanceService';
import type { Instance } from '../../api/instance';
import { downloadBlob } from '../../utils/download';
import {
  ALERT_NOTIFICATION_TEMPLATE_VARIABLES,
  createDefaultAlertTemplate,
  previewAlertNotificationTemplate,
  type AlertTemplatePreviewIssue,
} from '../../utils/alertTemplatePreview';
import type { TextAreaRef } from 'antd/es/input/TextArea';
import { describeApiError } from '../../utils/apiError';
const { TextArea } = Input;

/**
 * A form label with its help text in a tooltip instead of an `extra` line under the control: the
 * create-rule modal stacks a dozen fields, and every `extra` sentence bought one more row of height
 * for text nobody reads while filling the form. The icon keeps the help discoverable and the row
 * keeps the height of the control alone.
 */
const helpLabel = (text: string, help: string) => (
  <Space size={4}>
    <span>{text}</span>
    <Tooltip title={help}>
      {/* Decorative for the accessible name: an aria-label here would become part of the field's
          label and break every getByLabelText / role-name query on it. `title` carries the text
          for assistive tech without entering the name computation. */}
      <span
        title={help}
        aria-hidden
        style={{ display: 'inline-flex', alignItems: 'center', color: '#9ca3af' }}
      >
        <Info size={12} />
      </span>
    </Tooltip>
  </Space>
);

const channelColors: Record<string, string> = {
  dingtalk: 'blue',
  email: 'green',
  sms: 'orange',
};

const durationOptions = ['1m', '5m', '15m', '30m'];
const reminderIntervalOptions = ['5m', '15m', '30m', '1h', '4h'];
/**
 * The aggregation values the backend accepts (`AlertRuleRequestDTO` rejects anything else), named
 * for the console: `LAST` is the newest sample in the window, which the bare code does not say.
 */
const aggregationLabelKeys: Record<string, string> = {
  LAST: 'alerts.aggregation.LAST',
  MAX: 'alerts.aggregation.MAX',
  MIN: 'alerts.aggregation.MIN',
  AVG: 'alerts.aggregation.AVG',
  SUM: 'alerts.aggregation.SUM',
};
const notificationTemplateVariables = ALERT_NOTIFICATION_TEMPLATE_VARIABLES;
const testCriteriaFields = new Set([
  'instanceId',
  'metric',
  'operator',
  'threshold',
  'thresholdUnit',
  'consumerGroup',
  'topic',
  'clusterName',
  'brokerName',
  'duration',
  'aggregation',
  'windowSeconds',
  'consecutiveSamples',
]);
const availabilityMetrics = new Set([
  'nameserver.availability',
  'broker.availability',
  'proxy.availability',
  'cloud.instance.availability',
]);
const nativeRatioMetrics = new Set([
  'broker.disk.usage_ratio',
  'broker.jvm.heap.usage_ratio',
  'broker.send_queue.usage_ratio',
]);

const nativeMetricTranslationKeys: Record<string, string> = {
  'nameserver.availability': 'alerts.metrics.nameserverAvailability',
  'broker.availability': 'alerts.metrics.brokerAvailability',
  'proxy.availability': 'alerts.metrics.proxyAvailability',
  'broker.disk.usage_ratio': 'alerts.metrics.brokerDiskUsageRatio',
  'broker.jvm.heap.usage_ratio': 'alerts.metrics.brokerJvmHeapUsageRatio',
  'broker.send_queue.usage_ratio': 'alerts.metrics.brokerSendQueueUsageRatio',
  'consumer.lag.total': 'alerts.metrics.consumerLagTotal',
  'consumer.lag.max_queue': 'alerts.metrics.consumerLagMaxQueue',
  'consumer.delay.seconds': 'alerts.metrics.consumerDelay',
  'topic.backlog.total': 'alerts.metrics.topicBacklogTotal',
  'dlq.message.count': 'alerts.metrics.dlqMessageCount',
  'cloud.instance.availability': 'alerts.metrics.cloudInstanceAvailability',
};

const legacyMetricTranslationKeys: Record<string, string> = {
  rocketmq_disk_use_ratio: 'alerts.metrics.legacyDiskUsageRatio',
};

export const supportsUnavailableOperator = (metric?: string): boolean =>
  metric != null && availabilityMetrics.has(metric);

export const formatThresholdCondition = (
  rule: AlertRule,
  unavailableLabel = 'Unavailable',
): string => {
  if (rule.operator === 'UNAVAILABLE') {
    return unavailableLabel;
  }
  if (nativeRatioMetrics.has(rule.metric) && !rule.thresholdUnit) {
    return `${rule.operator} ${ratioToPercent(rule.threshold)}%`;
  }
  return `${rule.operator} ${rule.threshold}${rule.thresholdUnit ?? ''}`;
};

const legacyRatioThresholdForEditor = (rule: AlertRule) =>
  nativeRatioMetrics.has(rule.metric) && !rule.thresholdUnit
    ? { threshold: ratioToPercent(rule.threshold), thresholdUnit: '%' }
    : {};

const previewValueForMetric = (metric?: string, threshold?: string | number | null): string => {
  if (metric && nativeRatioMetrics.has(metric)) {
    const value = Number(threshold);
    // The server renders ${value} without a unit (the percent sign lives in
    // ${thresholdUnit}); embedding it here produced "91%%" in previews of
    // templates like "${value}${thresholdUnit}".
    return Number.isFinite(value) ? `${Math.min(100, value + 6)}` : '91';
  }
  if (metric === 'consumer.delay.seconds') return '420';
  if (metric === 'consumer.lag.total' || metric === 'topic.backlog.total') return '12000';
  if (metric === 'dlq.message.count') return '3';
  if (availabilityMetrics.has(metric ?? '')) return '0';
  const value = Number(threshold);
  return Number.isFinite(value) ? String(value + 10) : '120';
};

interface AlertsPageProps {
  domain?: AlertRuleDomain;
  /** Rendered inside the cluster-alerts hub tab: no page header / outer padding. */
  embedded?: boolean;
}

const AlertsPageContent = ({ domain = 'CLUSTER', embedded = false }: AlertsPageProps) => {
  const { t } = useLang();
  const { token } = theme.useToken();
  const [rules, setRules] = useState<AlertRule[]>([]);
  const [totalRules, setTotalRules] = useState(0);
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const [search, setSearch] = useState('');
  const [enabledFilter, setEnabledFilter] = useState<boolean | undefined>();
  const [rulesVersion, setRulesVersion] = useState(0);
  const [runtime, setRuntime] = useState<AlertRuleRuntime[]>([]);
  // A runtime read that failed says nothing about the rules: the column must not claim their
  // state was never collected, and the previous values would be just as misleading.
  const [runtimeFailed, setRuntimeFailed] = useState(false);
  const [loading, setLoading] = useState(true);
  const [modalVisible, setModalVisible] = useState(false);
  const [editingRule, setEditingRule] = useState<AlertRule | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [testing, setTesting] = useState(false);
  const [testResult, setTestResult] = useState<AlertRuleTestResult | null>(null);
  const [actionId, setActionId] = useState<string | null>(null);
  const [selectedRuleIds, setSelectedRuleIds] = useState<Key[]>([]);
  const [bulkAction, setBulkAction] = useState<'enable' | 'disable' | 'delete' | null>(null);
  const [form] = Form.useForm();
  const selectedMetric = Form.useWatch('metric', form);
  const selectedOperator = Form.useWatch('operator', form);
  const selectedThresholdUnit = Form.useWatch('thresholdUnit', form);
  const previewRuleName = Form.useWatch('name', form);
  const previewDescription = Form.useWatch('description', form);
  const previewInstanceId = Form.useWatch('instanceId', form);
  const previewThreshold = Form.useWatch('threshold', form);
  const previewConsumerGroup = Form.useWatch('consumerGroup', form);
  const previewTopic = Form.useWatch('topic', form);
  const previewClusterName = Form.useWatch('clusterName', form);
  const previewBrokerName = Form.useWatch('brokerName', form);
  const notificationTemplateValue = Form.useWatch('notificationTemplate', form);
  const [metricOptions, setMetricOptions] = useState<NativeAlertMetricInfo[]>([]);
  const [selectedInstanceId, setSelectedInstanceId] = useState<string>();
  const [metricLoading, setMetricLoading] = useState(false);
  const [instances, setInstances] = useState<Instance[]>([]);
  const [instancesLoadFailed, setInstancesLoadFailed] = useState(false);
  const [instancesReloadNonce, setInstancesReloadNonce] = useState(0);
  const [transferringRules, setTransferringRules] = useState(false);
  const metricRequestVersion = useRef(0);
  const testRequestVersion = useRef(0);
  const importInputRef = useRef<HTMLInputElement>(null);
  const notificationTemplateRef = useRef<TextAreaRef>(null);
  const supportsUnavailableCondition = supportsUnavailableOperator(selectedMetric);
  const selectedMetricIsRatio = selectedMetric != null && nativeRatioMetrics.has(selectedMetric);
  const selectedMetricUsesPercentage =
    selectedMetricIsRatio || selectedThresholdUnit === '%' || selectedThresholdUnit === 'ratio';
  const thresholdUnitSuffix = selectedThresholdUnit === 'ratio' ? '%' : selectedThresholdUnit;

  const thresholdUnitLabel = (unit?: string | null) => {
    if (unit === 'messages') return t('alerts.unitMessages');
    if (unit === 'seconds') return t('alerts.unitSeconds');
    if (unit === 'ratio') return t('alerts.unitRatio');
    return unit;
  };

  const unavailableReasonLabel = (reason?: string | null) => {
    if (reason === 'CONSUMER_STATS_UNAVAILABLE') return t('alerts.reasonConsumerStatsUnavailable');
    if (reason === 'CONSUMER_PROGRESS_UNAVAILABLE')
      return t('alerts.reasonConsumerProgressUnavailable');
    if (reason === 'BUSINESS_METRICS_COLLECTION_FAILED') {
      return t('alerts.reasonBusinessCollectionFailed');
    }
    return t('alerts.reasonUnknownUnavailable');
  };

  const metricLabel = useCallback(
    (metric: string, fallback = metric) => {
      const key = nativeMetricTranslationKeys[metric] ?? legacyMetricTranslationKeys[metric];
      if (!key) return fallback;
      const translated = t(key);
      return translated === key ? fallback : translated;
    },
    [t],
  );

  const notificationTemplatePreview = useMemo(() => {
    const metric = selectedMetric ? normalizeMetric(String(selectedMetric)) : '';
    const metricInfo = metricOptions.find((option) => option.key === metric);
    const metricText = metric
      ? metricLabel(metric, metricInfo?.label ?? metric)
      : t('alerts.notificationTemplateSampleMetric');
    const ruleName =
      typeof previewRuleName === 'string' && previewRuleName.trim()
        ? previewRuleName.trim()
        : t('alerts.notificationTemplateSampleRule');
    const instanceId =
      typeof previewInstanceId === 'string' && previewInstanceId.trim()
        ? previewInstanceId.trim()
        : (selectedInstanceId ?? 'rocketmq-prod');
    const threshold = selectedOperator === 'UNAVAILABLE' ? 0 : (previewThreshold ?? 85);
    const metricKey = metric || 'broker.disk.usage_ratio';
    const thresholdUnit = thresholdUnitSuffix ?? (nativeRatioMetrics.has(metricKey) ? '%' : '');
    const scopeLabels: Record<string, string> = {
      domain,
      instanceId,
      metric: metricKey,
    };

    if (domain === 'BUSINESS') {
      scopeLabels.consumerGroup =
        typeof previewConsumerGroup === 'string' && previewConsumerGroup.trim()
          ? previewConsumerGroup.trim()
          : 'order-consumer';
      scopeLabels.topic =
        typeof previewTopic === 'string' && previewTopic.trim()
          ? previewTopic.trim()
          : 'order-topic';
    } else {
      scopeLabels.cluster =
        typeof previewClusterName === 'string' && previewClusterName.trim()
          ? previewClusterName.trim()
          : 'DefaultCluster';
      scopeLabels.broker =
        typeof previewBrokerName === 'string' && previewBrokerName.trim()
          ? previewBrokerName.trim()
          : 'broker-a';
    }

    return previewAlertNotificationTemplate(
      notificationTemplateValue,
      {
        ruleName,
        title:
          selectedOperator === 'UNAVAILABLE'
            ? t('alerts.notificationTemplateSampleUnavailableTitle', { metric: metricText })
            : t('alerts.notificationTemplateSampleFiringTitle', { metric: metricText }),
        description:
          typeof previewDescription === 'string' && previewDescription.trim()
            ? previewDescription.trim()
            : t('alerts.notificationTemplateSampleDescription'),
        transition: 'FIRING',
        // The server substitutes the raw metric key; a translated label here
        // made the preview disagree with what delivery actually sends.
        metric: metricKey,
        instanceId,
        value: previewValueForMetric(metricKey, threshold),
        threshold,
        thresholdUnit,
        level: selectedOperator === 'UNAVAILABLE' ? 'CRITICAL' : 'WARNING',
        time: '2026-09-03 10:00:00',
        labels: scopeLabels,
      },
      { maxLength: 4000 },
    );
  }, [
    domain,
    metricOptions,
    metricLabel,
    notificationTemplateValue,
    previewBrokerName,
    previewClusterName,
    previewConsumerGroup,
    previewDescription,
    previewInstanceId,
    previewRuleName,
    previewThreshold,
    previewTopic,
    selectedInstanceId,
    selectedMetric,
    selectedOperator,
    t,
    thresholdUnitSuffix,
  ]);

  const templateIssueText = (issue: AlertTemplatePreviewIssue) => {
    const variables = issue.variables?.join(', ') ?? '';
    if (issue.code === 'EMPTY_TEMPLATE') return t('alerts.notificationTemplateEmpty');
    if (issue.code === 'NO_DYNAMIC_VARIABLE') return t('alerts.notificationTemplateNoDynamic');
    if (issue.code === 'UNKNOWN_VARIABLE') {
      return t('alerts.notificationTemplateUnknownVariables', { variables });
    }
    if (issue.code === 'MISSING_VALUE') {
      return t('alerts.notificationTemplateMissingVariables', { variables });
    }
    if (issue.code === 'LENGTH_LIMIT') {
      return t('alerts.notificationTemplateLengthLimit', {
        length: notificationTemplatePreview.length,
        max: notificationTemplatePreview.maxLength,
      });
    }
    return issue.message;
  };

  const channelLabels: Record<string, string> = {
    dingtalk: 'DingTalk',
    email: 'Email',
    sms: 'SMS',
  };

  const refreshRules = useCallback(() => setRulesVersion((version) => version + 1), []);

  useEffect(() => {
    let cancelled = false;

    void listAlertRulesPage(domain, {
      page,
      pageSize,
      search: search || undefined,
      enabled: enabledFilter,
    })
      .then((result) => {
        if (!cancelled) {
          // A deletion (or filter change) can leave the current page past the last valid one.
          // Re-query the final page instead of rendering a permanently empty table, matching
          // the audit page's clamp. Skip storing the empty result so the rows only ever come
          // from the clamped page; setPage triggers the follow-up request.
          if (result.items.length === 0 && result.total > 0 && page > 1) {
            const lastPage = Math.max(1, Math.ceil(result.total / pageSize));
            if (lastPage < page) {
              setPage(lastPage);
              return;
            }
          }
          setRules(result.items);
          setTotalRules(result.total);
          setSelectedRuleIds((selected) =>
            selected.filter((id) => result.items.some((rule) => rule.id === id)),
          );
        }
      })
      .catch(() => {
        if (!cancelled) message.error(t('alerts.ruleLoadFailed'));
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    void listAlertRuleRuntime(domain)
      .then((next) => {
        if (cancelled) return;
        setRuntime(next);
        setRuntimeFailed(false);
      })
      .catch(() => {
        if (cancelled) return;
        setRuntime([]);
        setRuntimeFailed(true);
      });

    return () => {
      cancelled = true;
    };
  }, [domain, enabledFilter, page, pageSize, rulesVersion, search, t]);

  useEffect(() => {
    void listInstances()
      .then((nextInstances) => {
        setInstances(nextInstances);
        setInstancesLoadFailed(false);
      })
      .catch(() => {
        // A transient toast left the picker looking like a deployment without instances once it
        // faded: the failure is now state, and the retry re-runs this load.
        setInstancesLoadFailed(true);
      });
  }, [instancesReloadNonce]);

  const enabledCount = rules.filter((r) => r.enabled).length;
  const selectedCount = selectedRuleIds.length;
  const hasSelectedRules = selectedCount > 0;
  const isBulkRunning = bulkAction !== null;
  const isActionRunning = actionId !== null || isBulkRunning;

  // eslint-disable-next-line react-hooks/purity
  const dayAgo = Date.now() - 24 * 60 * 60 * 1000;
  // lastTriggered is a UTC LocalDateTime without an offset suffix (see the column below), so the
  // comparison must parse it as UTC — the same convention formatUtcDateTime renders it with.
  const triggered24h = rules.filter((r) => {
    if (!r.lastTriggered) return false;
    const triggeredAt = parseAlertTimestamp(r.lastTriggered);
    return Number.isFinite(triggeredAt) && triggeredAt > dayAgo;
  }).length;

  const openCreateModal = () => {
    setEditingRule(null);
    metricRequestVersion.current += 1;
    setSelectedInstanceId(undefined);
    setMetricOptions([]);
    setMetricLoading(false);
    invalidateTestResult();
    form.resetFields();
    setModalVisible(true);
  };

  const handleExportRules = async () => {
    setTransferringRules(true);
    try {
      const transfer = await exportAlertRulesTransfer(domain);
      downloadBlob(
        new Blob([JSON.stringify(transfer, null, 2)], { type: 'application/json;charset=utf-8' }),
        `rocketmq-studio-${domain.toLowerCase()}-alert-rules.json`,
      );
      message.success(t('alerts.exportSuccess'));
    } catch {
      message.error(t('alerts.exportFailed'));
    } finally {
      setTransferringRules(false);
    }
  };

  const handleImportRules = async (event: React.ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    event.target.value = '';
    if (!file) return;
    setTransferringRules(true);
    try {
      const parsed = JSON.parse(await file.text()) as AlertRuleTransfer;
      if (parsed.version !== 1 || parsed.domain !== domain || !Array.isArray(parsed.rules)) {
        throw new Error('invalid transfer document');
      }
      // A rule exported from a store that still holds a pre-canonical duration keeps that label in
      // the file, and the server validates the uploaded document as a whole: one legacy label turns
      // the entire import into a 400. The editor maps the same labels when it opens such a rule, so
      // the upload maps them here too instead of refusing the file the console itself wrote.
      const transfer: AlertRuleTransfer = {
        ...parsed,
        rules: parsed.rules.map((rule) => ({
          ...rule,
          duration: normalizeDuration(rule.duration),
        })),
      };
      const imported = await importAlertRulesTransfer(transfer, domain);
      setPage(1);
      refreshRules();
      message.success(t('alerts.importSuccess', { count: imported.length }));
    } catch (error) {
      message.error(describeApiError(error, t('alerts.importFailed')));
    } finally {
      setTransferringRules(false);
    }
  };

  const invalidateTestResult = () => {
    testRequestVersion.current += 1;
    setTestResult(null);
    setTesting(false);
  };

  const loadMetricCapabilities = async (instanceId?: string, resetMetric = true) => {
    if (!instanceId?.trim()) return;
    const requestVersion = ++metricRequestVersion.current;
    setMetricLoading(true);
    setMetricOptions([]);
    try {
      const metrics = await listNativeAlertMetrics(instanceId.trim(), domain);
      if (requestVersion !== metricRequestVersion.current) return;
      setMetricOptions(metrics);
      if (resetMetric) {
        // Programmatic setFieldValue does not fire onValuesChange, so clearing the metric here
        // has to invalidate the stale run itself.
        if (form.getFieldValue('metric') !== undefined) invalidateTestResult();
        form.setFieldValue('metric', undefined);
      }
      if (metrics.length === 0) message.warning(t('alerts.metricUnavailable'));
    } catch {
      if (requestVersion === metricRequestVersion.current) {
        message.error(t('alerts.metricLoadFailed'));
      }
    } finally {
      if (requestVersion === metricRequestVersion.current) setMetricLoading(false);
    }
  };

  const openEditModal = (rule: AlertRule) => {
    setEditingRule(rule);
    invalidateTestResult();
    form.setFieldsValue({
      ...rule,
      metric: normalizeMetric(rule.metric),
      duration: normalizeDuration(rule.duration),
      // Value and unit must agree even while discovery is pending or unavailable.
      ...legacyRatioThresholdForEditor(rule),
    });
    setSelectedInstanceId(rule.instanceId);
    if (rule.instanceId?.trim()) {
      void loadMetricCapabilities(rule.instanceId, false);
    } else {
      setMetricOptions([]);
    }
    setModalVisible(true);
  };

  const openDuplicateModal = (rule: AlertRule) => {
    setEditingRule(null);
    invalidateTestResult();
    setSelectedInstanceId(rule.instanceId);
    const { id: _id, lastTriggered: _lastTriggered, ...copy } = rule;
    form.setFieldsValue({
      ...copy,
      name: t('alerts.duplicateName', { name: rule.name }),
      metric: normalizeMetric(copy.metric),
      duration: normalizeDuration(copy.duration),
      ...legacyRatioThresholdForEditor(rule),
    });
    if (rule.instanceId?.trim()) {
      void loadMetricCapabilities(rule.instanceId, false);
    } else {
      setMetricOptions([]);
    }
    setModalVisible(true);
  };

  const handleToggle = async (rule: AlertRule, enabled: boolean) => {
    if (isActionRunning) return;
    setActionId(`toggle-${rule.id}`);
    try {
      const updated = await (domain === 'CLUSTER'
        ? toggleAlertRule(rule.id, enabled)
        : toggleAlertRule(rule.id, enabled, domain));
      setRules((previous) => previous.map((item) => (item.id === rule.id ? updated : item)));
    } catch {
      message.error(t('alerts.ruleUpdateFailed'));
    } finally {
      setActionId(null);
    }
  };

  const handleDelete = async (rule: AlertRule) => {
    if (isActionRunning) return;
    setActionId(`delete-${rule.id}`);
    try {
      await (domain === 'CLUSTER' ? deleteAlertRule(rule.id) : deleteAlertRule(rule.id, domain));
      if (rules.length === 1 && page > 1) setPage((current) => current - 1);
      else refreshRules();
      setSelectedRuleIds((previous) => previous.filter((id) => id !== rule.id));
      message.success(t('alerts.ruleDeleted'));
    } catch {
      message.error(t('alerts.ruleDeleteFailed'));
    } finally {
      setActionId(null);
    }
  };

  const handleBulkToggle = async (enabled: boolean) => {
    const targetIds = selectedRuleIds.map(Number);
    if (targetIds.length === 0 || isActionRunning) return;

    setBulkAction(enabled ? 'enable' : 'disable');
    try {
      const result = await (domain === 'CLUSTER'
        ? bulkToggleAlertRules(targetIds, enabled)
        : bulkToggleAlertRules(targetIds, enabled, domain));
      const updatedRules = new Map(result.updatedRules.map((rule) => [rule.id, rule]));
      const failedIds = Object.keys(result.failures);

      if (updatedRules.size > 0) {
        setRules((previous) => previous.map((rule) => updatedRules.get(rule.id) ?? rule));
      }

      setSelectedRuleIds(failedIds.map(Number));

      if (failedIds.length === 0) {
        message.success(
          t(enabled ? 'alerts.bulkEnableSuccess' : 'alerts.bulkDisableSuccess', {
            count: updatedRules.size,
          }),
        );
      } else if (updatedRules.size === 0) {
        message.error(
          t(enabled ? 'alerts.bulkEnableFailed' : 'alerts.bulkDisableFailed', {
            count: targetIds.length,
          }),
        );
      } else {
        message.warning(
          t(enabled ? 'alerts.bulkEnablePartial' : 'alerts.bulkDisablePartial', {
            success: updatedRules.size,
            failed: failedIds.length,
          }),
        );
      }
    } catch {
      message.error(
        t(enabled ? 'alerts.bulkEnableFailed' : 'alerts.bulkDisableFailed', {
          count: targetIds.length,
        }),
      );
    } finally {
      setBulkAction(null);
    }
  };

  const handleBulkDelete = () => {
    const targetIds = selectedRuleIds.map(Number);
    if (targetIds.length === 0 || isActionRunning) return;
    Modal.confirm({
      title: t('alerts.bulkDeleteConfirm', { count: targetIds.length }),
      okButtonProps: { danger: true },
      onOk: async () => {
        setBulkAction('delete');
        try {
          const result = await (domain === 'CLUSTER'
            ? bulkDeleteAlertRules(targetIds)
            : bulkDeleteAlertRules(targetIds, domain));
          const succeeded = new Set(result.succeededIds);
          const failedIds = Object.keys(result.failures);
          if (succeeded.size > 0) {
            // rules.length === succeeded.size means "the deleted rules filled this page", not
            // "this page is now empty" — the server may still have enough rows for the page.
            // Refresh the current page and let the refreshed total drive the pagination.
            refreshRules();
          }
          setSelectedRuleIds(failedIds.map(Number));
          if (failedIds.length === 0) message.success(t('alerts.bulkDeleteSuccess'));
          else
            message.warning(
              t('alerts.bulkDeletePartial', {
                success: result.succeededIds.length,
                failed: failedIds.length,
              }),
            );
        } catch {
          // A request-level failure (network error, 5xx) deletes nothing, so the selection
          // stays armed for a retry. Without this branch the rejected onOk is swallowed by
          // antd and the dialog just stays open with no outcome at all.
          message.error(t('alerts.bulkDeleteFailed', { count: targetIds.length }));
        } finally {
          setBulkAction(null);
        }
      },
    });
  };

  const rowSelection: TableRowSelection<AlertRule> = {
    selectedRowKeys: selectedRuleIds,
    onChange: (keys) => setSelectedRuleIds(keys),
    getCheckboxProps: () => ({
      disabled: isActionRunning,
    }),
  };

  // 列宽预算（用户约定 2026-10-16 实测）：1600 视口下卡片内容宽 1330，`tableScrollX` 把声明宽累加
  // 成 scroll.x，总和超 1330 就出横向滚动并把操作列裁掉（原 1368）。带排序图标的表头至少需要
  // 「字数×14 + 22(排序) + 16(padding)」：持续时间/重提醒间隔/状态原先比自己的表头还窄而被截断。
  // 全列合计（含选择列 32）= 1328 ≤ 1330；AlertsPage.test.tsx 有总和守护用例。
  const columns: ColumnsType<AlertRule> = [
    {
      title: t('alerts.ruleName'),
      dataIndex: 'name',
      // 唯一可伸展列：容器比表宽时余量集中在此，其余列保持声明宽度
      minWidth: 150,
      ellipsis: { showTitle: true },
      sorter: (a, b) => (a.name ?? '').localeCompare(b.name ?? ''),
    },
    {
      title: t('alerts.metric'),
      dataIndex: 'metric',
      width: 96,
      ellipsis: { showTitle: true },
      sorter: (a, b) => (a.metric ?? '').localeCompare(b.metric ?? ''),
      render: (metric: string) => metricLabel(metric),
    },
    {
      title: t('alerts.threshold'),
      width: 96,
      ellipsis: { showTitle: true },
      sorter: (a, b) => (a.threshold ?? 0) - (b.threshold ?? 0),
      render: (_, record) => formatThresholdCondition(record, t('alerts.unavailableCondition')),
    },
    {
      title: t('alerts.duration'),
      dataIndex: 'duration',
      width: 94,
      align: 'right',
      sorter: (a, b) => (a.duration ?? '').localeCompare(b.duration ?? ''),
    },
    {
      title: t('alerts.reminderInterval'),
      dataIndex: 'reminderInterval',
      width: 108,
      align: 'center',
      render: (value) => value ?? '30m',
    },
    {
      title: t('alerts.channels'),
      // DingTalk + Email + SMS 三个标签并排实测需 201px（TagList 已把标签自带的 8px margin 归零）
      width: 210,
      render: (_, record) => (
        <TagList
          items={(record.channels ?? []).map((ch) => ({
            key: ch,
            label: channelLabels[ch],
            color: channelColors[ch],
          }))}
        />
      ),
    },
    {
      title: t('common.status'),
      width: 68,
      align: 'center',
      sorter: (a, b) => Number(a.enabled) - Number(b.enabled),
      render: (_, record) => (
        <Switch
          checked={record.enabled}
          loading={actionId === `toggle-${record.id}`}
          disabled={isActionRunning}
          onChange={(enabled) => void handleToggle(record, enabled)}
        />
      ),
    },
    {
      title: t('alerts.lastTriggered'),
      width: 156,
      sorter: (a, b) => (a.lastTriggered ?? '').localeCompare(b.lastTriggered ?? ''),
      render: (_, record) =>
        record.lastTriggered ? (
          // The backend stamps lastTriggered with ZoneOffset.UTC without an offset suffix;
          // parse it as UTC so the column matches the system alerts page in any browser TZ.
          formatUtcDateTime(record.lastTriggered)
        ) : (
          <span style={{ color: '#999' }}>{t('alerts.neverTriggered')}</span>
        ),
    },
    {
      title: t('alerts.runtime'),
      width: 88,
      align: 'center',
      render: (_, record) => {
        const states = runtime.filter((state) => state.ruleId === record.id);
        if (!states.length)
          return runtimeFailed ? (
            <span
              style={{ color: '#999' }}
              title={t('alerts.runtimeLoadFailed')}
              aria-label={t('alerts.runtimeLoadFailed')}
            >
              -
            </span>
          ) : (
            <span style={{ color: '#999' }}>{t('alerts.notCollected')}</span>
          );
        const firing = states.filter((state) => state.status === 'FIRING').length;
        const pending = states.filter((state) => state.status === 'PENDING').length;
        return (
          <Tag color={firing ? 'error' : pending ? 'warning' : 'default'}>
            {firing
              ? t('alerts.firingCount', { count: firing })
              : pending
                ? t('alerts.pendingCount', { count: pending })
                : states[0].status}
          </Tag>
        );
      },
    },
    {
      title: t('common.actions'),
      // 3 个小按钮（编辑/复制/删除）实测 ~222px + 单元格左 padding 8px = 230px，
      // 按钮右对齐贴住表格右缘，与 Group 管理页操作列样式保持一致。
      width: 230,
      render: (_, record) => (
        <Flex gap={6} justify="flex-end">
          <Button
            size="small"
            icon={<Pencil size={14} />}
            disabled={isActionRunning}
            style={{ borderColor: '#1890ff', color: '#1890ff' }}
            onClick={() => openEditModal(record)}
          >
            {t('common.edit')}
          </Button>
          <Button
            size="small"
            icon={<Copy size={14} />}
            disabled={isActionRunning}
            onClick={() => openDuplicateModal(record)}
          >
            {t('alerts.duplicate')}
          </Button>
          <Popconfirm
            title={t('common.areYouSureToDelete')}
            onConfirm={() => void handleDelete(record)}
            okText={t('common.confirm')}
            cancelText={t('common.cancel')}
          >
            <Button
              size="small"
              icon={<Trash size={14} />}
              danger
              loading={actionId === `delete-${record.id}`}
              disabled={isActionRunning}
              style={{ borderColor: '#ff4d4f', color: '#ff4d4f' }}
            >
              {t('common.delete')}
            </Button>
          </Popconfirm>
        </Flex>
      ),
    },
  ];

  const handleSubmit = async () => {
    try {
      const values = await form.validateFields();
      // The notification-template preview trims these same scope fields before rendering
      // (lines ~271-285); the saved rule must match what the user confirmed there, so
      // trim at the submit boundary too — a padded scope value would make the rule
      // select nothing while the preview showed the trimmed name.
      const payload = {
        ...attachThresholdUnit(values),
        consumerGroup: values.consumerGroup?.trim(),
        topic: values.topic?.trim(),
        clusterName: values.clusterName?.trim(),
        brokerName: values.brokerName?.trim(),
        ...(nativeRatioMetrics.has(normalizeMetric(values.metric)) ? { thresholdUnit: '%' } : {}),
      } as Partial<AlertRule>;
      setSubmitting(true);
      if (editingRule) {
        const updated = await (domain === 'CLUSTER'
          ? updateAlertRule({ ...editingRule, ...payload })
          : updateAlertRule({ ...editingRule, ...payload }, domain));
        setRules((previous) =>
          previous.map((rule) => (rule.id === editingRule.id ? updated : rule)),
        );
        message.success(t('alerts.ruleUpdated'));
      } else {
        // The dialog has no enable control, and the server models `enabled` as a primitive boolean,
        // so leaving it out quietly created a rule that never evaluates (the column default is 1
        // and the import path keeps whatever the file says). A rule created here starts enabled.
        const createPayload = { ...payload, enabled: true } as Partial<AlertRule>;
        await (domain === 'CLUSTER'
          ? createAlertRule(createPayload)
          : createAlertRule(createPayload, domain));
        setPage(1);
        refreshRules();
        message.success(t('alerts.ruleCreated'));
      }
      setModalVisible(false);
      form.resetFields();
    } catch (error) {
      if (error && typeof error === 'object' && 'errorFields' in error) {
        return; // validation failure; antd already shows field-level errors
      }
      message.error(t('alerts.ruleSaveFailed'));
    } finally {
      setSubmitting(false);
    }
  };

  const handleTest = async () => {
    const requestVersion = ++testRequestVersion.current;
    try {
      const values = await form.validateFields();
      if (requestVersion !== testRequestVersion.current) return;
      const payload = {
        ...attachThresholdUnit(values),
        ...(nativeRatioMetrics.has(normalizeMetric(values.metric)) ? { thresholdUnit: '%' } : {}),
      } as Partial<AlertRule>;
      setTesting(true);
      const result = await (domain === 'CLUSTER'
        ? testAlertRule(payload)
        : testAlertRule(payload, domain));
      if (requestVersion !== testRequestVersion.current) return;
      setTestResult(result);
      if (result.samples.length === 0) {
        message.warning(t('alerts.testNoSamples'));
        return;
      }
      const unavailable = result.samples.filter(
        (sample) => sample.availability !== 'AVAILABLE',
      ).length;
      if (unavailable === result.samples.length) {
        message.warning(
          domain === 'BUSINESS'
            ? t('alerts.testAllBusinessUnavailable', { count: unavailable })
            : t('alerts.testAllClusterUnavailable', { count: unavailable }),
        );
        return;
      }
      const matched = result.samples.filter((sample) => sample.conditionMet).length;
      const available = result.samples.length - unavailable;
      const valuesSummary = result.samples
        .filter((sample) => sample.availability === 'AVAILABLE')
        .slice(0, 3)
        .map((sample) =>
          sample.conditionMet
            ? t('alerts.sampleMatched', { value: sample.currentValue ?? '-' })
            : String(sample.currentValue ?? '-'),
        )
        .join(', ');
      message.info(
        t('alerts.testSampleSummary', {
          total: result.samples.length,
          available,
          unavailable,
          matched,
          values: valuesSummary,
        }),
      );
    } catch (error) {
      if (requestVersion !== testRequestVersion.current) return;
      if (error && typeof error === 'object' && 'errorFields' in error) return;
      message.error(t('alerts.testRunFailed'));
    } finally {
      if (requestVersion === testRequestVersion.current) setTesting(false);
    }
  };

  const insertNotificationTemplateVariable = (variable: string) => {
    const placeholder = `\${${variable}}`;
    const input = notificationTemplateRef.current?.resizableTextArea?.textArea;
    const currentValue = String(form.getFieldValue('notificationTemplate') ?? '');
    const selectionStart = input?.selectionStart ?? currentValue.length;
    const selectionEnd = input?.selectionEnd ?? selectionStart;
    const nextValue =
      currentValue.slice(0, selectionStart) + placeholder + currentValue.slice(selectionEnd);

    form.setFieldValue('notificationTemplate', nextValue);
    input?.focus();
    input?.setSelectionRange(
      selectionStart + placeholder.length,
      selectionStart + placeholder.length,
    );
  };

  const applyDefaultNotificationTemplate = () => {
    form.setFieldValue('notificationTemplate', createDefaultAlertTemplate());
    notificationTemplateRef.current?.resizableTextArea?.textArea?.focus();
  };

  const headerExtra = (
    <Flex gap={16}>
      <Flex align="center" gap={4}>
        <span style={{ fontSize: 14, color: '#999' }}>{t('alerts.totalRules')}</span>
        <span style={{ fontSize: 18, fontWeight: 600, color: '#3b82f6' }}>{totalRules}</span>
      </Flex>
      <Flex align="center" gap={4}>
        <span style={{ fontSize: 14, color: '#999' }}>{t('alerts.enabledOnPage')}</span>
        <span style={{ fontSize: 18, fontWeight: 600, color: '#14b8a6' }}>{enabledCount}</span>
      </Flex>
      <Flex align="center" gap={4}>
        <span style={{ fontSize: 14, color: '#999' }}>{t('alerts.triggered24hOnPage')}</span>
        <span style={{ fontSize: 18, fontWeight: 600, color: '#8b5cf6' }}>{triggered24h}</span>
      </Flex>
      <Button
        icon={<DownloadSimple />}
        disabled={isActionRunning}
        loading={transferringRules}
        onClick={() => void handleExportRules()}
      >
        {t('common.export')}
      </Button>
      <Button
        icon={<UploadSimple />}
        disabled={isActionRunning || transferringRules}
        onClick={() => importInputRef.current?.click()}
      >
        {t('common.import')}
      </Button>
      <input
        ref={importInputRef}
        type="file"
        accept="application/json,.json"
        hidden
        onChange={(event) => void handleImportRules(event)}
      />
      <Button type="primary" icon={<Plus />} disabled={isActionRunning} onClick={openCreateModal}>
        {t('alerts.newRule')}
      </Button>
    </Flex>
  );

  // embedded：页头操作区经 portal 挂到枢纽页 Tab 栏右侧，与页签同一行，不单独占一行。
  // 目标容器由枢纽页在同一次 commit 渲染，首帧 render 时还不存在；setState 用定时器 defer，
  // 避开 react-hooks/set-state-in-effect（同 UserManagement 的 loading 手法）。
  const [tabExtraTarget, setTabExtraTarget] = useState<HTMLElement | null>(null);
  useEffect(() => {
    if (!embedded) return undefined;
    const timer = window.setTimeout(() => {
      setTabExtraTarget(document.getElementById('cluster-alerts-tab-extra'));
    }, 0);
    return () => window.clearTimeout(timer);
  }, [embedded]);

  return (
    <div style={{ padding: embedded ? 0 : 24 }}>
      {/* ─── Header ─── */}
      {embedded ? (
        tabExtraTarget && createPortal(headerExtra, tabExtraTarget)
      ) : (
        <PageHeader
          title={t(domain === 'BUSINESS' ? 'alerts.businessTitle' : 'alerts.title')}
          subtitle={t(domain === 'BUSINESS' ? 'alerts.businessSubtitle' : 'alerts.subtitle')}
          extra={headerExtra}
        />
      )}

      {/* ─── Table ─── */}
      <Card styles={{ body: { padding: 0 } }}>
        <Flex
          align="center"
          justify="space-between"
          style={{
            padding: '12px 16px',
            borderBottom: `1px solid ${token.colorBorderSecondary}`,
          }}
        >
          <span style={{ color: token.colorTextSecondary }}>
            {t('alerts.selectedRules', { count: selectedCount })}
          </span>
          <Flex gap={8} wrap="wrap" justify="flex-end">
            <Input.Search
              allowClear
              value={search}
              placeholder={t('alerts.ruleSearchPlaceholder')}
              style={{ width: 220 }}
              onChange={(event) => {
                setSearch(event.target.value);
                setPage(1);
              }}
            />
            <Select
              value={enabledFilter == null ? 'all' : enabledFilter ? 'enabled' : 'disabled'}
              style={{ width: 130 }}
              options={[
                { value: 'all', label: t('alerts.allStatuses') },
                { value: 'enabled', label: t('common.enabled') },
                { value: 'disabled', label: t('common.disabled') },
              ]}
              onChange={(value) => {
                setEnabledFilter(value === 'all' ? undefined : value === 'enabled');
                setPage(1);
              }}
            />
            <Button
              size="small"
              disabled={!hasSelectedRules || isActionRunning}
              loading={bulkAction === 'enable'}
              onClick={() => void handleBulkToggle(true)}
            >
              {t('alerts.bulkEnable')}
            </Button>
            <Button
              size="small"
              disabled={!hasSelectedRules || isActionRunning}
              loading={bulkAction === 'disable'}
              onClick={() => void handleBulkToggle(false)}
            >
              {t('alerts.bulkDisable')}
            </Button>
            <Button
              danger
              size="small"
              disabled={!hasSelectedRules || isActionRunning}
              loading={bulkAction === 'delete'}
              onClick={handleBulkDelete}
            >
              {t('alerts.bulkDelete')}
            </Button>
          </Flex>
        </Flex>
        <Table<AlertRule>
          columns={columns}
          dataSource={rules}
          rowKey="id"
          size="small"
          loading={loading}
          rowSelection={rowSelection}
          pagination={false}
          tableLayout="fixed"
          scroll={{ x: tableScrollX(columns, { selection: true }) }}
        />
        <Flex justify="flex-end" style={{ padding: '16px' }}>
          <Pagination
            current={page}
            pageSize={pageSize}
            total={totalRules}
            showSizeChanger
            showTotal={(total) => t('alerts.totalRulesWithCount', { count: total })}
            pageSizeOptions={[10, 20, 50, 100]}
            onChange={(nextPage, nextPageSize) => {
              setPage(nextPage);
              if (nextPageSize !== pageSize) setPageSize(nextPageSize);
            }}
          />
        </Flex>
      </Card>

      <Modal
        title={editingRule ? t('common.edit') : t('alerts.newRule')}
        open={modalVisible}
        width={920}
        style={{ maxWidth: 'calc(100vw - 32px)' }}
        onOk={handleSubmit}
        confirmLoading={submitting}
        onCancel={() => {
          metricRequestVersion.current += 1;
          setModalVisible(false);
          setEditingRule(null);
          invalidateTestResult();
          setSelectedInstanceId(undefined);
          setMetricOptions([]);
          setMetricLoading(false);
          form.resetFields();
        }}
        okText={editingRule ? t('common.edit') : t('common.create')}
        cancelText={t('common.cancel')}
        footer={
          <Flex justify="flex-end" gap={8}>
            <Button onClick={() => void handleTest()} loading={testing} disabled={submitting}>
              {t('alerts.testRun')}
            </Button>
            <Button
              onClick={() => {
                metricRequestVersion.current += 1;
                setModalVisible(false);
                setEditingRule(null);
                invalidateTestResult();
                setSelectedInstanceId(undefined);
                setMetricOptions([]);
                setMetricLoading(false);
                form.resetFields();
              }}
            >
              {t('common.cancel')}
            </Button>
            <Button type="primary" onClick={() => void handleSubmit()} loading={submitting}>
              {editingRule ? t('common.edit') : t('common.create')}
            </Button>
          </Flex>
        }
      >
        <Form
          form={form}
          layout="vertical"
          onValuesChange={(changedValues) => {
            if (Object.keys(changedValues).some((field) => testCriteriaFields.has(field))) {
              invalidateTestResult();
            }
          }}
        >
          <div
            style={{
              display: 'grid',
              gridTemplateColumns: 'repeat(auto-fit, minmax(320px, 1fr))',
              gap: '0 16px',
            }}
          >
            <Form.Item
              name="name"
              label={t('alerts.ruleName')}
              rules={[{ required: true, message: t('alerts.ruleNameRequired') }]}
            >
              <Input placeholder={t('alerts.ruleNamePlaceholder')} />
            </Form.Item>

            <Form.Item
              name="instanceId"
              label={helpLabel(t('alerts.instance'), t('alerts.instanceBindingHelp'))}
              rules={[{ required: true, message: t('alerts.instanceRequired') }]}
            >
              <Select
                placeholder={t('alerts.instanceRequired')}
                status={instancesLoadFailed ? 'error' : undefined}
                options={instances.map((instance) => ({
                  value: instance.name,
                  label: `${instance.name}${instance.vendor && instance.vendor !== 'APACHE' ? ` (${instance.vendor})` : ''}`,
                }))}
                onChange={(instanceId) => {
                  setSelectedInstanceId(instanceId);
                  if (instanceId) void loadMetricCapabilities(instanceId);
                  else setMetricOptions([]);
                }}
              />
            </Form.Item>
            {instancesLoadFailed && (
              <Space size={4}>
                <Typography.Text type="danger" style={{ fontSize: 14 }}>
                  {t('alerts.instanceLoadFailed')}
                </Typography.Text>
                <Button
                  type="link"
                  size="small"
                  style={{ padding: 0, height: 'auto' }}
                  onClick={() => setInstancesReloadNonce((nonce) => nonce + 1)}
                >
                  {t('common.retry')}
                </Button>
              </Space>
            )}

            <Form.Item
              name="metric"
              label={t('alerts.metric')}
              rules={[{ required: true, message: t('alerts.metricRequired') }]}
            >
              <Select
                placeholder={metricLoading ? t('alerts.metricLoading') : t('alerts.metricRequired')}
                options={metricOptions.map((metric) => ({
                  label: metricLabel(metric.key, metric.label),
                  value: metric.key,
                }))}
                disabled={!selectedInstanceId || metricLoading}
                loading={metricLoading}
                onChange={(metric) => {
                  const metricInfo = metricOptions.find((option) => option.key === metric);
                  form.setFieldValue(
                    'thresholdUnit',
                    nativeRatioMetrics.has(metric) ? '%' : (metricInfo?.thresholdUnit ?? ''),
                  );
                  if (
                    form.getFieldValue('operator') === 'UNAVAILABLE' &&
                    !supportsUnavailableOperator(metric)
                  ) {
                    form.setFieldValue('operator', '>');
                  }
                }}
              />
            </Form.Item>

            {domain === 'BUSINESS' && (
              <>
                <Form.Item
                  name="consumerGroup"
                  label={helpLabel(
                    t('alerts.consumerGroupOptional'),
                    t('alerts.consumerGroupHelp'),
                  )}
                >
                  <Input placeholder={t('alerts.consumerGroupPlaceholder')} />
                </Form.Item>
                <Form.Item
                  name="topic"
                  label={helpLabel(t('alerts.topicOptional'), t('alerts.topicHelp'))}
                >
                  <Input placeholder={t('alerts.topicPlaceholder')} />
                </Form.Item>
              </>
            )}

            {domain === 'CLUSTER' && (
              <>
                <Form.Item
                  name="clusterName"
                  label={helpLabel(t('alerts.clusterOptional'), t('alerts.clusterHelp'))}
                >
                  <Input placeholder={t('alerts.clusterPlaceholder')} />
                </Form.Item>
                <Form.Item
                  name="brokerName"
                  label={helpLabel(t('alerts.brokerOptional'), t('alerts.brokerHelp'))}
                >
                  <Input placeholder={t('alerts.brokerPlaceholder')} />
                </Form.Item>
              </>
            )}

            <Form.Item name="thresholdUnit" hidden>
              <Input />
            </Form.Item>
            <Form.Item label={t('alerts.threshold')}>
              <Flex gap={8}>
                <Form.Item
                  name="operator"
                  noStyle
                  rules={[{ required: true, message: t('alerts.operatorRequired') }]}
                >
                  <Select
                    aria-label={t('alerts.operatorPlaceholder')}
                    placeholder={t('alerts.operatorPlaceholder')}
                    style={{ width: 100 }}
                    options={[
                      { label: '>', value: '>' },
                      { label: '<', value: '<' },
                      { label: '>=', value: '>=' },
                      { label: '<=', value: '<=' },
                      {
                        label: t('alerts.unavailable'),
                        value: 'UNAVAILABLE',
                        disabled: !supportsUnavailableCondition,
                      },
                    ]}
                    onChange={(operator) => {
                      if (operator === 'UNAVAILABLE') form.setFieldValue('threshold', 0);
                    }}
                  />
                </Form.Item>
                {selectedOperator !== 'UNAVAILABLE' && (
                  <Form.Item
                    name="threshold"
                    noStyle
                    rules={[{ required: true, message: t('alerts.thresholdRequired') }]}
                  >
                    <InputNumber
                      placeholder={t('alerts.thresholdPlaceholder')}
                      style={{ flex: 1 }}
                      addonAfter={thresholdUnitLabel(thresholdUnitSuffix) || undefined}
                      min={selectedMetricUsesPercentage ? 0 : undefined}
                      max={selectedMetricUsesPercentage ? 100 : undefined}
                      precision={selectedMetricUsesPercentage ? 2 : undefined}
                    />
                  </Form.Item>
                )}
              </Flex>
              {selectedOperator === 'UNAVAILABLE' && t('alerts.unavailableConditionHelp')}
              {selectedOperator !== 'UNAVAILABLE' && selectedMetricUsesPercentage && (
                <span>{t('alerts.percentageHelp')}</span>
              )}
            </Form.Item>

            <Form.Item
              name="duration"
              label={t('alerts.duration')}
              rules={[{ required: true, message: t('alerts.durationRequired') }]}
            >
              <Select
                placeholder={t('alerts.durationRequired')}
                options={durationOptions.map((d) => ({ label: d, value: d }))}
              />
            </Form.Item>
            <Form.Item
              name="reminderInterval"
              label={t('alerts.reminderInterval')}
              initialValue="30m"
            >
              <Select options={reminderIntervalOptions.map((value) => ({ label: value, value }))} />
            </Form.Item>

            <Form.Item name="aggregation" label={t('alerts.windowAggregation')} initialValue="LAST">
              <Select
                options={Object.entries(aggregationLabelKeys).map(([value, labelKey]) => ({
                  value,
                  label: t(labelKey),
                }))}
              />
            </Form.Item>
            <Form.Item
              name="windowSeconds"
              label={helpLabel(t('alerts.windowSeconds'), t('alerts.windowRetentionHelp'))}
              initialValue={0}
            >
              <InputNumber min={0} precision={0} style={{ width: '100%' }} />
            </Form.Item>

            <Form.Item
              name="consecutiveSamples"
              label={t('alerts.consecutiveSamples')}
              initialValue={1}
              rules={[{ required: true, message: t('alerts.consecutiveSamplesRequired') }]}
            >
              <InputNumber min={1} precision={0} style={{ width: '100%' }} />
            </Form.Item>

            {testResult && testResult.samples.length > 0 && (
              <div style={{ gridColumn: '1 / -1' }}>
                <Table
                  title={() => t('alerts.testResult')}
                  rowKey={({ labels, currentValue, availability }) =>
                    `${JSON.stringify(labels)}-${currentValue}-${availability}`
                  }
                  size="small"
                  pagination={false}
                  dataSource={testResult.samples}
                  tableLayout="fixed"
                  scroll={{ x: 800 }}
                  columns={[
                    {
                      title: t('alerts.labels'),
                      dataIndex: 'labels',
                      width: 180,
                      render: (labels: Record<string, string>) => {
                        const labelText = Object.entries(labels)
                          .map(([key, value]) => `${key}=${value}`)
                          .join(', ');
                        return (
                          <Typography.Text
                            ellipsis={{ tooltip: labelText }}
                            style={{ display: 'block' }}
                          >
                            {labelText}
                          </Typography.Text>
                        );
                      },
                    },
                    {
                      title: t('alerts.collectionStatus'),
                      dataIndex: 'availability',
                      width: 110,
                      render: (availability: string) => (
                        <Tag color={availability === 'AVAILABLE' ? 'green' : 'orange'}>
                          {availability === 'AVAILABLE'
                            ? t('alerts.available')
                            : t('alerts.unavailable')}
                        </Tag>
                      ),
                    },
                    {
                      title: t('alerts.unavailableReason'),
                      dataIndex: 'unavailableReason',
                      width: 270,
                      render: (reason: string | null | undefined, sample) => {
                        if (sample.availability === 'AVAILABLE') return '-';
                        const reasonText = unavailableReasonLabel(reason);
                        return (
                          <Typography.Paragraph
                            ellipsis={{ rows: 2, tooltip: reasonText }}
                            style={{ margin: 0, overflowWrap: 'anywhere' }}
                          >
                            {reasonText}
                          </Typography.Paragraph>
                        );
                      },
                    },
                    {
                      title: t('alerts.currentValue'),
                      dataIndex: 'currentValue',
                      width: 100,
                      render: (value: number | null) => value ?? t('alerts.unavailable'),
                    },
                    {
                      title: t('alerts.thresholdMatched'),
                      dataIndex: 'conditionMet',
                      width: 105,
                      render: (matched: boolean) => (
                        <Tag color={matched ? 'red' : 'green'}>
                          {matched ? t('alerts.matched') : t('alerts.notMatched')}
                        </Tag>
                      ),
                    },
                  ]}
                />
              </div>
            )}

            <Form.Item
              name="channels"
              label={t('alerts.channels')}
              rules={[{ required: true, message: t('alerts.channels') }]}
              style={{ gridColumn: '1 / -1' }}
            >
              <Checkbox.Group
                options={[
                  { label: 'DingTalk', value: 'dingtalk' },
                  { label: 'Email', value: 'email' },
                  { label: 'SMS', value: 'sms' },
                ]}
              />
            </Form.Item>

            <Form.Item
              name="description"
              label={t('alerts.ruleDescription')}
              style={{ gridColumn: '1 / -1' }}
            >
              <TextArea placeholder={t('alerts.ruleDescriptionPlaceholder')} rows={2} />
            </Form.Item>

            {/* The template editor plus its preview is the tallest block in this modal and the
                least often touched, so both live in a collapsed panel. The panel header keeps the
                readiness tag, so a broken template is still visible while collapsed. */}
            <div style={{ gridColumn: '1 / -1' }}>
              <Collapse
                size="small"
                items={[
                  {
                    key: 'notification-template',
                    label: (
                      <Space size={8}>
                        <span>{t('alerts.notificationTemplate')}</span>
                        <Tag
                          color={
                            notificationTemplatePreview.status === 'ready' ? 'success' : 'warning'
                          }
                          style={{ marginInlineEnd: 0 }}
                        >
                          {notificationTemplatePreview.status === 'ready'
                            ? t('alerts.notificationTemplateReady')
                            : t('alerts.notificationTemplateAttention')}
                        </Tag>
                      </Space>
                    ),
                    children: (
                      <>
                        <Flex
                          align="center"
                          justify="space-between"
                          gap={8}
                          style={{ marginBottom: 8 }}
                        >
                          <div>{t('alerts.notificationTemplateVariables')}</div>
                          <Button size="small" onClick={applyDefaultNotificationTemplate}>
                            {t('alerts.notificationTemplateApplyDefault')}
                          </Button>
                        </Flex>
                        <Flex gap={6} wrap="wrap" style={{ marginBottom: 8 }}>
                          {notificationTemplateVariables.map((variable) => (
                            <Tag
                              key={variable}
                              role="button"
                              tabIndex={0}
                              style={{ cursor: 'pointer' }}
                              onClick={() => insertNotificationTemplateVariable(variable)}
                              onKeyDown={(event) => {
                                if (event.key === 'Enter' || event.key === ' ') {
                                  event.preventDefault();
                                  insertNotificationTemplateVariable(variable);
                                }
                              }}
                            >
                              {`$\{${variable}}`}
                            </Tag>
                          ))}
                        </Flex>
                        <Form.Item name="notificationTemplate" noStyle>
                          <TextArea
                            ref={notificationTemplateRef}
                            aria-label={t('alerts.notificationTemplate')}
                            placeholder="[${level}] ${title} - ${description}\nLabels: ${labels}"
                            rows={3}
                            maxLength={4000}
                            showCount
                          />
                        </Form.Item>
                        <Card
                          size="small"
                          title={t('alerts.notificationTemplatePreview')}
                          variant="borderless"
                          style={{ background: token.colorFillQuaternary, marginTop: 12 }}
                          styles={{ body: { padding: 12 } }}
                        >
                          <Typography.Paragraph
                            style={{
                              whiteSpace: 'pre-wrap',
                              overflowWrap: 'anywhere',
                              padding: 12,
                              marginBottom: 12,
                              border: `1px solid ${token.colorBorderSecondary}`,
                              borderRadius: 8,
                              background: token.colorBgContainer,
                            }}
                          >
                            {notificationTemplatePreview.rendered ||
                              t('alerts.notificationTemplateEmptyPreview')}
                          </Typography.Paragraph>
                          <Flex gap={6} wrap="wrap" style={{ marginBottom: 12 }}>
                            <Tag>
                              {t('alerts.notificationTemplateLength', {
                                length: notificationTemplatePreview.length,
                                max: notificationTemplatePreview.maxLength,
                              })}
                            </Tag>
                            <Tag
                              color={
                                notificationTemplatePreview.usedVariables.length
                                  ? 'blue'
                                  : 'default'
                              }
                            >
                              {t('alerts.notificationTemplateUsedVariables', {
                                variables:
                                  notificationTemplatePreview.usedVariables.join(', ') || '-',
                              })}
                            </Tag>
                            {notificationTemplatePreview.unknownVariables.map((variable) => (
                              <Tag key={variable} color="orange">{`\${${variable}}`}</Tag>
                            ))}
                          </Flex>
                          {notificationTemplatePreview.issues.length > 0 ? (
                            <Alert
                              showIcon
                              type={
                                notificationTemplatePreview.status === 'ready' ? 'info' : 'warning'
                              }
                              message={t('alerts.notificationTemplateIssues')}
                              description={
                                <Space direction="vertical" size={2}>
                                  {notificationTemplatePreview.issues.map((issue) => (
                                    <Typography.Text
                                      key={`${issue.code}-${issue.variables?.join(',')}`}
                                    >
                                      {templateIssueText(issue)}
                                    </Typography.Text>
                                  ))}
                                </Space>
                              }
                            />
                          ) : (
                            <Alert
                              showIcon
                              type="success"
                              message={t('alerts.notificationTemplateNoIssue')}
                            />
                          )}
                        </Card>
                      </>
                    ),
                  },
                ]}
              />
            </div>
          </div>
        </Form>
      </Modal>
    </div>
  );
};

// Route changes reuse this page component. A domain owns its editor, metric requests,
// test results and mutation state as well as its list; none may leak into the other domain.
// The stable key preserves edits during navigation that stays within the same domain.
const AlertsPage = ({ domain = 'CLUSTER', embedded = false }: AlertsPageProps) => (
  <AlertsPageContent key={domain} domain={domain} embedded={embedded} />
);

export default AlertsPage;

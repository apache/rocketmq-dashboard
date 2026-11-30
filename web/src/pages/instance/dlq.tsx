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

import { useEffect, useMemo, useRef, useState } from 'react';
import {
  Alert,
  Card,
  Table,
  Button,
  Input,
  Space,
  Flex,
  Modal,
  DatePicker,
  Tooltip,
  Typography,
  message,
} from 'antd';
import { MagnifyingGlass, Eye, ArrowsCounterClockwise, Download } from '@phosphor-icons/react';
import type { ColumnsType } from 'antd/es/table';
import dayjs from 'dayjs';
import type { Dayjs } from 'dayjs';
import PageHeader from '../../components/PageHeader';
import InfoBanner from '../../components/InfoBanner';
import { InstanceSelect } from '../../components/InstanceSelect';
import { useLang } from '../../i18n/LangContext';
import type { DLQGroup, DLQMessage, DLQResendResult } from '../../api/message';
import {
  exportDLQExcel,
  listDLQGroups,
  listDLQMessages,
  resendDLQ,
  resendDLQSelected,
} from '../../services/messageService';
import { useInstanceFilter } from '../../hooks/useInstanceFilter';
import { buildCsv, downloadBlob, downloadCsv, type CsvColumn } from '../../utils/download';
import { describeThrownMessage } from '../../utils/apiError';
import { formatUtcDateTime } from '../../utils/format';
import { tableScrollX } from '../../utils/table';

const { Text } = Typography;
const { RangePicker } = DatePicker;
const DEFAULT_LOAD_ERROR = '死信队列加载失败，请稍后重试';
const DEFAULT_RETRY_ERROR = '提交重投任务失败，请稍后重试';

/* ─── Helpers ─── */

export const formatDateTime = (value?: string | number | null): string => {
  if (value === undefined || value === null || value === '') return '-';
  const d = new Date(value);
  if (Number.isNaN(d.getTime())) return '-';
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`;
};

const DLQ_EXPORT_COLUMNS: CsvColumn<DLQGroup>[] = [
  { header: 'Group Name', value: (group) => group.groupName },
  { header: 'DLQ Topic', value: (group) => group.dlqTopic },
  { header: 'Message Count', value: (group) => group.messageCount },
  { header: 'Retry Count', value: (group) => group.retryCount },
  { header: 'Status', value: (group) => group.status },
  { header: 'Last Enqueue Time', value: (group) => formatUtcDateTime(group.lastEnqueueTime) },
];

const exportDLQGroups = (groups: DLQGroup[], filename: string) => {
  downloadCsv(filename, buildCsv(DLQ_EXPORT_COLUMNS, groups));
};

/* ═══════════════════════════════════════════
   DLQPage
   ═══════════════════════════════════════════ */
const DLQPage = () => {
  const { t } = useLang();
  const { selectedInstanceId, selectInstance, instanceOptions, instancesFailed, reloadInstances } =
    useInstanceFilter();
  const [groups, setGroups] = useState<DLQGroup[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const [loading, setLoading] = useState(true);
  const [refreshKey, setRefreshKey] = useState(0);
  const [search, setSearch] = useState('');
  const [retryModalOpen, setRetryModalOpen] = useState(false);
  const [retryGroup, setRetryGroup] = useState<DLQGroup | null>(null);
  const [retryRange, setRetryRange] = useState<[Dayjs, Dayjs]>([
    dayjs().subtract(1, 'day'),
    dayjs(),
  ]);
  // Time range applied to dead-letter message exports. Kept page-level and
  // visible so users know exactly which window the export covers instead of
  // silently falling back to the backend's last-hour default.
  const [exportRange, setExportRange] = useState<[Dayjs, Dayjs]>([
    dayjs().subtract(1, 'day'),
    dayjs(),
  ]);
  const [retryTargetTopic, setRetryTargetTopic] = useState('');
  const [retrySubmitting, setRetrySubmitting] = useState(false);
  const [detailGroup, setDetailGroup] = useState<DLQGroup | null>(null);
  const [selectedGroupNames, setSelectedGroupNames] = useState<string[]>([]);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [retryError, setRetryError] = useState<string | null>(null);
  const [detailOpen, setDetailOpen] = useState(false);
  const [detailMessages, setDetailMessages] = useState<DLQMessage[]>([]);
  const [detailTotal, setDetailTotal] = useState(0);
  const [detailPage, setDetailPage] = useState(1);
  const [detailPageSize, setDetailPageSize] = useState(20);
  const [detailLoading, setDetailLoading] = useState(false);
  const [detailSelectedMsgIds, setDetailSelectedMsgIds] = useState<string[]>([]);
  const [detailResending, setDetailResending] = useState(false);
  const [detailError, setDetailError] = useState<string | null>(null);
  // The time window the drawer was OPENED with. The group-level picker above stays live for
  // group-level export, but the open drawer's rows, banner and export/resend must agree with each
  // other: letting the picker mutate them mid-session showed one window in the banner, another in
  // the table and a third in the downloaded file.
  const [detailRange, setDetailRange] = useState<[Dayjs, Dayjs]>(exportRange);
  const detailRequestIdRef = useRef(0);
  const detailPaginationRef = useRef({ page: 1, pageSize: 20 });
  const detailResendRequestIdRef = useRef(0);
  const retryRequestIdRef = useRef(0);
  const groupRequestIdRef = useRef(0);
  const retryInFlightRef = useRef(false);
  const detailResendInFlightRef = useRef(false);

  useEffect(
    () => () => {
      retryRequestIdRef.current += 1;
      detailRequestIdRef.current += 1;
      detailResendRequestIdRef.current += 1;
    },
    [],
  );

  // The retry dialog owns a group name that is meaningful only for the
  // currently selected instance. Clear all instance-scoped state before
  // starting the next request so an old group cannot be retried on a new
  // instance while that request is in flight. Done as render-time state
  // adjustment (rather than inside the load effect) so state is reset
  // before the next fetch without cascading effect renders.
  const scopeKey = `${selectedInstanceId}:${refreshKey}`;
  const [prevScopeKey, setPrevScopeKey] = useState(scopeKey);
  if (prevScopeKey !== scopeKey) {
    setPrevScopeKey(scopeKey);
    setGroups([]);
    setTotal(0);
    setPage(1);
    setSelectedGroupNames([]);
    setDetailOpen(false);
    setDetailGroup(null);
    setDetailMessages([]);
    setDetailTotal(0);
    setDetailPage(1);
    setDetailSelectedMsgIds([]);
    setDetailLoading(false);
    setDetailResending(false);
    setDetailError(null);
    setRetryModalOpen(false);
    setRetryGroup(null);
    setRetryTargetTopic('');
    setRetryError(null);
    setLoadError(null);
    setLoading(true);
  }

  // The search term filters the group list of one instance only, so switching
  // instances has to drop it — otherwise the first request for the new instance
  // is filtered by a term that can never match there. Kept separate from the
  // `scopeKey` block above on purpose: that key also moves when a completed
  // retry bumps `refreshKey`, and a reload of the same instance must keep the
  // term the user is still working with.
  const [prevInstanceId, setPrevInstanceId] = useState(selectedInstanceId);
  if (prevInstanceId !== selectedInstanceId) {
    setPrevInstanceId(selectedInstanceId);
    setSearch('');
  }

  useEffect(() => {
    const requestId = ++groupRequestIdRef.current;

    if (!selectedInstanceId) {
      void Promise.resolve().then(() => {
        if (groupRequestIdRef.current !== requestId) return;
        setLoading(false);
      });
      return;
    }

    // Clear `loading` inside the same callback as the data updates so rows and
    // the cleared spinner commit in one batched render — otherwise rows can be
    // visible for a render while the spin overlay still blocks pointer events.
    void listDLQGroups(selectedInstanceId, search || undefined, page, pageSize)
      .then((result) => {
        if (groupRequestIdRef.current === requestId) {
          setGroups(result.items);
          setTotal(result.total);
          setLoadError(null);
          const availableGroups = new Set(
            result.items.filter((group) => group.messageCount > 0).map((group) => group.groupName),
          );
          setSelectedGroupNames((selected) =>
            selected.filter((groupName) => availableGroups.has(groupName)),
          );
          setLoading(false);
        }
      })
      .catch((error) => {
        if (groupRequestIdRef.current === requestId) {
          setLoadError(describeThrownMessage(error) || DEFAULT_LOAD_ERROR);
          setLoading(false);
        }
      });
  }, [refreshKey, selectedInstanceId, search, page, pageSize]);

  useEffect(
    () => () => {
      groupRequestIdRef.current += 1;
    },
    [],
  );

  const selectedGroups = useMemo(() => {
    const selected = new Set(selectedGroupNames);
    return groups.filter((group) => selected.has(group.groupName));
  }, [groups, selectedGroupNames]);

  /* ─── Handlers ─── */
  const handleInstanceChange = (instanceId: string) => {
    retryRequestIdRef.current += 1;
    detailRequestIdRef.current += 1;
    detailResendRequestIdRef.current += 1;
    retryInFlightRef.current = false;
    detailResendInFlightRef.current = false;
    setRetrySubmitting(false);
    setDetailResending(false);
    selectInstance(instanceId);
  };

  const openRetryModal = (group: DLQGroup) => {
    setRetryGroup(group);
    setRetryRange([dayjs().subtract(1, 'day'), dayjs()]);
    setRetryTargetTopic('');
    setRetryError(null);
    setRetryModalOpen(true);
  };

  const showResendFailures = (result: DLQResendResult) => {
    const summaryKey =
      result.outcome === 'FAILED' ? 'dlq.resendFailedSummary' : 'dlq.resendPartialSummary';
    const summary = t(summaryKey, { resent: result.resent, failed: result.failed });
    const failures = result.failures ?? [];
    if (failures.length === 0) {
      if (result.outcome === 'FAILED') {
        message.error(summary);
      } else {
        message.warning(summary);
      }
      return;
    }

    const openFailureModal = result.outcome === 'FAILED' ? Modal.error : Modal.warning;
    openFailureModal({
      title: summary,
      width: 720,
      content: (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          <Text strong>{t('dlq.failureDetails')}</Text>
          <div role="list" style={{ maxHeight: 360, overflowY: 'auto' }}>
            {failures.map((failure, index) => (
              <div
                role="listitem"
                key={`${failure.msgId}-${index}`}
                style={{ borderBottom: '1px solid #f0f0f0', padding: '8px 0' }}
              >
                <div>
                  <Text type="secondary">{t('dlq.failureMessageId')}: </Text>
                  <Text code>{failure.msgId || '-'}</Text>
                </div>
                <div>
                  <Text type="secondary">{t('dlq.failureTargetTopic')}: </Text>
                  <Text code>{failure.targetTopic || '-'}</Text>
                </div>
                <div>
                  <Text type="secondary">{t('dlq.failureReason')}: </Text>
                  <Text>{failure.reason}</Text>
                </div>
              </div>
            ))}
          </div>
          {result.failuresTruncated && (
            <Alert type="warning" showIcon message={t('dlq.failureDetailsTruncated')} />
          )}
        </Space>
      ),
    });
  };

  const handleRetry = async () => {
    if (!retryTargetTopic) {
      message.warning('请输入目标 Topic');
      return;
    }
    if (!retryGroup || !selectedInstanceId) return;
    if (retryInFlightRef.current || detailResendInFlightRef.current) return;

    retryInFlightRef.current = true;
    const requestId = retryRequestIdRef.current + 1;
    retryRequestIdRef.current = requestId;
    const groupName = retryGroup.groupName;
    const targetTopic = retryTargetTopic;
    setRetrySubmitting(true);
    setRetryError(null);
    try {
      const result = await resendDLQ({
        instanceId: selectedInstanceId,
        groupName,
        startTime: retryRange[0].valueOf(),
        endTime: retryRange[1].valueOf(),
        targetTopic,
      });
      if (retryRequestIdRef.current !== requestId) return;
      setRefreshKey((key) => key + 1);
      if (result.failed > 0) {
        showResendFailures(result);
        if (result.scanIncomplete) {
          message.warning(
            `重投扫描不完整：${result.failedQueueCount ?? 0} 个队列无法扫描，已重投 ${result.resent} 条`,
          );
        }
      } else if (result.scanIncomplete) {
        message.warning(
          `重投扫描不完整：${result.failedQueueCount ?? 0} 个队列无法扫描，已重投 ${result.resent} 条`,
        );
      } else {
        message.success(`重投完成：${groupName} → ${targetTopic}（${result.resent} 条）`);
      }
      setRetryModalOpen(false);
      setRetryGroup(null);
      setRetryError(null);
    } catch (error) {
      if (retryRequestIdRef.current === requestId) {
        setRetryError(describeThrownMessage(error) || DEFAULT_RETRY_ERROR);
      }
    } finally {
      if (retryRequestIdRef.current === requestId) {
        retryInFlightRef.current = false;
        setRetrySubmitting(false);
      }
    }
  };

  const handleExport = async (group: DLQGroup) => {
    try {
      const { blob, meta } = await exportDLQExcel({
        instanceId: selectedInstanceId,
        groupName: group.groupName,
        startTime: exportRange[0].valueOf(),
        endTime: exportRange[1].valueOf(),
      });
      downloadBlob(blob, `${group.groupName}-dlq-messages.xlsx`);
      if (meta.truncated || meta.failedQueueCount > 0) {
        message.warning(
          `导出可能不完整：${meta.failedQueueCount} 个队列无法扫描，导出上限 ${meta.limit} 条`,
        );
      } else {
        message.success(`已导出 ${group.groupName} 的死信消息（${blob.size} 字节）`);
      }
    } catch (error) {
      message.error(describeThrownMessage(error) || '导出死信消息失败，请稍后重试');
    }
  };

  const handleBatchExport = () => {
    if (selectedGroups.length === 0) return;
    exportDLQGroups(selectedGroups, 'dlq-groups.csv');
  };

  /* ─── DLQ Message Details Modal ─── */
  const openDetailModal = (group: DLQGroup) => {
    detailRequestIdRef.current += 1;
    detailResendRequestIdRef.current += 1;
    detailResendInFlightRef.current = false;
    setDetailResending(false);
    setDetailGroup(group);
    setDetailOpen(true);
    setDetailPage(1);
    // The drawer now belongs to another group: its rows, and the total the export and the
    // pagination are driven by, must not survive from the group that was open before.
    setDetailMessages([]);
    setDetailTotal(0);
    setDetailSelectedMsgIds([]);
    setDetailError(null);
    setDetailRange([exportRange[0], exportRange[1]]);
    void loadDetailMessages(group, 1, detailPageSize, exportRange);
  };

  const loadDetailMessages = async (
    group: DLQGroup,
    page: number,
    pageSize: number,
    range: [Dayjs, Dayjs] = detailRange,
  ) => {
    if (!selectedInstanceId) return;
    const requestId = detailRequestIdRef.current + 1;
    detailRequestIdRef.current = requestId;
    detailPaginationRef.current = { page, pageSize };
    setDetailLoading(true);
    setDetailError(null);
    try {
      const result = await listDLQMessages({
        instanceId: selectedInstanceId,
        groupName: group.groupName,
        startTime: range[0].valueOf(),
        endTime: range[1].valueOf(),
        page,
        pageSize,
      });
      if (detailRequestIdRef.current !== requestId) return;
      // A resend removes messages from the DLQ topic, so the reloaded page can end up past the
      // last page; fall back to the last page instead of showing an emptied one.
      if (result.items.length === 0 && result.total > 0 && page > 1) {
        const lastPage = Math.max(1, Math.ceil(result.total / pageSize));
        if (page > lastPage) {
          await loadDetailMessages(group, lastPage, pageSize);
          return;
        }
      }
      setDetailMessages(result.items);
      setDetailTotal(result.total);
      setDetailPage(page);
    } catch (error) {
      if (detailRequestIdRef.current === requestId) {
        setDetailError(describeThrownMessage(error) || '死信消息明细加载失败，请稍后重试');
      }
    } finally {
      if (detailRequestIdRef.current === requestId) {
        setDetailLoading(false);
      }
    }
  };

  const resendSelectedMessages = async (msgIds: string[]) => {
    if (!selectedInstanceId || !detailGroup || msgIds.length === 0) return;
    if (retryInFlightRef.current || detailResendInFlightRef.current) return;
    detailResendInFlightRef.current = true;
    const requestId = detailResendRequestIdRef.current + 1;
    detailResendRequestIdRef.current = requestId;
    const instanceId = selectedInstanceId;
    const group = detailGroup;
    setDetailResending(true);
    setDetailError(null);
    try {
      const result = await resendDLQSelected({
        instanceId,
        groupName: group.groupName,
        msgIds,
      });
      if (detailResendRequestIdRef.current !== requestId) return;
      // The server reports `matched` separately from `resent`: a selected message that can no
      // longer be resolved (purged, broker gone) is dropped with failed=0, and a queue that could
      // not be scanned is reported separately too. Mirror the time-range resend handler: never show
      // the success toast unless every selected message was matched and resent.
      const unmatched = msgIds.length - result.matched;
      if (result.failed > 0) {
        showResendFailures(result);
        // `showResendFailures` only reports resent + failed, so the partial-match information
        // would be dropped on this path. Emit the same supplementary warning as the branches
        // below, mirroring the time-range resend handler which also warns on top of the failure
        // summary when its scan was incomplete.
        if (unmatched > 0 || result.scanIncomplete) {
          message.warning(
            t(unmatched > 0 ? 'dlq.resendUnmatchedSummary' : 'dlq.resendScanIncompleteSummary', {
              resent: result.resent,
              unmatched,
              queues: result.failedQueueCount ?? 0,
            }),
          );
        }
      } else if (unmatched > 0) {
        message.warning(t('dlq.resendUnmatchedSummary', { resent: result.resent, unmatched }));
      } else if (result.scanIncomplete) {
        message.warning(
          t('dlq.resendScanIncompleteSummary', {
            resent: result.resent,
            queues: result.failedQueueCount ?? 0,
          }),
        );
      } else {
        message.success(`重发完成：成功 ${result.resent} 条`);
      }
      // A resend may finish after the operator has paged elsewhere in this drawer.
      // Refresh the current query and retain selections made since the submitted batch.
      setDetailSelectedMsgIds((selected) => selected.filter((id) => !msgIds.includes(id)));
      const currentPagination = detailPaginationRef.current;
      await loadDetailMessages(group, currentPagination.page, currentPagination.pageSize);
    } catch (error) {
      if (detailResendRequestIdRef.current === requestId) {
        setDetailError(describeThrownMessage(error) || '重发死信消息失败，请稍后重试');
      }
    } finally {
      if (detailResendRequestIdRef.current === requestId) {
        detailResendInFlightRef.current = false;
        setDetailResending(false);
      }
    }
  };

  const exportDetailExcel = async () => {
    if (!selectedInstanceId || !detailGroup) return;
    try {
      const { blob, meta } = await exportDLQExcel({
        instanceId: selectedInstanceId,
        groupName: detailGroup.groupName,
        startTime: detailRange[0].valueOf(),
        endTime: detailRange[1].valueOf(),
        msgIds: detailSelectedMsgIds.length > 0 ? detailSelectedMsgIds : undefined,
      });
      downloadBlob(blob, `${detailGroup.groupName}-dlq-messages.xlsx`);
      // The selection is a filter over the scanned window, so the sheet can hold fewer rows than
      // were ticked (a message outside the window, or already resent by someone else). The server
      // reports what it wrote; go by that instead of the request.
      const selectedCount = meta.selectedRows ?? detailSelectedMsgIds.length;
      const exportedRows = meta.exportedRows;
      const missingSelectedRows =
        exportedRows === undefined ? 0 : Math.max(0, selectedCount - exportedRows);
      if (meta.truncated || meta.failedQueueCount > 0) {
        message.warning(
          `导出可能不完整：${meta.failedQueueCount} 个队列无法扫描，导出上限 ${meta.limit} 条`,
        );
      } else if (missingSelectedRows > 0) {
        message.warning(
          `选中的 ${selectedCount} 条死信消息中有 ${missingSelectedRows} 条不在导出窗口内，未写入文件`,
        );
      } else {
        message.success(
          `已导出 ${selectedCount > 0 ? `选中的 ${exportedRows ?? selectedCount} 条` : '全部'}死信消息（${blob.size} 字节）`,
        );
      }
    } catch (error) {
      message.error(describeThrownMessage(error) || '导出死信消息失败，请稍后重试');
    }
  };

  /* ─── Table Columns ─── */
  const columns: ColumnsType<DLQGroup> = [
    {
      title: 'Group 名称',
      dataIndex: 'groupName',
      key: 'groupName',
      minWidth: 200,
      ellipsis: true,
      sorter: (a, b) => a.groupName.localeCompare(b.groupName),
      render: (name: string) => (
        <Tooltip title={name}>
          <Text strong style={{ fontSize: 14 }}>
            {name}
          </Text>
        </Tooltip>
      ),
    },
    {
      title: 'DLQ Topic',
      dataIndex: 'dlqTopic',
      key: 'dlqTopic',
      // 唯一可伸展列：容器比表宽时余量集中在此，其余列保持声明宽度
      minWidth: 240,
      ellipsis: true,
      render: (topic: string) => (
        <Tooltip title={topic}>
          <Text style={{ fontSize: 14, fontFamily: 'monospace' }}>{topic}</Text>
        </Tooltip>
      ),
    },
    {
      title: '死信数量',
      dataIndex: 'messageCount',
      key: 'messageCount',
      width: 100,
      align: 'right',
      sorter: (a, b) => a.messageCount - b.messageCount,
      render: (count: number, record: DLQGroup) => (
        <Text
          style={{
            fontFamily: 'monospace',
            fontWeight: 600,
            color:
              record.statsAvailable === false
                ? undefined
                : count > 50
                  ? '#ff4d4f'
                  : count > 0
                    ? '#fa8c16'
                    : undefined,
          }}
        >
          {record.statsAvailable === false ? '不可用' : count.toLocaleString()}
        </Text>
      ),
    },
    {
      title: '最近入队时间',
      dataIndex: 'lastEnqueueTime',
      key: 'lastEnqueueTime',
      width: 156,
      sorter: (a, b) => (a.lastEnqueueTime || '').localeCompare(b.lastEnqueueTime || ''),
      render: (time?: string | null) => (
        <Text type="secondary" style={{ fontSize: 14 }}>
          {formatUtcDateTime(time)}
        </Text>
      ),
    },
    {
      title: '操作',
      key: 'actions',
      width: 280,
      render: (_: unknown, record: DLQGroup) => (
        <Flex gap={6} justify="flex-end">
          <Button
            size="small"
            icon={<Eye size={14} />}
            style={{ borderColor: '#1677ff', color: '#1677ff' }}
            onClick={() => openDetailModal(record)}
          >
            消息明细
          </Button>
          <Button
            size="small"
            icon={<ArrowsCounterClockwise size={14} />}
            style={{ borderColor: '#fa8c16', color: '#fa8c16' }}
            onClick={() => openRetryModal(record)}
            disabled={record.statsAvailable === false || record.messageCount === 0}
          >
            重投消息
          </Button>
          <Button
            size="small"
            icon={<Download size={14} />}
            style={{ borderColor: '#52c41a', color: '#52c41a' }}
            onClick={() => handleExport(record)}
            disabled={record.statsAvailable === false || record.messageCount === 0}
          >
            导出
          </Button>
        </Flex>
      ),
    },
  ];

  /* ─── Detail Modal Columns ─── */
  const detailColumns: ColumnsType<DLQMessage> = [
    {
      title: 'Message ID',
      dataIndex: 'msgId',
      key: 'msgId',
      // monospace 32 字符 + 复制图标实测 min-content ~306，不加 ellipsis 会把整表撑出弹窗
      // （实测表 1210 > 弹窗 body 1132，用户约定 2026-10-16 弹窗巡检）
      width: 240,
      ellipsis: { showTitle: true },
      render: (msgId: string) => (
        <Text copyable style={{ fontFamily: 'monospace', fontSize: 14 }}>
          {msgId}
        </Text>
      ),
    },
    {
      title: 'Queue',
      key: 'queue',
      width: 90,
      render: (_: unknown, record: DLQMessage) => (
        <Text style={{ fontFamily: 'monospace' }}>{record.queueId}</Text>
      ),
    },
    {
      title: 'Offset',
      dataIndex: 'offset',
      key: 'offset',
      width: 90,
      render: (offset: number) => <Text style={{ fontFamily: 'monospace' }}>{offset}</Text>,
    },
    {
      title: '重投次数',
      dataIndex: 'reconsumeTimes',
      key: 'reconsumeTimes',
      width: 90,
      render: (reconsumeTimes?: number) => (
        <Text style={{ fontFamily: 'monospace' }}>{reconsumeTimes ?? '-'}</Text>
      ),
    },
    {
      title: '入队时间',
      dataIndex: 'storeTime',
      key: 'storeTime',
      // monospace 时间戳 19 字符实测 ~160 + padding，160 会截断
      width: 176,
      render: (storeTime: number) => (
        <Text style={{ fontFamily: 'monospace', fontSize: 14 }}>{formatDateTime(storeTime)}</Text>
      ),
    },
    {
      title: 'Keys',
      dataIndex: 'keys',
      key: 'keys',
      width: 140,
      ellipsis: true,
      render: (keys: string | null) => keys ?? '-',
    },
    {
      title: 'Body',
      dataIndex: 'body',
      key: 'body',
      width: 220,
      ellipsis: true,
      render: (body: string | null) => (
        <Text type="secondary" style={{ fontSize: 14 }}>
          {body && body.length > 80 ? `${body.slice(0, 80)}…` : (body ?? '-')}
        </Text>
      ),
    },
    {
      title: '操作',
      key: 'actions',
      width: 100,
      render: (_: unknown, record: DLQMessage) => (
        <Button
          size="small"
          icon={<ArrowsCounterClockwise size={13} />}
          loading={detailResending}
          onClick={() => void resendSelectedMessages([record.msgId])}
        >
          重发
        </Button>
      ),
    },
  ];

  /* ═══════════════════════════════════════════
     Render
     ═══════════════════════════════════════════ */
  return (
    <div style={{ padding: 24 }}>
      <PageHeader title={t('dlq.title')} subtitle="管理消费失败进入死信队列的消息" />

      {/* ── Filter Bar ── */}
      <Flex justify="space-between" align="center" style={{ marginBottom: 16 }}>
        <Space size={12} wrap>
          <InstanceSelect
            value={selectedInstanceId || undefined}
            onChange={handleInstanceChange}
            options={instanceOptions}
            style={{ width: 220 }}
            failed={instancesFailed}
            onRetry={reloadInstances}
          />
          <Input.Search
            placeholder="搜索 Group 名称或 DLQ Topic"
            allowClear
            value={search}
            onChange={(e) => {
              setSearch(e.target.value);
              setPage(1);
            }}
            onSearch={(value) => {
              setSearch(value);
              setPage(1);
            }}
            style={{ width: 320 }}
            prefix={<MagnifyingGlass size={14} color="#9CA3AF" />}
          />
          <Space size={8}>
            <Text type="secondary" style={{ fontSize: 14 }}>
              导出时间范围
            </Text>
            <RangePicker
              showTime
              format="YYYY-MM-DD HH:mm:ss"
              allowClear={false}
              value={exportRange}
              onChange={(vals) => {
                if (vals && vals[0] && vals[1]) {
                  setExportRange([vals[0], vals[1]]);
                }
              }}
              style={{ width: 380 }}
            />
          </Space>
        </Space>
        <Button
          icon={<Download size={16} />}
          disabled={selectedGroups.length === 0}
          onClick={handleBatchExport}
        >
          {t('message.batchExport')}
          {selectedGroups.length > 0 ? ` (${selectedGroups.length})` : ''}
        </Button>
      </Flex>

      {loadError && (
        <Alert showIcon type="warning" message={loadError} style={{ marginBottom: 16 }} />
      )}

      {/* ── Table ── */}
      <Card styles={{ body: { padding: 0 } }}>
        <Table
          columns={columns}
          dataSource={groups}
          rowKey="groupName"
          loading={loading}
          rowSelection={{
            selectedRowKeys: selectedGroupNames,
            preserveSelectedRowKeys: true,
            onChange: (keys) => setSelectedGroupNames(keys.map(String)),
            getCheckboxProps: (record) => ({
              disabled: record.statsAvailable === false || record.messageCount === 0,
            }),
          }}
          pagination={{
            current: page,
            pageSize,
            total,
            showSizeChanger: true,
            pageSizeOptions: [20, 50, 100],
            showTotal: (totalCount) => `共 ${totalCount} 个 Group`,
            onChange: (nextPage, nextPageSize) => {
              setPage(nextPage);
              setPageSize(nextPageSize);
              setSelectedGroupNames([]);
            },
          }}
          size="small"
          tableLayout="fixed"
          scroll={{ x: tableScrollX(columns, { selection: true }) }}
        />
      </Card>

      {/* ═══════════════════════════════════════════
         Retry Modal
         ═══════════════════════════════════════════ */}
      <Modal
        title={
          <Space>
            <ArrowsCounterClockwise size={18} color="#fa8c16" />
            <span>重投死信消息</span>
          </Space>
        }
        open={retryModalOpen}
        onCancel={() => {
          if (retryInFlightRef.current) return;
          setRetryModalOpen(false);
          setRetryGroup(null);
          setRetryError(null);
        }}
        onOk={handleRetry}
        confirmLoading={retrySubmitting}
        cancelButtonProps={{ disabled: retrySubmitting }}
        closable={!retrySubmitting}
        keyboard={!retrySubmitting}
        maskClosable={!retrySubmitting}
        okText="确认重投"
        cancelText="取消"
        width={520}
        destroyOnHidden
      >
        {retryGroup && (
          <div style={{ marginTop: 16 }}>
            {retryError && (
              <Alert showIcon type="warning" message={retryError} style={{ marginBottom: 16 }} />
            )}

            <div
              style={{
                marginBottom: 16,
                padding: '12px 16px',
                background: '#fff7e6',
                borderRadius: 8,
                border: '1px solid #ffd591',
              }}
            >
              <Text type="warning" style={{ fontSize: 14 }}>
                ⚠️ 重投操作将把死信消息重新发送到指定 Topic，请确认目标 Topic 正确。
              </Text>
            </div>

            <div style={{ marginBottom: 16 }}>
              <Text type="secondary" style={{ fontSize: 14, display: 'block', marginBottom: 4 }}>
                源 Group
              </Text>
              <Text strong style={{ fontSize: 14 }}>
                {retryGroup.groupName}
              </Text>
            </div>

            <div style={{ marginBottom: 16 }}>
              <Text type="secondary" style={{ fontSize: 14, display: 'block', marginBottom: 4 }}>
                死信数量
              </Text>
              <Text strong style={{ fontSize: 14, color: '#fa8c16' }}>
                {retryGroup.messageCount.toLocaleString()} 条
              </Text>
            </div>

            <div style={{ marginBottom: 16 }}>
              <Text type="secondary" style={{ fontSize: 14, display: 'block', marginBottom: 8 }}>
                重投时间范围
              </Text>
              <RangePicker
                showTime
                style={{ width: '100%' }}
                allowClear={false}
                value={retryRange}
                onChange={(vals) => {
                  if (vals && vals[0] && vals[1]) {
                    setRetryRange([vals[0], vals[1]]);
                  }
                }}
                format="YYYY-MM-DD HH:mm:ss"
              />
            </div>

            <div>
              <Text type="secondary" style={{ fontSize: 14, display: 'block', marginBottom: 8 }}>
                目标 Topic
              </Text>
              <Input
                placeholder="输入目标 Topic 名称"
                value={retryTargetTopic}
                onChange={(e) => setRetryTargetTopic(e.target.value)}
              />
            </div>
          </div>
        )}
      </Modal>

      {/* ═══════════════════════════════════════════
         Message Detail Modal
         ═══════════════════════════════════════════ */}
      <Modal
        title={detailGroup ? `DLQ 消息明细 · ${detailGroup.groupName}` : 'DLQ 消息明细'}
        // 8 列 monospace 数据实测需 ~1146（含 Message ID ellipsis 后），1180 弹窗的 body 只有
        // 1132 装不下；加宽到 1280（1600 视口仍留 32px 边距）
        width="min(1280px, calc(100vw - 32px))"
        open={detailOpen}
        onCancel={() => {
          detailRequestIdRef.current += 1;
          detailResendRequestIdRef.current += 1;
          detailResendInFlightRef.current = false;
          setDetailResending(false);
          setDetailOpen(false);
          setDetailGroup(null);
          setDetailMessages([]);
          setDetailSelectedMsgIds([]);
          setDetailError(null);
        }}
        footer={null}
        destroyOnHidden
        styles={{
          body: { maxHeight: 'calc(100vh - 240px)', overflowY: 'auto', overflowX: 'hidden' },
        }}
      >
        {detailGroup && (
          <>
            <Flex
              justify="space-between"
              align="flex-start"
              wrap="wrap"
              gap={12}
              style={{ marginBottom: 16 }}
            >
              <Space size={24} wrap>
                <div>
                  <Text
                    type="secondary"
                    style={{ fontSize: 14, display: 'block', marginBottom: 4 }}
                  >
                    DLQ Topic
                  </Text>
                  <Text copyable style={{ fontFamily: 'monospace' }}>
                    {detailGroup.dlqTopic}
                  </Text>
                </div>
                <div>
                  <Text
                    type="secondary"
                    style={{ fontSize: 14, display: 'block', marginBottom: 4 }}
                  >
                    死信数量
                  </Text>
                  <Text
                    strong
                    style={{ color: detailGroup.messageCount > 0 ? '#fa8c16' : undefined }}
                  >
                    {detailGroup.statsAvailable === false
                      ? '不可用'
                      : detailGroup.messageCount.toLocaleString()}
                  </Text>
                </div>
                <div>
                  <Text
                    type="secondary"
                    style={{ fontSize: 14, display: 'block', marginBottom: 4 }}
                  >
                    最近入队时间
                  </Text>
                  <Text style={{ fontFamily: 'monospace' }}>
                    {formatUtcDateTime(detailGroup.lastEnqueueTime)}
                  </Text>
                </div>
              </Space>
              <Button
                icon={<Download size={15} />}
                disabled={detailTotal === 0}
                onClick={() => void exportDetailExcel()}
              >
                {detailSelectedMsgIds.length > 0
                  ? `导出选中 (${detailSelectedMsgIds.length})`
                  : '导出全部'}
              </Button>
            </Flex>

            <InfoBanner
              description={`明细按打开抽屉时的「导出时间范围」查询（${detailRange[0].format('YYYY-MM-DD HH:mm:ss')} ~ ${detailRange[1].format('YYYY-MM-DD HH:mm:ss')}）。勾选后可单条或批量重发、导出 Excel；关闭抽屉后重新打开即应用新的时间范围。`}
            />

            {detailError && (
              <Alert showIcon type="warning" message={detailError} style={{ marginBottom: 16 }} />
            )}

            <Table<DLQMessage>
              rowKey="msgId"
              size="small"
              loading={detailLoading}
              dataSource={detailMessages}
              expandable={{
                expandedRowRender: (record) =>
                  record.properties && Object.keys(record.properties).length > 0 ? (
                    <div style={{ padding: '4px 0' }}>
                      {record.propertiesTruncated && (
                        <Text
                          type="warning"
                          style={{ fontSize: 14, display: 'block', marginBottom: 4 }}
                        >
                          属性过多或单值过长，服务端已截断展示
                        </Text>
                      )}
                      <Table
                        size="small"
                        pagination={false}
                        rowKey={(p) => p.key}
                        dataSource={Object.entries(record.properties).map(([key, value]) => ({
                          key,
                          value,
                        }))}
                        columns={[
                          {
                            title: '属性',
                            dataIndex: 'key',
                            key: 'key',
                            width: 200,
                            ellipsis: true,
                          },
                          { title: '值', dataIndex: 'value', key: 'value', ellipsis: true },
                        ]}
                        locale={{ emptyText: '无属性' }}
                      />
                    </div>
                  ) : (
                    <Text
                      type="secondary"
                      style={{ padding: '4px 0', display: 'block', fontSize: 14 }}
                    >
                      该消息无用户属性
                    </Text>
                  ),
              }}
              rowSelection={{
                selectedRowKeys: detailSelectedMsgIds,
                onChange: (keys) => setDetailSelectedMsgIds(keys.map(String)),
              }}
              pagination={{
                current: detailPage,
                pageSize: detailPageSize,
                total: detailTotal,
                showSizeChanger: true,
                pageSizeOptions: [10, 20, 50],
                showTotal: (totalCount) => `共 ${totalCount} 条消息`,
                onChange: (nextPage, nextPageSize) => {
                  setDetailPage(nextPage);
                  setDetailPageSize(nextPageSize);
                  setDetailSelectedMsgIds([]);
                  if (detailGroup) {
                    void loadDetailMessages(detailGroup, nextPage, nextPageSize);
                  }
                },
              }}
              tableLayout="fixed"
              scroll={{ x: tableScrollX(detailColumns, { selection: true }) }}
              columns={detailColumns}
            />

            {detailSelectedMsgIds.length > 0 && (
              <Flex justify="flex-end" style={{ marginTop: 16 }}>
                <Button
                  type="primary"
                  icon={<ArrowsCounterClockwise size={15} />}
                  loading={detailResending}
                  onClick={() => void resendSelectedMessages(detailSelectedMsgIds)}
                >
                  批量重发选中 ({detailSelectedMsgIds.length})
                </Button>
              </Flex>
            )}
          </>
        )}
      </Modal>
    </div>
  );
};

export default DLQPage;

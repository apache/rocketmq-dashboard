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

import { useCallback, useEffect, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import {
  Table,
  Tabs,
  Tag,
  Button,
  Input,
  Select,
  Modal,
  Form,
  Radio,
  Switch,
  InputNumber,
  Progress,
  Descriptions,
  Flex,
  Space,
  Typography,
  Card,
  Alert,
  Spin,
  message,
  Row,
  Col,
} from 'antd';
import type { ColumnsType } from 'antd/es/table';
import type { SortOrder } from 'antd/es/table/interface';
import {
  ReloadOutlined,
  SettingOutlined,
  EyeOutlined,
  DeleteOutlined,
  EditOutlined,
  PlusOutlined,
} from '@ant-design/icons';
import { Cpu, HardDrives, Globe } from '@phosphor-icons/react';
import PageHeader from '../../components/PageHeader';
import TagList from '../../components/TagList';
import InfoBanner from '../../components/InfoBanner';
import { useLang } from '../../i18n/LangContext';
import { countClusterComponents } from './clusterStats';
import type {
  BrokerConfigDiffResult,
  BrokerConfigDifference,
  BrokerInfo,
  ProxyInfo,
  NameserverRegistryEntry,
  ClusterConfig,
  ClusterConfigPreviewChange,
  ClusterConfigPreviewResult,
  ClusterInfo,
  ClusterProbeResult,
  NameServerConfigDiffResult,
  NameServerConfigDifference,
} from '../../api/cluster';
import {
  createNameserverRegistry,
  deleteNameserverRegistry,
  getBrokerConfigDiff,
  getCluster,
  getNameServerConfigDiff,
  listClusters,
  listK8sCerts,
  listNameserverRegistry,
  listRegistryClusters,
  previewClusterConfig,
  restartProxy,
  testClusterConnection,
  updateClusterConfig,
  updateNameserverRegistry,
} from '../../services/clusterService';
import { listInstances } from '../../services/instanceService';
import { supportsApacheRuntime } from '../../api/instance';
import { isMockMode } from '../../services/dataMode';
import { roundPercent } from '../../utils/format';
import { tableScrollX } from '../../utils/table';

const { Text } = Typography;

const REFRESH_INTERVAL_MS = 2000;

type RefreshSource = 'initial' | 'manual' | 'operation' | 'background';

type ProxyDetail = ProxyInfo & { clusterId: string; clusterName: string; nsClusterName: string };
type ClusterConfigFormValues = Partial<ClusterConfig> & { maxMessageSizeMB: number };
type ClusterConfigRequest = { id: string; instanceId?: string } & Partial<ClusterConfig>;
type NameServerConfigDiffNode = NameServerConfigDiffResult['nodes'][number];
type BrokerConfigDiffBroker = BrokerConfigDiffResult['brokers'][number];

const safeText = (value: string | null | undefined) => value ?? '';
const searchText = (value: string | null | undefined) => safeText(value).toLowerCase();
const compareText = (left: string | null | undefined, right: string | null | undefined) =>
  safeText(left).localeCompare(safeText(right));

const CONFIG_FIELD_LABEL_KEYS: Record<string, string> = {
  flushDiskType: 'cluster.flushDiskType',
  autoCreateTopicEnable: 'cluster.autoCreateTopic',
  autoCreateSubscriptionGroup: 'cluster.autoCreateSubGroup',
  maxMessageSize: 'cluster.maxMessageSize',
  fileReservedTime: 'cluster.fileReservedTime',
  writeQueueNums: 'cluster.writeQueues',
  readQueueNums: 'cluster.readQueues',
  brokerPermission: 'cluster.brokerPermission',
  deleteWhen: 'cluster.deleteWhen',
  msgTraceTopicName: 'cluster.msgTraceTopicName',
};

type RequestGeneration = {
  begin: () => number;
  isCurrent: (requestId: number) => boolean;
  invalidate: () => void;
};

const createRequestGeneration = (): RequestGeneration => {
  let current = 0;
  return {
    begin: () => {
      current += 1;
      return current;
    },
    isCurrent: (requestId) => current === requestId,
    invalidate: () => {
      current += 1;
    },
  };
};

// One latest-request guard per async flow on this page: begin() when issuing a
// request, isCurrent() before committing its response, invalidate() when the
// owning dialog closes or the page unmounts so late responses are dropped.
const useRequestGeneration = (): RequestGeneration => {
  const [generation] = useState(createRequestGeneration);
  return generation;
};

// ─── Page ─────────────────────────────────────────────────────────────────────

const ClusterPage = () => {
  const { t } = useLang();
  const [searchParams] = useSearchParams();
  const requestedInstanceIdParam = searchParams.get('instanceId');
  const requestedInstanceId = requestedInstanceIdParam ?? undefined;
  const [clusters, setClusters] = useState<ClusterInfo[]>([]);
  const [instanceLoadError, setInstanceLoadError] = useState<string | null>(null);
  const [instanceLoadKey, setInstanceLoadKey] = useState(0);
  const [loading, setLoading] = useState(true);
  const [nsSearch, setNsSearch] = useState('');
  const [brokerSearch, setBrokerSearch] = useState('');
  const [proxySearch, setProxySearch] = useState('');

  const [configModalOpen, setConfigModalOpen] = useState(false);
  const [configTarget, setConfigTarget] = useState<{
    cluster: ClusterInfo;
    instanceId?: string;
    config: ClusterConfig;
    mockMode: boolean;
  } | null>(null);
  const [configLoadingCluster, setConfigLoadingCluster] = useState<ClusterInfo | null>(null);
  const [configPreview, setConfigPreview] = useState<ClusterConfigPreviewResult | null>(null);
  /** The flush mode the Broker actually runs with when the config modal opens. */
  const [initialFlushDisk, setInitialFlushDisk] = useState<string | null>(null);
  const [configPreviewLoading, setConfigPreviewLoading] = useState(false);
  const [configSubmitting, setConfigSubmitting] = useState(false);
  // Synchronous lock: the OK button's spinner only renders after React re-renders, so a second
  // confirmation click inside the validateFields await would start a duplicate write.
  const configSubmittingRef = useRef(false);
  const [nsRegistry, setNsRegistry] = useState<NameserverRegistryEntry[]>([]);
  const [selectedProxy, setSelectedProxy] = useState<ProxyDetail | null>(null);
  const [nsConfigDiffState, setNsConfigDiffState] = useState<{
    open: boolean;
    loading: boolean;
    failed: boolean;
    cluster: ClusterInfo | null;
    result: NameServerConfigDiffResult | null;
  }>({
    open: false,
    loading: false,
    failed: false,
    cluster: null,
    result: null,
  });
  const [brokerConfigDiffState, setBrokerConfigDiffState] = useState<{
    open: boolean;
    loading: boolean;
    failed: boolean;
    cluster: ClusterInfo | null;
    result: BrokerConfigDiffResult | null;
  }>({
    open: false,
    loading: false,
    failed: false,
    cluster: null,
    result: null,
  });
  const [configForm] = Form.useForm();
  const flushDiskValue = Form.useWatch('flushDiskType', configForm);
  const flushDiskChanged =
    initialFlushDisk !== null &&
    flushDiskValue !== undefined &&
    flushDiskValue !== initialFlushDisk;

  const [k8sIdOptions, setK8sIdOptions] = useState<string[]>([]);

  const [registryClusters, setRegistryClusters] = useState<ClusterInfo[]>([]);
  const [registryLoading, setRegistryLoading] = useState(true);
  // The registry lists feed the Broker, Proxy and NameServer registry tabs, and the certificate
  // list feeds the registry form's K8s ID field. A failure there used to be cleared into an empty
  // list, which those views render as "this deployment has registered nothing".
  const [registryClustersLoadFailed, setRegistryClustersLoadFailed] = useState(false);
  const [nsRegistryLoadFailed, setNsRegistryLoadFailed] = useState(false);
  const [k8sIdOptionsLoadFailed, setK8sIdOptionsLoadFailed] = useState(false);
  const [registryReloadNonce, setRegistryReloadNonce] = useState(0);
  const nsRegistryRequest = useRequestGeneration();
  const registryClustersRequest = useRequestGeneration();
  const k8sCertsRequest = useRequestGeneration();
  const nsConfigDiffRequest = useRequestGeneration();
  const brokerConfigDiffRequest = useRequestGeneration();
  const connectionTestRequest = useRequestGeneration();
  const configLoadRequest = useRequestGeneration();
  const configPreviewRequest = useRequestGeneration();

  const loadRegistryClusters = useCallback(async () => {
    const requestId = registryClustersRequest.begin();
    void Promise.resolve().then(() => {
      if (registryClustersRequest.isCurrent(requestId)) setRegistryLoading(true);
    });
    try {
      const nextClusters = await listRegistryClusters();
      if (registryClustersRequest.isCurrent(requestId)) {
        setRegistryClusters(nextClusters);
        setRegistryClustersLoadFailed(false);
      }
    } catch {
      if (registryClustersRequest.isCurrent(requestId)) {
        setRegistryClusters([]);
        setRegistryClustersLoadFailed(true);
      }
    } finally {
      if (registryClustersRequest.isCurrent(requestId)) {
        setRegistryLoading(false);
      }
    }
  }, [registryClustersRequest]);

  useEffect(() => {
    void Promise.resolve().then(loadRegistryClusters);
  }, [loadRegistryClusters, registryReloadNonce]);

  const loadNsRegistry = useCallback(async () => {
    const requestId = nsRegistryRequest.begin();
    try {
      const entries = await listNameserverRegistry();
      if (nsRegistryRequest.isCurrent(requestId)) {
        setNsRegistry(entries);
        setNsRegistryLoadFailed(false);
      }
    } catch {
      if (nsRegistryRequest.isCurrent(requestId)) {
        setNsRegistry([]);
        setNsRegistryLoadFailed(true);
      }
    }
  }, [nsRegistryRequest]);

  useEffect(() => {
    void Promise.resolve().then(loadNsRegistry);
  }, [loadNsRegistry, registryReloadNonce]);

  useEffect(() => {
    const requestId = k8sCertsRequest.begin();
    listK8sCerts()
      .then((certs) => {
        if (k8sCertsRequest.isCurrent(requestId)) {
          setK8sIdOptions([...new Set(certs.map((cert) => cert.k8sId).filter(Boolean))]);
          setK8sIdOptionsLoadFailed(false);
        }
      })
      .catch(() => {
        if (k8sCertsRequest.isCurrent(requestId)) {
          setK8sIdOptions([]);
          setK8sIdOptionsLoadFailed(true);
        }
      });
  }, [k8sCertsRequest, registryReloadNonce]);

  useEffect(
    () => () => {
      nsRegistryRequest.invalidate();
      registryClustersRequest.invalidate();
      k8sCertsRequest.invalidate();
      nsConfigDiffRequest.invalidate();
      brokerConfigDiffRequest.invalidate();
      connectionTestRequest.invalidate();
      configLoadRequest.invalidate();
      configPreviewRequest.invalidate();
    },
    [
      brokerConfigDiffRequest,
      configLoadRequest,
      configPreviewRequest,
      connectionTestRequest,
      k8sCertsRequest,
      nsConfigDiffRequest,
      nsRegistryRequest,
      registryClustersRequest,
    ],
  );

  const [nsCreateModalOpen, setNsCreateModalOpen] = useState(false);
  const [nsModalMode, setNsModalMode] = useState<'create' | 'edit'>('create');
  const [nsEditId, setNsEditId] = useState<number | null>(null);
  const [nsSubmitting, setNsSubmitting] = useState(false);
  const nsSubmittingRef = useRef(false);
  const [nsCreateForm] = Form.useForm();

  const handleNsSubmit = useCallback(async () => {
    // The dialog stays open until the request resolves, so without an in-flight guard a second
    // confirm click while the request is on the wire would POST the same registry entry again.
    if (nsSubmittingRef.current) return;
    let values: Record<string, string>;
    try {
      values = await nsCreateForm.validateFields();
    } catch {
      return;
    }
    const payload = {
      name: values.name,
      namesrvAddr: values.namesrvAddr,
      k8sNamespace: values.k8sNamespace || undefined,
      k8sId: values.k8sId || undefined,
      description: values.description || undefined,
    };
    nsSubmittingRef.current = true;
    setNsSubmitting(true);
    try {
      if (nsModalMode === 'edit' && nsEditId !== null) {
        await updateNameserverRegistry({ id: nsEditId, ...payload });
        message.success(t('cluster.nsUpdated'));
      } else {
        await createNameserverRegistry(payload);
        message.success(t('cluster.nsCreated'));
      }
      setNsCreateModalOpen(false);
      nsCreateForm.resetFields();
      await loadNsRegistry();
    } catch {
      message.error(t('cluster.nsOperationFailed'));
    } finally {
      nsSubmittingRef.current = false;
      setNsSubmitting(false);
    }
  }, [loadNsRegistry, nsCreateForm, nsEditId, nsModalMode, t]);

  const openNsCreateModal = useCallback(() => {
    setNsModalMode('create');
    setNsEditId(null);
    nsCreateForm.resetFields();
    setNsCreateModalOpen(true);
  }, [nsCreateForm]);

  const openNsEditModal = useCallback(
    (entry: NameserverRegistryEntry) => {
      setNsModalMode('edit');
      setNsEditId(entry.id);
      nsCreateForm.setFieldsValue({
        name: entry.name,
        namesrvAddr: entry.namesrvAddr,
        k8sNamespace: entry.k8sNamespace ?? '',
        k8sId: entry.k8sId ?? '',
        description: entry.description ?? '',
      });
      setNsCreateModalOpen(true);
    },
    [nsCreateForm],
  );

  const handleNsDelete = useCallback(
    (entry: NameserverRegistryEntry) => {
      Modal.confirm({
        title: t('cluster.deleteNsConfirmTitle'),
        content: t('cluster.deleteNsConfirmContent', { name: entry.name }),
        okText: t('common.delete'),
        okType: 'danger',
        cancelText: t('common.cancel'),
        onOk: async () => {
          try {
            await deleteNameserverRegistry(entry.id);
            message.success(t('cluster.nsDeleted'));
            await loadNsRegistry();
          } catch {
            message.error(t('cluster.nsOperationFailed'));
          }
        },
      });
    },
    [loadNsRegistry, t],
  );

  // A registry entry owns the probes whose endpoint or address is its own namesrvAddr (the
  // probe overwrites endpoint with that address and name with the entry name). nsClusterName
  // is the broker cluster name discovered behind the probed NameServer, so two entries can
  // report the same one — matching it pairs the row with whichever of them was registered
  // first and reads the config of the wrong NameServer.
  const resolveNameserverRegistryCluster = useCallback(
    (entry: NameserverRegistryEntry) => {
      const namesrvAddr = safeText(entry.namesrvAddr);
      const name = safeText(entry.name);
      return registryClusters.find(
        (cluster) =>
          cluster.endpoint === namesrvAddr ||
          cluster.nameServers.some((nameServer) => nameServer.addr === namesrvAddr) ||
          cluster.name === name,
      );
    },
    [registryClusters],
  );

  // Registry rows are a global view, so the diff request must be scoped by the
  // instance that owns the matched cluster, not the instance selected in the
  // topbar — a mismatched instanceId makes the backend reject the lookup.
  const resolveOwningInstanceId = (cluster: ClusterInfo): string | undefined => {
    const endpoints = new Set(
      [cluster.endpoint, ...(cluster.nameServers ?? []).map((nameServer) => nameServer.addr)]
        .map(safeText)
        .filter((endpoint) => endpoint.length > 0),
    );
    return apacheInstancesRef.current.find(
      (instance) => instance.endpoint && endpoints.has(instance.endpoint),
    )?.name;
  };

  const openNameServerConfigDiff = useCallback(
    async (cluster: ClusterInfo) => {
      const requestId = nsConfigDiffRequest.begin();
      setNsConfigDiffState({
        open: true,
        loading: true,
        failed: false,
        cluster,
        result: null,
      });
      try {
        const result = await getNameServerConfigDiff(cluster.id, resolveOwningInstanceId(cluster));
        if (!nsConfigDiffRequest.isCurrent(requestId)) return;
        setNsConfigDiffState({
          open: true,
          loading: false,
          failed: false,
          cluster,
          result,
        });
      } catch {
        if (!nsConfigDiffRequest.isCurrent(requestId)) return;
        setNsConfigDiffState((current) => ({ ...current, loading: false, failed: true }));
        message.error(t('cluster.nsConfigDiffFailed'));
      }
    },
    [nsConfigDiffRequest, t],
  );

  const openBrokerConfigDiff = useCallback(
    async (cluster: ClusterInfo) => {
      const requestId = brokerConfigDiffRequest.begin();
      setBrokerConfigDiffState({
        open: true,
        loading: true,
        failed: false,
        cluster,
        result: null,
      });
      try {
        const result = await getBrokerConfigDiff(cluster.id, resolveOwningInstanceId(cluster));
        if (!brokerConfigDiffRequest.isCurrent(requestId)) return;
        setBrokerConfigDiffState({
          open: true,
          loading: false,
          failed: false,
          cluster,
          result,
        });
      } catch {
        if (!brokerConfigDiffRequest.isCurrent(requestId)) return;
        setBrokerConfigDiffState((current) => ({ ...current, loading: false, failed: true }));
        message.error(t('cluster.brokerConfigDiffFailed'));
      }
    },
    [brokerConfigDiffRequest, t],
  );
  const closeNameServerConfigDiff = useCallback(() => {
    nsConfigDiffRequest.invalidate();
    setNsConfigDiffState({
      open: false,
      loading: false,
      failed: false,
      cluster: null,
      result: null,
    });
  }, [nsConfigDiffRequest]);

  // ─── Connection test ──────────────────────────────────────────────────────
  const [connectModalOpen, setConnectModalOpen] = useState(false);
  const [connectTesting, setConnectTesting] = useState(false);
  const [probeResult, setProbeResult] = useState<ClusterProbeResult | null>(null);
  const [connectForm] = Form.useForm();

  const openConnectModal = useCallback(() => {
    connectionTestRequest.invalidate();
    setProbeResult(null);
    setConnectTesting(false);
    setConnectModalOpen(true);
  }, [connectionTestRequest]);

  const closeConnectModal = useCallback(() => {
    connectionTestRequest.invalidate();
    setConnectModalOpen(false);
    setConnectTesting(false);
    setProbeResult(null);
    connectForm.resetFields();
  }, [connectForm, connectionTestRequest]);

  const handleTestConnection = useCallback(async () => {
    const requestId = connectionTestRequest.begin();
    let namesrvAddr: string;
    try {
      ({ namesrvAddr } = await connectForm.validateFields());
    } catch {
      return;
    }
    if (!connectionTestRequest.isCurrent(requestId)) return;
    setConnectTesting(true);
    setProbeResult(null);
    try {
      const result = await testClusterConnection(namesrvAddr);
      if (!connectionTestRequest.isCurrent(requestId)) return;
      setProbeResult(result);
      message.success(t('cluster.testConnectionSuccess'));
    } catch {
      if (!connectionTestRequest.isCurrent(requestId)) return;
      message.error(t('cluster.testConnectionFailed'));
    } finally {
      if (connectionTestRequest.isCurrent(requestId)) setConnectTesting(false);
    }
  }, [connectForm, connectionTestRequest, t]);

  // ─── Cluster refresh coordinator ──────────────────────────────────────────
  const [autoRefresh, setAutoRefresh] = useState(true);
  const [refreshFailed, setRefreshFailed] = useState(false);
  const mountedRef = useRef(false);
  const autoRefreshRef = useRef(true);
  const refreshTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const inFlightRefreshRef = useRef<Promise<void> | null>(null);
  const queuedForegroundRef = useRef<RefreshSource | null>(null);
  const queuedBackgroundRef = useRef(false);
  const requestRefreshRef = useRef<(source: RefreshSource) => Promise<void>>(() =>
    Promise.resolve(),
  );
  const tRef = useRef(t);
  const selectedInstanceIdRef = useRef<string | undefined>(undefined);
  const apacheInstancesRef = useRef<Array<{ name: string; endpoint: string }>>([]);
  const instanceLoadRetryRef = useRef(0);

  useEffect(() => {
    let cancelled = false;
    void listInstances()
      .then((nextInstances) => {
        if (cancelled) return;
        const apacheInstances = nextInstances.filter(supportsApacheRuntime);
        apacheInstancesRef.current = apacheInstances.map((instance) => ({
          name: instance.name,
          endpoint: safeText(instance.endpoint),
        }));
        const initialInstanceId = apacheInstances.some(
          (instance) => instance.name === requestedInstanceId,
        )
          ? requestedInstanceId
          : apacheInstances[0]?.name;
        selectedInstanceIdRef.current = initialInstanceId;
        instanceLoadRetryRef.current = 0;
        setInstanceLoadError(null);
        if (initialInstanceId) void requestRefreshRef.current('manual');
      })
      .catch(() => {
        if (cancelled) return;
        selectedInstanceIdRef.current = undefined;
        apacheInstancesRef.current = [];
        setClusters([]);
        setSelectedProxy(null);
        setLoading(false);
        if (instanceLoadRetryRef.current < 3) {
          instanceLoadRetryRef.current += 1;
          window.setTimeout(() => setInstanceLoadKey((key) => key + 1), 3000);
        } else {
          setInstanceLoadError(tRef.current('common.fetchDataFailed'));
          setAutoRefresh(false);
          autoRefreshRef.current = false;
        }
      });
    return () => {
      cancelled = true;
    };
  }, [instanceLoadKey, requestedInstanceId]);

  const clearRefreshTimer = useCallback(() => {
    if (refreshTimerRef.current !== null) {
      clearTimeout(refreshTimerRef.current);
      refreshTimerRef.current = null;
    }
  }, []);

  const requestRefresh = useCallback(
    (source: RefreshSource): Promise<void> => {
      clearRefreshTimer();
      if (!mountedRef.current) return Promise.resolve();

      if (!selectedInstanceIdRef.current && !isMockMode()) {
        setClusters([]);
        setLoading(false);
        return Promise.resolve();
      }

      if (source !== 'background') setLoading(true);

      if (inFlightRefreshRef.current) {
        if (source === 'background') {
          if (autoRefreshRef.current) queuedBackgroundRef.current = true;
        } else if (source !== 'initial' && !queuedForegroundRef.current) {
          queuedForegroundRef.current = source;
        }
        return inFlightRefreshRef.current;
      }

      const runRefreshes = async () => {
        let currentSource: RefreshSource | null = source;

        while (currentSource && mountedRef.current) {
          try {
            const nextClusters = await listClusters(selectedInstanceIdRef.current);
            if (!mountedRef.current) return;
            setClusters(nextClusters);
            setRefreshFailed(false);
          } catch {
            if (!mountedRef.current) return;
            setRefreshFailed(true);
            if (currentSource !== 'background') {
              message.error(tRef.current('common.fetchDataFailed'));
            }
          }

          if (!mountedRef.current) return;
          if (queuedForegroundRef.current) {
            currentSource = queuedForegroundRef.current;
            queuedForegroundRef.current = null;
            queuedBackgroundRef.current = false;
          } else if (queuedBackgroundRef.current && autoRefreshRef.current) {
            currentSource = 'background';
            queuedBackgroundRef.current = false;
          } else {
            queuedBackgroundRef.current = false;
            currentSource = null;
          }
        }
      };

      const refreshCycle = runRefreshes().finally(() => {
        inFlightRefreshRef.current = null;
        if (!mountedRef.current) return;

        if (queuedForegroundRef.current) {
          const queuedSource = queuedForegroundRef.current;
          queuedForegroundRef.current = null;
          queuedBackgroundRef.current = false;
          return requestRefreshRef.current(queuedSource);
        }
        if (queuedBackgroundRef.current && autoRefreshRef.current) {
          queuedBackgroundRef.current = false;
          return requestRefreshRef.current('background');
        }

        queuedBackgroundRef.current = false;
        setLoading(false);
        if (autoRefreshRef.current) {
          refreshTimerRef.current = setTimeout(() => {
            refreshTimerRef.current = null;
            void requestRefreshRef.current('background');
          }, REFRESH_INTERVAL_MS);
        }
      });
      inFlightRefreshRef.current = refreshCycle;
      return refreshCycle;
    },
    [clearRefreshTimer],
  );

  useEffect(() => {
    tRef.current = t;
  }, [t]);

  useEffect(() => {
    requestRefreshRef.current = requestRefresh;
  }, [requestRefresh]);

  useEffect(() => {
    mountedRef.current = true;
    autoRefreshRef.current = true;
    void requestRefreshRef.current('initial');
    return () => {
      mountedRef.current = false;
      clearRefreshTimer();
      queuedForegroundRef.current = null;
      queuedBackgroundRef.current = false;
    };
  }, [clearRefreshTimer]);

  const handleAutoRefreshChange = (checked: boolean) => {
    autoRefreshRef.current = checked;
    setAutoRefresh(checked);
    clearRefreshTimer();
    if (!checked) {
      queuedBackgroundRef.current = false;
      return;
    }
    void requestRefresh('background');
  };

  // Broker config handler
  const handleConfigOpen = async (cluster: ClusterInfo) => {
    const requestId = configLoadRequest.begin();
    const mockMode = isMockMode();
    // Registry rows are global, while the default/route instance drives only the
    // topbar refresh. Match the row's entire registered endpoint, not its broker
    // cluster ID (which another NameServer may report) or part of an address list.
    const endpoint = safeText(cluster.endpoint);
    const owners = endpoint
      ? apacheInstancesRef.current.filter((instance) => instance.endpoint === endpoint)
      : [];
    const instanceId = owners.length === 1 ? owners[0].name : undefined;
    if (!mockMode && !instanceId) {
      setConfigLoadingCluster(null);
      message.error(t('cluster.configInstanceUnresolved'));
      return;
    }

    setConfigLoadingCluster(cluster);
    try {
      // The registry probe reports topology and may not include configuration.
      // Don't initialise a writable form from fallback values in that case.
      const cfg = cluster.config ?? (await getCluster(cluster.id, instanceId)).config;
      if (!configLoadRequest.isCurrent(requestId) || mockMode !== isMockMode()) return;
      if (
        !cfg ||
        !cfg.flushDiskType ||
        typeof cfg.autoCreateTopicEnable !== 'boolean' ||
        typeof cfg.autoCreateSubscriptionGroup !== 'boolean' ||
        ![
          cfg.maxMessageSize,
          cfg.fileReservedTime,
          cfg.writeQueueNums,
          cfg.readQueueNums,
          cfg.brokerPermission,
        ].every(Number.isFinite)
      ) {
        message.error(t('cluster.configReadFailed'));
        return;
      }

      configPreviewRequest.invalidate();
      setConfigTarget({ cluster, instanceId, config: cfg, mockMode });
      setConfigPreview(null);
      setConfigPreviewLoading(false);
      setConfigSubmitting(false);
      setInitialFlushDisk(cfg.flushDiskType);
      configForm.setFieldsValue({
        flushDiskType: cfg.flushDiskType,
        autoCreateTopicEnable: cfg.autoCreateTopicEnable,
        autoCreateSubscriptionGroup: cfg.autoCreateSubscriptionGroup,
        maxMessageSizeMB: Math.round(cfg.maxMessageSize / 1048576),
        fileReservedTime: cfg.fileReservedTime,
        writeQueueNums: cfg.writeQueueNums,
        readQueueNums: cfg.readQueueNums,
        brokerPermission: cfg.brokerPermission,
      });
      // setFieldsValue marks fields touched; only a user edit should replace the original bytes.
      configForm.setFields([{ name: 'maxMessageSizeMB', touched: false }]);
      setConfigModalOpen(true);
    } catch {
      if (configLoadRequest.isCurrent(requestId)) message.error(t('cluster.configReadFailed'));
    } finally {
      if (configLoadRequest.isCurrent(requestId)) setConfigLoadingCluster(null);
    }
  };

  const buildConfigUpdateRequest = (
    values: ClusterConfigFormValues,
  ): ClusterConfigRequest | null => {
    if (!configTarget || configTarget.mockMode !== isMockMode()) return null;
    const { maxMessageSizeMB, ...configValues } = values;
    return {
      ...configTarget.config,
      ...configValues,
      id: configTarget.cluster.id,
      instanceId: configTarget.instanceId,
      maxMessageSize: configForm.isFieldTouched('maxMessageSizeMB')
        ? maxMessageSizeMB * 1048576
        : configTarget.config.maxMessageSize,
    };
  };

  const handleConfigPreview = async () => {
    const requestId = configPreviewRequest.begin();
    let values: ClusterConfigFormValues;
    try {
      values = await configForm.validateFields();
    } catch {
      return;
    }
    if (!configPreviewRequest.isCurrent(requestId)) return;
    const request = buildConfigUpdateRequest(values);
    if (!request) return;

    setConfigPreviewLoading(true);
    try {
      const preview = await previewClusterConfig(request);
      if (!configPreviewRequest.isCurrent(requestId)) return;
      setConfigPreview(preview);
      message.success(t('cluster.configPreviewGenerated'));
    } catch {
      if (!configPreviewRequest.isCurrent(requestId)) return;
      setConfigPreview(null);
      message.error(t('cluster.configPreviewFailed'));
    } finally {
      if (configPreviewRequest.isCurrent(requestId)) {
        setConfigPreviewLoading(false);
      }
    }
  };

  const releaseConfigSubmitLock = () => {
    configSubmittingRef.current = false;
    setConfigSubmitting(false);
  };

  const handleConfigSubmit = async () => {
    if (configSubmittingRef.current) return;
    configSubmittingRef.current = true;
    // Following the nsSubmittingRef convention from the nameserver dialog: the spinner on the
    // OK button does not stop a click fired before React re-renders, so the lock has to be taken
    // synchronously here, before any await. The write's finally releases it; the paths that never
    // reach the write release it themselves, and cancelling the flush-disk confirmation releases
    // it too so the dialog is not left dead.
    setConfigSubmitting(true);
    let values: ClusterConfigFormValues;
    try {
      values = await configForm.validateFields();
    } catch {
      releaseConfigSubmitLock();
      return;
    }
    const request = buildConfigUpdateRequest(values);
    if (!request) {
      releaseConfigSubmitLock();
      return;
    }

    // The flush disk type is the one knob here that a running Broker ignores until it restarts,
    // so applying it gets an explicit second confirmation naming the change — a silent success
    // toast would leave the operator believing the new mode is already in effect.
    if (flushDiskChanged) {
      Modal.confirm({
        title: t('cluster.flushDiskRestartConfirmTitle'),
        content: t('cluster.flushDiskRestartConfirmContent', {
          from: initialFlushDisk ?? '-',
          to: String(values.flushDiskType),
        }),
        onOk: () => applyConfigUpdate(request),
        onCancel: releaseConfigSubmitLock,
      });
      return;
    }
    await applyConfigUpdate(request);
  };

  const applyConfigUpdate = async (
    request: NonNullable<ReturnType<typeof buildConfigUpdateRequest>>,
  ) => {
    // A write can change only some Brokers. Any preview from before the write,
    // including one still in flight, no longer describes the cluster afterward.
    configPreviewRequest.invalidate();
    setConfigPreview(null);
    setConfigPreviewLoading(false);
    if (!configTarget || configTarget.mockMode !== isMockMode()) {
      releaseConfigSubmitLock();
      return;
    }
    setConfigSubmitting(true);
    try {
      const result = await updateClusterConfig(request);
      if (result.status === 'SUCCESS') {
        await requestRefresh('operation');
        message.success(t('cluster.configUpdated'));
        setConfigModalOpen(false);
        setConfigPreview(null);
        setInitialFlushDisk(null);
        return;
      }

      const failedAddresses = result.failedBrokers.map((failure) => failure.address).join(', ');
      if (result.status === 'PARTIAL') {
        await requestRefresh('operation');
        message.warning(t('cluster.configPartiallyUpdated', { brokers: failedAddresses }));
        return;
      }
      message.error(t('cluster.configUpdateFailed', { brokers: failedAddresses }));
    } catch {
      message.error(t('cluster.configUpdateFailed', { brokers: '' }));
    } finally {
      configSubmittingRef.current = false;
      setConfigSubmitting(false);
    }
  };

  const configFieldLabel = (field: string) => {
    const key = CONFIG_FIELD_LABEL_KEYS[field];
    return key ? t(key) : field;
  };

  const previewValue = (value: string | null) => value ?? '-';

  const renderConfigPreview = () => {
    if (!configPreview) return null;
    const propertyEntries = Object.entries(configPreview.brokerProperties ?? {});
    const previewColumns: ColumnsType<ClusterConfigPreviewChange> = [
      {
        title: t('cluster.configPreviewField'),
        dataIndex: 'field',
        key: 'field',
        render: (field: string) => configFieldLabel(field),
      },
      {
        title: t('cluster.configPreviewCurrent'),
        dataIndex: 'currentValue',
        key: 'currentValue',
        render: previewValue,
      },
      {
        title: t('cluster.configPreviewProposed'),
        dataIndex: 'proposedValue',
        key: 'proposedValue',
        render: previewValue,
      },
      {
        title: t('cluster.configPreviewProperty'),
        dataIndex: 'brokerProperty',
        key: 'brokerProperty',
      },
    ];

    return (
      <Card size="small" title={t('cluster.configPreview')} style={{ marginTop: 16 }}>
        <Descriptions size="small" column={1}>
          <Descriptions.Item label={t('cluster.configPreviewTargets')}>
            <Space size={[0, 4]} wrap>
              {configPreview.targetBrokers.length > 0 ? (
                configPreview.targetBrokers.map((broker) => (
                  <Tag key={broker.address}>{broker.address}</Tag>
                ))
              ) : (
                <Text type="secondary">-</Text>
              )}
            </Space>
          </Descriptions.Item>
          <Descriptions.Item label={t('cluster.configPreviewBrokerProperties')}>
            <Space size={[0, 4]} wrap>
              {propertyEntries.length > 0 ? (
                propertyEntries.map(([key, value]) => <Tag key={key}>{`${key}=${value}`}</Tag>)
              ) : (
                <Text type="secondary">-</Text>
              )}
            </Space>
          </Descriptions.Item>
        </Descriptions>
        <Table<ClusterConfigPreviewChange>
          columns={previewColumns}
          dataSource={configPreview.changes}
          rowKey="field"
          pagination={false}
          size="small"
          locale={{ emptyText: t('cluster.configPreviewNoChanges') }}
          style={{ marginTop: 12 }}
        />
      </Card>
    );
  };

  const tabItems = [
    {
      key: 'nameserver',
      label: (
        <Flex align="center" gap={4}>
          <Cpu size={16} />
          <span>{t('cluster.nameserver')}</span>
        </Flex>
      ),
      children: renderNameServerTab(),
    },
    {
      key: 'broker',
      label: (
        <Flex align="center" gap={4}>
          <HardDrives size={16} />
          <span>{t('cluster.broker')}</span>
        </Flex>
      ),
      children: renderBrokerTab(),
    },
    {
      key: 'proxy',
      label: (
        <Flex align="center" gap={4}>
          <Globe size={16} />
          <span>{t('cluster.proxy')}</span>
        </Flex>
      ),
      children: renderProxyTab(),
    },
  ];

  // ─── Tab 2: Broker 管理 (flat table) ────────────────────────────────────────

  function renderNameServerConfigDiffModal() {
    const { cluster, loading: diffLoading, failed, open, result } = nsConfigDiffState;
    const titleName = cluster?.nsClusterName ?? cluster?.name ?? result?.cluster ?? '-';
    const nodeColumns: ColumnsType<NameServerConfigDiffNode> = [
      {
        title: t('common.address'),
        dataIndex: 'address',
        key: 'address',
        render: (address: string) => <Text copyable>{address}</Text>,
      },
      {
        title: t('common.status'),
        dataIndex: 'reachable',
        key: 'reachable',
        width: 120,
        render: (reachable: boolean) => (
          <Tag color={reachable ? 'green' : 'red'}>
            {reachable ? t('cluster.nsConfigDiffReachable') : t('cluster.nsConfigDiffUnreachable')}
          </Tag>
        ),
      },
    ];
    const differenceColumns: ColumnsType<NameServerConfigDifference> = [
      {
        title: t('cluster.configPreviewField'),
        dataIndex: 'key',
        key: 'key',
        width: 220,
        render: (key: string) => <Text strong>{key}</Text>,
      },
      {
        title: t('cluster.nsConfigDiffValues'),
        dataIndex: 'values',
        key: 'values',
        render: (values: NameServerConfigDifference['values']) => (
          <TagList
            items={values.map((value) => ({
              key: value.address,
              label: `${value.address}: ${
                value.configured ? (value.value ?? '-') : t('cluster.nsConfigDiffUnconfigured')
              }`,
              color: value.configured ? 'blue' : 'default',
            }))}
            max={3}
            tagMaxWidth={200}
          />
        ),
      },
    ];

    return (
      <Modal
        title={t('cluster.nsConfigDiffTitle', { name: titleName })}
        open={open}
        onCancel={closeNameServerConfigDiff}
        footer={<Button onClick={closeNameServerConfigDiff}>{t('common.close')}</Button>}
        width={920}
        destroyOnHidden
      >
        <Spin spinning={diffLoading}>
          {result ? (
            <>
              <Alert
                showIcon
                type={result.driftDetected ? 'warning' : 'success'}
                message={
                  result.driftDetected
                    ? t('cluster.nsConfigDiffDriftDetected')
                    : t('cluster.nsConfigDiffNoDrift')
                }
                style={{ marginBottom: 16 }}
              />
              <Descriptions size="small" column={2} style={{ marginBottom: 16 }}>
                <Descriptions.Item label={t('cluster.configPreviewTargets')}>
                  {`${result.reachableNodeCount}/${result.nodeCount}`}
                </Descriptions.Item>
                <Descriptions.Item label={t('cluster.nsConfigDiffComplete')}>
                  {result.complete ? t('common.yes') : t('common.no')}
                </Descriptions.Item>
                <Descriptions.Item label={t('cluster.nsConfigDiffComparedKeys')} span={2}>
                  <Space size={[0, 4]} wrap>
                    {result.comparedKeys.map((key) => (
                      <Tag key={key}>{key}</Tag>
                    ))}
                  </Space>
                </Descriptions.Item>
              </Descriptions>
              <Table<NameServerConfigDiffNode>
                columns={nodeColumns}
                dataSource={result.nodes}
                rowKey="address"
                pagination={false}
                size="small"
                style={{ marginBottom: 16 }}
              />
              <Table<NameServerConfigDifference>
                columns={differenceColumns}
                dataSource={result.differences}
                rowKey="key"
                pagination={false}
                size="small"
                locale={{ emptyText: t('cluster.configPreviewNoChanges') }}
              />
            </>
          ) : failed ? (
            <Alert
              showIcon
              type="error"
              message={t('cluster.nsConfigDiffFailed')}
              action={
                <Button
                  size="small"
                  onClick={() => cluster && void openNameServerConfigDiff(cluster)}
                >
                  {t('common.retry')}
                </Button>
              }
            />
          ) : (
            <Alert showIcon type="info" message={t('cluster.nsConfigDiffLoading')} />
          )}
        </Spin>
      </Modal>
    );
  }

  function renderBrokerConfigDiffModal() {
    const { cluster, loading: diffLoading, failed, open, result } = brokerConfigDiffState;
    const titleName = cluster?.nsClusterName ?? cluster?.name ?? result?.cluster ?? '-';
    const brokerColumns: ColumnsType<BrokerConfigDiffBroker> = [
      {
        title: t('cluster.brokerName'),
        dataIndex: 'name',
        key: 'name',
        width: 180,
        render: (name: string) => <Text strong>{name}</Text>,
      },
      {
        title: t('common.address'),
        dataIndex: 'address',
        key: 'address',
        render: (address: string) => <Text copyable>{address}</Text>,
      },
      {
        title: t('common.status'),
        dataIndex: 'reachable',
        key: 'reachable',
        width: 120,
        render: (reachable: boolean) => (
          <Tag color={reachable ? 'green' : 'red'}>
            {reachable
              ? t('cluster.brokerConfigDiffReachable')
              : t('cluster.brokerConfigDiffUnreachable')}
          </Tag>
        ),
      },
      {
        title: t('common.message'),
        dataIndex: 'message',
        key: 'message',
        ellipsis: true,
        render: (value?: string | null) => value || <Text type="secondary">-</Text>,
      },
    ];
    const differenceColumns: ColumnsType<BrokerConfigDifference> = [
      {
        title: t('cluster.configPreviewField'),
        dataIndex: 'field',
        key: 'field',
        width: 180,
        render: (field: string) => <Text strong>{configFieldLabel(field)}</Text>,
      },
      {
        title: t('cluster.configPreviewProperty'),
        dataIndex: 'brokerProperty',
        key: 'brokerProperty',
        width: 190,
        render: (value: string) => <Text code>{value}</Text>,
      },
      {
        title: t('cluster.brokerConfigDiffValues'),
        dataIndex: 'values',
        key: 'values',
        render: (values: BrokerConfigDifference['values']) => (
          <TagList
            items={values.map((value) => ({
              key: `${value.address}-${value.value ?? 'missing'}`,
              label: `${value.brokerName || value.address}: ${
                value.configured ? (value.value ?? '-') : t('cluster.brokerConfigDiffUnconfigured')
              }`,
              color: value.configured ? 'blue' : 'default',
            }))}
            max={3}
            tagMaxWidth={200}
          />
        ),
      },
    ];

    return (
      <Modal
        title={t('cluster.brokerConfigDiffTitle', { name: titleName })}
        open={open}
        onCancel={() => {
          brokerConfigDiffRequest.invalidate();
          setBrokerConfigDiffState({
            open: false,
            loading: false,
            failed: false,
            cluster: null,
            result: null,
          });
        }}
        footer={
          <Button
            onClick={() => {
              brokerConfigDiffRequest.invalidate();
              setBrokerConfigDiffState({
                open: false,
                loading: false,
                failed: false,
                cluster: null,
                result: null,
              });
            }}
          >
            {t('common.close')}
          </Button>
        }
        width={980}
        destroyOnHidden
      >
        <Spin spinning={diffLoading}>
          {result ? (
            <>
              <Alert
                showIcon
                type={result.driftDetected ? 'warning' : 'success'}
                message={
                  result.driftDetected
                    ? t('cluster.brokerConfigDiffDriftDetected')
                    : t('cluster.brokerConfigDiffNoDrift')
                }
                style={{ marginBottom: 16 }}
              />
              <Descriptions size="small" column={2} style={{ marginBottom: 16 }}>
                <Descriptions.Item label={t('cluster.configPreviewTargets')}>
                  {`${result.reachableBrokerCount}/${result.brokerCount}`}
                </Descriptions.Item>
                <Descriptions.Item label={t('cluster.brokerConfigDiffComplete')}>
                  {result.complete ? t('common.yes') : t('common.no')}
                </Descriptions.Item>
                <Descriptions.Item label={t('cluster.brokerConfigDiffComparedFields')} span={2}>
                  <Space size={[0, 4]} wrap>
                    {result.comparedFields.map((field) => (
                      <Tag key={field}>{configFieldLabel(field)}</Tag>
                    ))}
                  </Space>
                </Descriptions.Item>
              </Descriptions>
              <Table<BrokerConfigDiffBroker>
                columns={brokerColumns}
                dataSource={result.brokers}
                rowKey="address"
                pagination={false}
                size="small"
                style={{ marginBottom: 16 }}
              />
              <Table<BrokerConfigDifference>
                columns={differenceColumns}
                dataSource={result.differences}
                rowKey="field"
                pagination={false}
                size="small"
                locale={{ emptyText: t('cluster.configPreviewNoChanges') }}
              />
            </>
          ) : failed ? (
            <Alert
              showIcon
              type="error"
              message={t('cluster.brokerConfigDiffFailed')}
              action={
                <Button size="small" onClick={() => cluster && void openBrokerConfigDiff(cluster)}>
                  {t('common.retry')}
                </Button>
              }
            />
          ) : (
            <Alert showIcon type="info" message={t('cluster.brokerConfigDiffLoading')} />
          )}
        </Spin>
      </Modal>
    );
  }

  function renderBrokerTab() {
    type BrokerWithCluster = BrokerInfo & {
      clusterName: string;
      nsClusterName: string;
      cluster: ClusterInfo;
    };
    // A broker whose runtime stats read failed carries diskUsage/tpsIn/tpsOut as Java zero
    // defaults plus runtimeStatsAvailable=false (BrokerVO/RocketMQClusterProvider). Rendering the
    // zero claims an empty disk and no traffic, so the cell and the order have to treat it as
    // unknown - the same way the studio cluster page does.
    const statsUnavailable = (broker: BrokerWithCluster) => broker.runtimeStatsAvailable === false;
    const compareBrokerStats = (
      left: BrokerWithCluster,
      right: BrokerWithCluster,
      field: 'diskUsage' | 'tpsIn' | 'tpsOut',
      sortOrder?: SortOrder,
    ): number => {
      const leftUnavailable = statsUnavailable(left);
      const rightUnavailable = statsUnavailable(right);
      if (leftUnavailable || rightUnavailable) {
        if (leftUnavailable === rightUnavailable) return 0;
        // Ant Design reverses the comparator for a descending column, so invert this branch to
        // keep unavailable brokers after measured ones in either order.
        const unavailableAfterAvailable = sortOrder === 'descend' ? -1 : 1;
        return leftUnavailable ? unavailableAfterAvailable : -unavailableAfterAvailable;
      }
      return left[field] - right[field];
    };
    const brokerSearchText = searchText(brokerSearch);

    const allBrokers: BrokerWithCluster[] = registryClusters.flatMap((c) =>
      (c.brokers ?? [])
        .filter((b) => {
          const matchSearch =
            !brokerSearchText ||
            searchText(c.nsClusterName).includes(brokerSearchText) ||
            searchText(b.name).includes(brokerSearchText) ||
            searchText(b.addr).includes(brokerSearchText);
          return matchSearch;
        })
        .map((b) => ({
          ...b,
          clusterName: c.name,
          nsClusterName: c.nsClusterName,
          cluster: c,
        })),
    );

    const brokerColumns: ColumnsType<BrokerWithCluster> = [
      {
        title: t('cluster.brokerClusterName'),
        dataIndex: 'nsClusterName',
        key: 'nsClusterName',
        // 唯一可伸展列：容器比表宽时余量集中在此，其余列保持声明宽度
        minWidth: 160,
        sorter: (a, b) => a.nsClusterName.localeCompare(b.nsClusterName),
        render: (name: string) => (
          <Text strong style={{ fontSize: 14 }}>
            {name}
          </Text>
        ),
      },
      {
        title: t('cluster.brokerName'),
        dataIndex: 'name',
        key: 'name',
        width: 170,
        sorter: (a, b) => a.name.localeCompare(b.name),
        render: (name: string) => (
          <Text strong style={{ fontSize: 14 }}>
            {name}
          </Text>
        ),
      },
      {
        title: t('common.status'),
        dataIndex: 'status',
        key: 'status',
        width: 90,
        align: 'center',
        sorter: (a, b) => a.status.localeCompare(b.status),
        render: (status: string) => {
          const map: Record<string, { color: string; label: string }> = {
            running: { color: 'green', label: t('cluster.running') },
            readonly: { color: 'gold', label: t('cluster.readonly') },
            maintenance: { color: 'red', label: t('cluster.maintenance') },
          };
          const cfg = map[status] ?? { color: 'default', label: status };
          return <Tag color={cfg.color}>{cfg.label}</Tag>;
        },
      },
      {
        title: t('common.version'),
        dataIndex: 'version',
        key: 'version',
        width: 80,
        align: 'center',
        sorter: (a, b) => (a.version || '').localeCompare(b.version || ''),
        render: (v?: string | null) => <span style={{ fontSize: 14 }}>{v || '-'}</span>,
      },
      {
        title: t('cluster.diskUsage'),
        dataIndex: 'diskUsage',
        key: 'diskUsage',
        width: 150,
        sorter: (a, b, sortOrder) => compareBrokerStats(a, b, 'diskUsage', sortOrder),
        render: (v: number, record: BrokerWithCluster) =>
          statsUnavailable(record) ? (
            <Text type="secondary">{t('common.unavailable')}</Text>
          ) : (
            <Progress
              percent={roundPercent(v)}
              size="small"
              strokeColor={v > 85 ? '#ff4d4f' : v > 70 ? '#faad14' : '#1677ff'}
            />
          ),
      },
      {
        title: t('common.address'),
        dataIndex: 'addr',
        key: 'addr',
        width: 170,
        align: 'right',
        sorter: (a, b) => compareText(a.addr, b.addr),
        render: (addr: string | null) => <span style={{ fontSize: 14 }}>{safeText(addr)}</span>,
      },
      {
        title: 'TPS In',
        dataIndex: 'tpsIn',
        key: 'tpsIn',
        width: 90,
        align: 'right',
        sorter: (a, b, sortOrder) => compareBrokerStats(a, b, 'tpsIn', sortOrder),
        render: (v: number, record: BrokerWithCluster) =>
          statsUnavailable(record) ? (
            <Text type="secondary">{t('common.unavailable')}</Text>
          ) : (
            v.toLocaleString()
          ),
      },
      {
        title: 'TPS Out',
        dataIndex: 'tpsOut',
        key: 'tpsOut',
        width: 90,
        align: 'right',
        sorter: (a, b, sortOrder) => compareBrokerStats(a, b, 'tpsOut', sortOrder),
        render: (v: number, record: BrokerWithCluster) =>
          statsUnavailable(record) ? (
            <Text type="secondary">{t('common.unavailable')}</Text>
          ) : (
            v.toLocaleString()
          ),
      },
      {
        title: t('common.actions'),
        key: 'action',
        width: 260,
        render: (_: unknown, record: BrokerWithCluster) => (
          <Flex gap={6} justify="flex-end">
            <Button
              size="small"
              icon={<EyeOutlined />}
              aria-label={t('cluster.brokerConfigDiff')}
              loading={
                brokerConfigDiffState.loading &&
                brokerConfigDiffState.cluster?.id === record.cluster.id
              }
              onClick={() => void openBrokerConfigDiff(record.cluster)}
            >
              {t('cluster.brokerConfigDiff')}
            </Button>
            <Button
              size="small"
              icon={<SettingOutlined />}
              aria-label={t('cluster.config')}
              style={{ borderColor: '#1677ff', color: '#1677ff' }}
              loading={configLoadingCluster === record.cluster}
              onClick={() => void handleConfigOpen(record.cluster)}
            >
              {t('cluster.config')}
            </Button>
            <Button
              size="small"
              icon={<ReloadOutlined />}
              aria-label={t('cluster.restart')}
              danger
              style={{ borderColor: '#ff4d4f', color: '#ff4d4f' }}
              onClick={() => message.warning(t('cluster.restartNotSupported'))}
            >
              {t('cluster.restart')}
            </Button>
          </Flex>
        ),
      },
    ];

    return (
      <div>
        <Flex justify="space-between" style={{ marginBottom: 16 }}>
          <Space>
            <Input.Search
              placeholder={t('cluster.searchBroker')}
              allowClear
              onSearch={setBrokerSearch}
              onChange={(e) => !e.target.value && setBrokerSearch('')}
              style={{ width: 240 }}
            />
          </Space>
          <Button type="primary" icon={<PlusOutlined />} onClick={openConnectModal}>
            {t('cluster.createCluster')}
          </Button>
        </Flex>
        <Card styles={{ body: { padding: 0 } }}>
          <Table
            columns={brokerColumns}
            dataSource={allBrokers}
            loading={registryLoading}
            rowKey="addr"
            pagination={{ pageSize: 20 }}
            size="small"
            tableLayout="fixed"
            scroll={{ x: tableScrollX(brokerColumns) }}
          />
        </Card>

        {configTarget && (
          <Modal
            title={t('cluster.configTitle', { name: configTarget.cluster.name })}
            open={configModalOpen}
            onCancel={() => {
              configPreviewRequest.invalidate();
              setConfigModalOpen(false);
              setConfigPreview(null);
              setInitialFlushDisk(null);
            }}
            onOk={() => void handleConfigSubmit()}
            confirmLoading={configSubmitting}
            width={720}
          >
            <Flex justify="flex-end" style={{ marginBottom: 12 }}>
              <Button
                size="small"
                icon={<EyeOutlined />}
                loading={configPreviewLoading}
                disabled={configSubmitting}
                onClick={() => void handleConfigPreview()}
              >
                {t('cluster.configPreview')}
              </Button>
            </Flex>
            {/* Two-column grid: the eight fields pair up into four rows, halving the modal
                height. Related controls sit side by side (flush + retention, size + permission,
                the queue pair, the two auto-create switches) so the form reads as groups
                instead of a corridor of labels. */}
            <Form
              form={configForm}
              layout="vertical"
              onValuesChange={() => {
                configPreviewRequest.invalidate();
                setConfigPreview(null);
                setConfigPreviewLoading(false);
              }}
            >
              <Row gutter={16}>
                <Col span={12}>
                  <Form.Item label={t('cluster.flushDiskType')} name="flushDiskType">
                    <Radio.Group>
                      <Radio value="SYNC_FLUSH">{t('cluster.syncFlush')}</Radio>
                      <Radio value="ASYNC_FLUSH">{t('cluster.asyncFlush')}</Radio>
                    </Radio.Group>
                  </Form.Item>
                </Col>
                <Col span={12}>
                  <Form.Item label={t('cluster.fileReservedTime')} name="fileReservedTime">
                    <InputNumber min={1} max={720} style={{ width: '100%' }} />
                  </Form.Item>
                </Col>
              </Row>
              {flushDiskChanged && (
                <Alert
                  type="warning"
                  showIcon
                  style={{ marginBottom: 12 }}
                  message={t('cluster.flushDiskRestartWarning')}
                />
              )}
              <Row gutter={16}>
                <Col span={12}>
                  <Form.Item label={t('cluster.maxMessageSize')} name="maxMessageSizeMB">
                    <InputNumber min={1} max={128} style={{ width: '100%' }} />
                  </Form.Item>
                </Col>
                <Col span={12}>
                  {/* Named options instead of a raw 0-7 number: the permission is a bitfield
                      and only 6/4/2/0 carry meaning for an operator. An unusual persisted
                      value (e.g. 7) still renders — the Select falls back to showing it raw. */}
                  <Form.Item label={t('cluster.brokerPermission')} name="brokerPermission">
                    <Select
                      options={[
                        { value: 6, label: t('cluster.permRW') },
                        { value: 4, label: t('cluster.permR') },
                        { value: 2, label: t('cluster.permW') },
                        { value: 0, label: t('cluster.permNone') },
                      ]}
                    />
                  </Form.Item>
                </Col>
              </Row>
              <Row gutter={16}>
                <Col span={12}>
                  <Form.Item
                    label={t('cluster.writeQueues')}
                    name="writeQueueNums"
                    tooltip={t('cluster.queueMatchHint')}
                  >
                    <InputNumber min={1} max={256} style={{ width: '100%' }} />
                  </Form.Item>
                </Col>
                <Col span={12}>
                  <Form.Item
                    label={t('cluster.readQueues')}
                    name="readQueueNums"
                    tooltip={t('cluster.queueMatchHint')}
                  >
                    <InputNumber min={1} max={256} style={{ width: '100%' }} />
                  </Form.Item>
                </Col>
              </Row>
              <Row gutter={16}>
                <Col span={12}>
                  <Form.Item
                    label={t('cluster.autoCreateTopic')}
                    name="autoCreateTopicEnable"
                    valuePropName="checked"
                  >
                    <Switch />
                  </Form.Item>
                </Col>
                <Col span={12}>
                  <Form.Item
                    label={t('cluster.autoCreateSubGroup')}
                    name="autoCreateSubscriptionGroup"
                    valuePropName="checked"
                  >
                    <Switch />
                  </Form.Item>
                </Col>
              </Row>
            </Form>
            {renderConfigPreview()}
          </Modal>
        )}
      </div>
    );
  }

  // ─── Tab 2: NameServer 管理 (rmq_nameserver 注册表) ────────────────────────

  function renderNameServerTab() {
    const nsSearchText = searchText(nsSearch);
    const filteredRegistry = nsRegistry.filter((entry) => {
      if (!nsSearchText) return true;
      return (
        searchText(entry.name).includes(nsSearchText) ||
        searchText(entry.namesrvAddr).includes(nsSearchText) ||
        searchText(entry.k8sNamespace).includes(nsSearchText) ||
        searchText(entry.k8sId).includes(nsSearchText)
      );
    });

    const registryColumns: ColumnsType<NameserverRegistryEntry> = [
      {
        title: t('common.name'),
        dataIndex: 'name',
        key: 'name',
        width: 180,
        sorter: (a, b) => compareText(a.name, b.name),
        render: (name: string | null) => (
          <Text strong style={{ fontSize: 14 }}>
            {safeText(name)}
          </Text>
        ),
      },
      {
        title: t('cluster.nsAddr'),
        dataIndex: 'namesrvAddr',
        key: 'namesrvAddr',
        sorter: (a, b) => compareText(a.namesrvAddr, b.namesrvAddr),
        render: (addr: string | null) => <Text style={{ fontSize: 14 }}>{safeText(addr)}</Text>,
      },
      {
        title: t('cluster.k8sId'),
        dataIndex: 'k8sId',
        key: 'k8sId',
        width: 180,
        sorter: (a, b) => compareText(a.k8sId, b.k8sId),
        render: (k8sId: string | null) =>
          k8sId ? (
            <Text style={{ fontFamily: 'monospace', fontSize: 14 }}>{k8sId}</Text>
          ) : (
            <Text type="secondary">-</Text>
          ),
      },
      {
        title: t('cluster.k8sNamespace'),
        dataIndex: 'k8sNamespace',
        key: 'k8sNamespace',
        width: 180,
        sorter: (a, b) => compareText(a.k8sNamespace, b.k8sNamespace),
        render: (ns: string | null) =>
          ns ? <Text style={{ fontSize: 14 }}>{ns}</Text> : <Text type="secondary">-</Text>,
      },
      {
        title: t('common.status'),
        dataIndex: 'status',
        key: 'status',
        width: 90,
        sorter: (a, b) => safeText(a.status).localeCompare(safeText(b.status)),
        render: (status: string | null) => {
          const map: Record<string, { color: string; label: string }> = {
            healthy: { color: 'green', label: t('cluster.running') },
            warning: { color: 'gold', label: t('cluster.warning') },
            error: { color: 'red', label: t('cluster.error') },
            offline: { color: 'default', label: t('cluster.offline') },
          };
          const cfg = map[status ?? ''] ?? { color: 'default', label: safeText(status) };
          return <Tag color={cfg.color}>{cfg.label}</Tag>;
        },
      },
      {
        title: t('cluster.nsDescription'),
        dataIndex: 'description',
        key: 'description',
        ellipsis: true,
        render: (desc: string | null) => safeText(desc) || <Text type="secondary">-</Text>,
      },
      {
        title: t('common.actions'),
        key: 'action',
        width: 260,
        render: (_: unknown, record: NameserverRegistryEntry) => {
          const matchedCluster = resolveNameserverRegistryCluster(record);
          return (
            <Flex gap={6} justify="flex-end">
              <Button
                size="small"
                icon={<EyeOutlined />}
                disabled={!matchedCluster}
                loading={
                  nsConfigDiffState.loading && nsConfigDiffState.cluster?.id === matchedCluster?.id
                }
                onClick={() => {
                  if (matchedCluster) void openNameServerConfigDiff(matchedCluster);
                }}
              >
                {t('cluster.nsConfigDiff')}
              </Button>
              <Button
                size="small"
                icon={<EditOutlined />}
                style={{ borderColor: '#722ed1', color: '#722ed1' }}
                onClick={() => openNsEditModal(record)}
              >
                {t('common.edit')}
              </Button>
              <Button
                size="small"
                danger
                icon={<DeleteOutlined />}
                onClick={() => handleNsDelete(record)}
              >
                {t('common.delete')}
              </Button>
            </Flex>
          );
        },
      },
    ];

    return (
      <div>
        <Flex justify="space-between" style={{ marginBottom: 16 }}>
          <Space>
            <Input.Search
              placeholder={t('cluster.searchNs')}
              allowClear
              onSearch={setNsSearch}
              onChange={(e) => !e.target.value && setNsSearch('')}
              style={{ width: 240 }}
            />
          </Space>
          <Button type="primary" icon={<PlusOutlined />} onClick={openNsCreateModal}>
            {t('cluster.createNameServer')}
          </Button>
        </Flex>
        <Card styles={{ body: { padding: 0 } }}>
          <Table
            columns={registryColumns}
            dataSource={filteredRegistry}
            rowKey="id"
            pagination={{ pageSize: 20 }}
            size="small"
            tableLayout="fixed"
            scroll={{ x: tableScrollX(registryColumns) }}
          />
        </Card>
      </div>
    );
  }

  // ─── Tab 3: Proxy 管理 (flat table) ────────────────────────────────────────

  function renderProxyTab() {
    type ProxyRow = ProxyDetail;
    const proxySearchText = searchText(proxySearch);

    const allProxies: ProxyRow[] = registryClusters
      .filter((c) => (c.proxies?.length ?? 0) > 0)
      .flatMap((c) =>
        (c.proxies ?? [])
          .filter((p) => {
            const matchSearch = !proxySearchText || searchText(p.addr).includes(proxySearchText);
            return matchSearch;
          })
          .map((p) => ({
            ...p,
            clusterId: c.id,
            clusterName: c.name,
            nsClusterName: c.nsClusterName,
          })),
      );

    const proxyColumns: ColumnsType<ProxyRow> = [
      {
        title: t('cluster.proxyClusterName'),
        dataIndex: 'nsClusterName',
        key: 'nsClusterName',
        minWidth: 160,
        sorter: (a, b) => a.nsClusterName.localeCompare(b.nsClusterName),
        render: (name: string) => (
          <Text strong style={{ fontSize: 14 }}>
            {name}
          </Text>
        ),
      },
      {
        title: t('cluster.proxyAddr'),
        dataIndex: 'addr',
        key: 'addr',
        // 唯一可伸展列：容器比表宽时余量集中在此，其余列保持声明宽度
        minWidth: 200,
        sorter: (a, b) => compareText(a.addr, b.addr),
        render: (addr: string | null) => <Text style={{ fontSize: 14 }}>{safeText(addr)}</Text>,
      },
      {
        title: t('common.status'),
        dataIndex: 'status',
        key: 'status',
        width: 90,
        sorter: (a, b) => a.status.localeCompare(b.status),
        render: (status: string) => {
          const map: Record<string, { color: string; label: string }> = {
            healthy: { color: 'green', label: t('cluster.running') },
            warning: { color: 'gold', label: t('cluster.warning') },
            error: { color: 'red', label: t('cluster.error') },
            offline: { color: 'default', label: t('cluster.offline') },
          };
          const cfg = map[status] ?? { color: 'default', label: status };
          return <Tag color={cfg.color}>{cfg.label}</Tag>;
        },
      },
      {
        title: t('cluster.connections'),
        dataIndex: 'connections',
        key: 'connections',
        width: 100,
        align: 'right',
        sorter: (a, b) => a.connections - b.connections,
        render: (v: number) => v.toLocaleString(),
      },
      {
        title: t('cluster.remotingPort'),
        dataIndex: 'remotingPort',
        key: 'remotingPort',
        // 「Remoting 端口」= 8 拉丁字符 + 2 汉字 + 排序图标 + padding 实测需 ~130，120 会截断表头
        width: 140,
        align: 'center',
        sorter: (a, b) => a.remotingPort - b.remotingPort,
      },
      {
        title: t('cluster.grpcPort'),
        dataIndex: 'grpcPort',
        key: 'grpcPort',
        width: 100,
        align: 'center',
        sorter: (a, b) => a.grpcPort - b.grpcPort,
      },
      {
        title: t('common.actions'),
        key: 'action',
        width: 160,
        render: (_: unknown, record: ProxyRow) => (
          <Flex gap={6} justify="flex-end">
            <Button
              size="small"
              icon={<EyeOutlined />}
              style={{ borderColor: '#1677ff', color: '#1677ff' }}
              onClick={() => setSelectedProxy(record)}
            >
              {t('common.detail')}
            </Button>
            <Button
              size="small"
              icon={<ReloadOutlined />}
              style={{ borderColor: '#faad14', color: '#faad14' }}
              onClick={() => {
                Modal.confirm({
                  title: t('cluster.confirmRestart'),
                  content: t('cluster.restartProxyConfirm', { addr: record.addr }),
                  okText: t('common.confirm'),
                  cancelText: t('common.cancel'),
                  onOk: async () => {
                    // antd's confirm wrapper drops a rejected onOk: without this catch a failed
                    // restart leaves the operator with no outcome at all — no toast, and a dialog
                    // that resets its spinner as if nothing had been requested.
                    try {
                      await restartProxy({ clusterId: record.clusterId, addr: record.addr });
                      await requestRefresh('operation');
                      message.success(t('cluster.restartProxySubmitted', { addr: record.addr }));
                    } catch {
                      message.error(t('cluster.restartProxyFailed', { addr: record.addr }));
                    }
                  },
                });
              }}
            >
              {t('cluster.restart')}
            </Button>
          </Flex>
        ),
      },
    ];

    return (
      <div>
        <Flex justify="space-between" style={{ marginBottom: 16 }}>
          <Space>
            <Input.Search
              placeholder={t('cluster.searchProxy')}
              allowClear
              onSearch={setProxySearch}
              onChange={(e) => !e.target.value && setProxySearch('')}
              style={{ width: 240 }}
            />
          </Space>
          <Button type="primary" icon={<PlusOutlined />} onClick={openConnectModal}>
            {t('cluster.createCluster')}
          </Button>
        </Flex>
        <Card styles={{ body: { padding: 0 } }}>
          <Table
            columns={proxyColumns}
            dataSource={allProxies}
            loading={registryLoading}
            rowKey={(r) => `${r.clusterName}-${r.addr}`}
            pagination={{ pageSize: 20 }}
            size="small"
            tableLayout="fixed"
            scroll={{ x: tableScrollX(proxyColumns) }}
          />
        </Card>
      </div>
    );
  }

  // ─── Tab 4: K8s 证书管理 ───────────────────────────────────────────────────

  // ─── Render ─────────────────────────────────────────────────────────────────

  const {
    brokers: totalBrokers,
    nameServers: totalNameServers,
    proxies: totalProxies,
  } = countClusterComponents(clusters);

  const registryDataLoadFailed =
    registryClustersLoadFailed || nsRegistryLoadFailed || k8sIdOptionsLoadFailed;

  return (
    <div style={{ padding: 24 }}>
      <PageHeader
        title={t('cluster.title')}
        subtitle={`${t('common.total')} ${clusters.length} ${t('cluster.title')} · ${totalBrokers} Broker · ${totalNameServers} NameServer · ${totalProxies} Proxy`}
        extra={
          <Flex align="center" gap={8}>
            <Button
              size="small"
              icon={<ReloadOutlined spin={loading} />}
              aria-label={t('common.refresh')}
              onClick={() => {
                void requestRefresh('manual');
                void loadNsRegistry();
                void loadRegistryClusters();
              }}
            >
              {t('common.refresh')}
            </Button>
            <Flex align="center" gap={6}>
              {(autoRefresh || refreshFailed) && (
                <span
                  title={
                    refreshFailed
                      ? t('common.refreshFailed')
                      : autoRefresh
                        ? t('common.liveRefresh')
                        : t('common.autoRefresh')
                  }
                  style={{
                    width: 6,
                    height: 6,
                    borderRadius: '50%',
                    background: refreshFailed ? '#ff4d4f' : '#52c41a',
                    display: 'inline-block',
                    animation: refreshFailed ? undefined : 'livePulse 1.5s ease-in-out infinite',
                  }}
                />
              )}
              <Text type={refreshFailed ? 'danger' : 'secondary'} style={{ fontSize: 14 }}>
                {refreshFailed
                  ? t('common.refreshFailed')
                  : autoRefresh
                    ? t('common.liveRefresh')
                    : t('common.autoRefresh')}
              </Text>
              <Switch
                size="small"
                checked={autoRefresh}
                aria-label={t('common.autoRefresh')}
                onChange={handleAutoRefreshChange}
              />
            </Flex>
          </Flex>
        }
      />
      {instanceLoadError && (
        <Alert
          type="error"
          showIcon
          message={instanceLoadError}
          action={
            <Button size="small" onClick={() => setInstanceLoadKey((key) => key + 1)}>
              {t('common.retry')}
            </Button>
          }
          style={{ marginBottom: 16 }}
        />
      )}
      {registryDataLoadFailed && (
        <Alert
          type="warning"
          showIcon
          message={t('common.fetchDataFailed')}
          action={
            <Button size="small" onClick={() => setRegistryReloadNonce((nonce) => nonce + 1)}>
              {t('common.retry')}
            </Button>
          }
          style={{ marginBottom: 16 }}
        />
      )}
      <style>{`
        @keyframes livePulse {
          0%, 100% { opacity: 1; box-shadow: 0 0 0 0 rgba(82, 196, 26, 0.4); }
          50% { opacity: 0.6; box-shadow: 0 0 0 4px rgba(82, 196, 26, 0); }
        }
      `}</style>
      {/* ─── NameServer 注册表新建/编辑弹窗 ─── */}
      <Modal
        title={
          nsModalMode === 'create' ? t('cluster.createNameServer') : t('cluster.editNameServer')
        }
        open={nsCreateModalOpen}
        onCancel={() => setNsCreateModalOpen(false)}
        onOk={() => void handleNsSubmit()}
        confirmLoading={nsSubmitting}
        okText={t('common.confirm')}
        cancelText={t('common.cancel')}
        destroyOnHidden
      >
        <InfoBanner
          title={t('cluster.nsAddrGuidanceTitle')}
          description={t('cluster.nsAddrGuidance')}
          data-testid="nameserver-address-guidance"
        />
        <Form form={nsCreateForm} layout="vertical" style={{ marginTop: 16 }}>
          <Form.Item
            name="name"
            label={t('common.name')}
            rules={[{ required: true, message: t('common.name') }]}
          >
            <Input placeholder="rocketmq1" />
          </Form.Item>
          <Form.Item
            name="namesrvAddr"
            label={t('cluster.nsAddr')}
            rules={[{ required: true, message: t('cluster.nsAddr') }]}
          >
            <Input placeholder={t('cluster.nsAddrPlaceholder')} />
          </Form.Item>
          <Form.Item name="k8sId" label={t('cluster.k8sId')} extra={t('cluster.k8sIdExtra')}>
            <Select
              allowClear
              placeholder={t('cluster.k8sIdPlaceholder')}
              options={k8sIdOptions.map((k8sId) => ({ value: k8sId, label: k8sId }))}
            />
          </Form.Item>
          <Form.Item name="k8sNamespace" label={t('cluster.k8sNamespace')}>
            <Input placeholder="rocketmq1" />
          </Form.Item>
          <Form.Item name="description" label={t('cluster.nsDescription')}>
            <Input.TextArea rows={2} />
          </Form.Item>
        </Form>
      </Modal>
      <Tabs items={tabItems} defaultActiveKey="broker" />
      <Modal
        title={t('cluster.proxyDetailTitle', { addr: selectedProxy?.addr ?? '' })}
        open={Boolean(selectedProxy)}
        onCancel={() => setSelectedProxy(null)}
        footer={<Button onClick={() => setSelectedProxy(null)}>{t('common.close')}</Button>}
        width={560}
        destroyOnHidden
      >
        {selectedProxy && (
          <Descriptions column={1} bordered size="small">
            <Descriptions.Item label={t('cluster.k8sName')}>
              {selectedProxy.clusterName}
            </Descriptions.Item>
            <Descriptions.Item label={t('cluster.nsClusterName')}>
              {selectedProxy.nsClusterName}
            </Descriptions.Item>
            <Descriptions.Item label={t('cluster.proxyAddr')}>
              <Text copyable code>
                {selectedProxy.addr}
              </Text>
            </Descriptions.Item>
            <Descriptions.Item label={t('common.status')}>
              <Tag
                color={
                  selectedProxy.status === 'healthy'
                    ? 'green'
                    : selectedProxy.status === 'warning'
                      ? 'gold'
                      : selectedProxy.status === 'error'
                        ? 'red'
                        : 'default'
                }
              >
                {selectedProxy.status}
              </Tag>
            </Descriptions.Item>
            <Descriptions.Item label={t('cluster.connections')}>
              {selectedProxy.connections.toLocaleString()}
            </Descriptions.Item>
            <Descriptions.Item label={t('cluster.remotingPort')}>
              {selectedProxy.remotingPort}
            </Descriptions.Item>
            <Descriptions.Item label={t('cluster.grpcPort')}>
              {selectedProxy.grpcPort}
            </Descriptions.Item>
          </Descriptions>
        )}
      </Modal>

      {renderNameServerConfigDiffModal()}
      {renderBrokerConfigDiffModal()}

      <Modal
        title={t('cluster.testConnectionTitle')}
        open={connectModalOpen}
        onCancel={closeConnectModal}
        okText={t('cluster.testConnection')}
        cancelText={t('common.close')}
        confirmLoading={connectTesting}
        onOk={handleTestConnection}
        width={560}
        destroyOnHidden
      >
        <Text type="secondary">{t('cluster.testConnectionDesc')}</Text>
        <InfoBanner
          title={t('cluster.nsAddrGuidanceTitle')}
          description={t('cluster.nsAddrGuidance')}
          data-testid="nameserver-address-guidance"
        />
        <Form form={connectForm} layout="vertical" style={{ marginTop: 16 }}>
          <Form.Item
            name="namesrvAddr"
            label={t('cluster.nsAddr')}
            rules={[{ required: true, message: t('cluster.nsAddrPlaceholder') }]}
          >
            <Input
              placeholder={t('cluster.nsAddrPlaceholder')}
              onPressEnter={handleTestConnection}
            />
          </Form.Item>
        </Form>
        {probeResult && (
          <Descriptions column={1} bordered size="small">
            <Descriptions.Item label={t('common.status')}>
              <Tag color={probeResult.connected ? 'green' : 'red'}>
                {probeResult.connected
                  ? t('cluster.testConnectionSuccess')
                  : t('cluster.testConnectionFailed')}
              </Tag>
            </Descriptions.Item>
            <Descriptions.Item label={t('cluster.probeClusterName')}>
              {probeResult.clusterName}
            </Descriptions.Item>
            <Descriptions.Item label={t('cluster.probeBrokerCount')}>
              {probeResult.brokerCount}
            </Descriptions.Item>
            <Descriptions.Item label={t('cluster.probeBrokers')}>
              {probeResult.brokerNames.length > 0 ? probeResult.brokerNames.join(', ') : '-'}
            </Descriptions.Item>
            <Descriptions.Item label={t('cluster.probeElapsed')}>
              {probeResult.elapsedMillis}
            </Descriptions.Item>
          </Descriptions>
        )}
      </Modal>
    </div>
  );
};

export default ClusterPage;

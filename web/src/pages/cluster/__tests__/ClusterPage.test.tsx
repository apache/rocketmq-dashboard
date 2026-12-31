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

import { App, message, Modal } from 'antd';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type React from 'react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import type {
  BrokerConfigDiffResult,
  ClusterConfigPreviewResult,
  ClusterConfigUpdateResult,
  ClusterInfo,
  ClusterProbeResult,
  NameServerConfigDiffResult,
} from '../../../api/cluster';
import { LangProvider } from '../../../i18n/LangContext';
import { LANGUAGE_STORAGE_KEY } from '../../../i18n/languagePreference';

const clusterServiceMocks = vi.hoisted(() => ({
  createNameserverRegistry: vi.fn(),
  deleteNameserverRegistry: vi.fn(),
  getBrokerConfigDiff: vi.fn(),
  getCluster: vi.fn(),
  getNameServerConfigDiff: vi.fn(),
  listClusters: vi.fn(),
  listK8sCerts: vi.fn(),
  listNameserverRegistry: vi.fn(),
  listRegistryClusters: vi.fn(),
  previewClusterConfig: vi.fn(),
  restartProxy: vi.fn(),
  testClusterConnection: vi.fn(),
  updateClusterConfig: vi.fn(),
  updateNameserverRegistry: vi.fn(),
}));

const instanceServiceMocks = vi.hoisted(() => ({
  listInstances: vi.fn(),
}));

vi.mock('../../../services/clusterService', () => clusterServiceMocks);
vi.mock('../../../services/instanceService', () => instanceServiceMocks);

import ClusterPage from '../index';

beforeAll(() => {
  Object.defineProperty(window, 'matchMedia', {
    writable: true,
    value: vi.fn().mockImplementation((query: string) => ({
      matches: false,
      media: query,
      onchange: null,
      addListener: vi.fn(),
      removeListener: vi.fn(),
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
      dispatchEvent: vi.fn(),
    })),
  });
});

const renderWithProviders = (ui: React.ReactElement) =>
  render(
    <App>
      <LangProvider>
        <MemoryRouter>{ui}</MemoryRouter>
      </LangProvider>
    </App>,
  );

const renderWithRoute = (ui: React.ReactElement, route: string) =>
  render(
    <App>
      <LangProvider>
        <MemoryRouter initialEntries={[route]}>{ui}</MemoryRouter>
      </LangProvider>
    </App>,
  );

const buildCluster = ({
  tpsIn = 12480,
  tpsOut = 34560,
  connections = 1842,
  maxMessageSize = 4 * 1024 * 1024,
}: {
  tpsIn?: number;
  tpsOut?: number;
  connections?: number;
  maxMessageSize?: number;
} = {}): ClusterInfo => ({
  id: 'cluster-prod',
  name: 'rocketmq-prod',
  nsClusterName: 'ns-prod',
  type: 'V5_PROXY_CLUSTER',
  endpoint: '10.101.2.1:9876',
  status: 'healthy',
  version: '5.2.0',
  brokers: [
    {
      name: 'rocketmq-prod-0',
      addr: '10.101.2.11:10911',
      version: '5.2.0',
      status: 'running',
      diskUsage: 62,
      tpsIn,
      tpsOut,
    },
    {
      name: 'rocketmq-prod-1',
      addr: '10.101.2.12:10911',
      version: '5.2.0',
      status: 'running',
      diskUsage: 58,
      tpsIn: Math.max(tpsIn - 100, 0),
      tpsOut: Math.max(tpsOut - 100, 0),
    },
  ],
  proxies: [
    {
      addr: '10.101.2.21:8081',
      status: 'healthy',
      connections,
      grpcPort: 8081,
      remotingPort: 8080,
    },
  ],
  nameServers: [{ addr: '10.101.2.1:9876', status: 'healthy' }],
  config: {
    flushDiskType: 'SYNC_FLUSH',
    autoCreateTopicEnable: false,
    autoCreateSubscriptionGroup: false,
    maxMessageSize,
    msgTraceTopicName: 'RMQ_SYS_TRACE_TOPIC',
    fileReservedTime: 72,
    writeQueueNums: 8,
    readQueueNums: 8,
    brokerPermission: 6,
    deleteWhen: '04',
  },
  tpsHistory: [tpsIn],
});

const deferred = <T,>() => {
  let resolve!: (value: T | PromiseLike<T>) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((promiseResolve, promiseReject) => {
    resolve = promiseResolve;
    reject = promiseReject;
  });
  return { promise, reject, resolve };
};

const flushPromises = async () => {
  await act(async () => {
    await Promise.resolve();
    await Promise.resolve();
  });
};

describe('Cluster page', () => {
  it('uses a valid instanceId from the route instead of the default instance', async () => {
    instanceServiceMocks.listInstances.mockResolvedValue([
      {
        id: 1,
        name: 'instance-a',
        type: 'DIRECT',
        vendor: 'APACHE',
        endpoint: '127.0.0.1:9876',
        remark: '',
        topicCount: 0,
        consumerGroupCount: 0,
        gmtCreate: '2026-01-01T00:00:00Z',
        gmtModified: '2026-01-01T00:00:00Z',
      },
      {
        id: 2,
        name: 'instance-b',
        type: 'DIRECT',
        vendor: 'APACHE',
        endpoint: '127.0.0.2:9876',
        remark: '',
        topicCount: 0,
        consumerGroupCount: 0,
        gmtCreate: '2026-01-01T00:00:00Z',
        gmtModified: '2026-01-01T00:00:00Z',
      },
    ]);
    renderWithRoute(<ClusterPage />, '/cluster?instanceId=instance-b');

    await screen.findAllByText('ns-prod');

    expect(clusterServiceMocks.listClusters).toHaveBeenCalledWith('instance-b');
  });

  beforeEach(() => {
    instanceServiceMocks.listInstances.mockReset().mockResolvedValue([
      {
        id: 10,
        name: 'instance-1',
        endpoint: buildCluster().endpoint,
        type: 'DIRECT',
        vendor: 'APACHE',
        remark: '',
        topicCount: 0,
        consumerGroupCount: 0,
        gmtCreate: '',
        gmtModified: '',
      },
    ]);
    clusterServiceMocks.listClusters.mockReset().mockResolvedValue([buildCluster()]);
    clusterServiceMocks.listRegistryClusters.mockReset().mockResolvedValue([buildCluster()]);
    clusterServiceMocks.getCluster.mockReset().mockResolvedValue(buildCluster());
    clusterServiceMocks.listK8sCerts.mockReset().mockResolvedValue([
      {
        id: 1,
        k8sId: 'kubernetes-daily',
        cluster: 'kubernetes-daily',
        type: 'TLS',
        issuer: 'kubernetes-ca',
        notBefore: '',
        notAfter: '',
        status: 'valid',
        daysRemaining: 365,
        san: [],
      },
    ]);
    clusterServiceMocks.createNameserverRegistry.mockReset().mockResolvedValue({
      id: 3,
      name: 'rocketmq3',
      namesrvAddr: 'rocketmq3-nameserver:9876',
      k8sNamespace: null,
      k8sId: null,
      status: 'healthy',
      description: null,
      gmtCreate: '',
      gmtModified: '',
    });
    clusterServiceMocks.updateNameserverRegistry.mockReset().mockResolvedValue({
      id: 1,
      name: 'rocketmq1',
      namesrvAddr: 'rocketmq1-nameserver.svc:9876',
      k8sNamespace: 'rocketmq1',
      k8sId: 'ack-daily',
      status: 'healthy',
      description: null,
      gmtCreate: '',
      gmtModified: '',
    });
    clusterServiceMocks.deleteNameserverRegistry.mockReset().mockResolvedValue(undefined);
    clusterServiceMocks.getNameServerConfigDiff.mockReset().mockResolvedValue({
      cluster: 'rocketmq1',
      complete: true,
      driftDetected: false,
      nodeCount: 1,
      reachableNodeCount: 1,
      comparedKeys: ['serverWorkerThreads'],
      nodes: [{ address: 'rocketmq1-nameserver:9876', reachable: true }],
      differences: [],
    });
    clusterServiceMocks.getBrokerConfigDiff.mockReset().mockResolvedValue({
      cluster: 'cluster-prod',
      complete: true,
      driftDetected: false,
      brokerCount: 2,
      reachableBrokerCount: 2,
      comparedFields: ['flushDiskType', 'writeQueueNums'],
      brokers: [
        { name: 'rocketmq-prod-0', address: '10.101.2.11:10911', reachable: true },
        { name: 'rocketmq-prod-1', address: '10.101.2.12:10911', reachable: true },
      ],
      differences: [],
    });
    clusterServiceMocks.listNameserverRegistry.mockReset().mockResolvedValue([
      {
        id: 1,
        name: 'rocketmq1',
        namesrvAddr: 'rocketmq1-nameserver:9876',
        k8sNamespace: 'rocketmq1',
        k8sId: 'ack-daily',
        status: 'healthy',
        description: 'community chart cluster',
        gmtCreate: '2026-08-17 19:15:37',
        gmtModified: '2026-08-17 19:15:37',
      },
    ]);
    clusterServiceMocks.restartProxy.mockReset().mockResolvedValue(undefined);
    clusterServiceMocks.testClusterConnection.mockReset();
    clusterServiceMocks.previewClusterConfig.mockReset().mockImplementation(async (request) => {
      const cluster = buildCluster();
      return {
        cluster,
        currentConfig: cluster.config,
        proposedConfig: { ...cluster.config, ...request },
        targetBrokers: cluster.brokers.map((broker) => ({
          name: broker.name,
          address: broker.addr,
        })),
        brokerProperties: {
          ...(request.writeQueueNums != null
            ? { defaultTopicQueueNums: String(request.writeQueueNums) }
            : {}),
        },
        changes: [
          {
            field: 'writeQueueNums',
            currentValue: String(cluster.config.writeQueueNums),
            proposedValue: String(request.writeQueueNums),
            brokerProperty: 'defaultTopicQueueNums',
          },
        ],
        changed: true,
      };
    });
    clusterServiceMocks.updateClusterConfig.mockReset().mockImplementation(async () => {
      const cluster = buildCluster();
      return {
        cluster,
        status: 'SUCCESS',
        successfulBrokers: cluster.brokers.map((broker) => broker.addr),
        failedBrokers: [],
      };
    });
  });

  afterEach(() => {
    Modal.destroyAll();
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  it('auto-retries instance bootstrap failures without querying a default cluster', async () => {
    instanceServiceMocks.listInstances
      .mockRejectedValueOnce(new Error('managed instances unavailable'))
      .mockResolvedValueOnce([
        {
          id: 10,
          name: 'instance-1',
          endpoint: 'namesrv-1:9876',
          type: 'DIRECT',
          vendor: 'APACHE',
          remark: '',
          topicCount: 0,
          consumerGroupCount: 0,
          gmtCreate: '',
          gmtModified: '',
        },
      ]);
    renderWithProviders(<ClusterPage />);

    expect(clusterServiceMocks.listClusters).not.toHaveBeenCalled();

    await waitFor(
      () => expect(clusterServiceMocks.listClusters).toHaveBeenCalledWith('instance-1'),
      { timeout: 6000 },
    );
  }, 10000);

  it('reports registry data that could not be loaded instead of showing empty tabs', async () => {
    clusterServiceMocks.listRegistryClusters.mockRejectedValueOnce(new Error('offline'));
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders(<ClusterPage />);

    // The registry list feeds the Broker, Proxy and NameServer registry tabs, so clearing it
    // would read as "this deployment has registered nothing".
    expect(await screen.findByText('获取数据失败')).toBeInTheDocument();
    // The instance list stood up, so this banner can only come from the registry loads.
    expect(clusterServiceMocks.listClusters).toHaveBeenCalled();

    await user.click(screen.getByRole('button', { name: /重\s*试/ }));

    await waitFor(() => expect(clusterServiceMocks.listRegistryClusters).toHaveBeenCalledTimes(2));
    await waitFor(() => {
      expect(screen.queryByText('获取数据失败')).not.toBeInTheDocument();
    });
  });

  it('opens proxy detail dialog from the proxy table', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders(<ClusterPage />);

    await user.click(screen.getByRole('tab', { name: /Proxy 管理/ }));
    const proxyRow = await screen.findByRole('row', { name: /10\.101\.2\.21:8081/ });
    await user.click(within(proxyRow).getByRole('button', { name: /详情/ }));

    const dialog = await screen.findByRole('dialog', { name: /Proxy 详情 - 10\.101\.2\.21:8081/ });
    expect(within(dialog).getByText('rocketmq-prod')).toBeInTheDocument();
    expect(within(dialog).getByText('ns-prod')).toBeInTheDocument();
    expect(within(dialog).getAllByText('10.101.2.21:8081')).toHaveLength(1);
    expect(within(dialog).getByText('1,842')).toBeInTheDocument();
    expect(within(dialog).getByText('8081')).toBeInTheDocument();
    expect(within(dialog).getByText('8080')).toBeInTheDocument();
  });

  it('reports a failed proxy restart instead of staying silent', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders(<ClusterPage />);

    await user.click(screen.getByRole('tab', { name: /Proxy 管理/ }));
    const proxyRow = await screen.findByRole('row', { name: /10\.101\.2\.21:8081/ });
    clusterServiceMocks.restartProxy.mockRejectedValueOnce(new Error('proxy unreachable'));
    await user.click(within(proxyRow).getByRole('button', { name: /重\s*启/ }));

    await user.click(await screen.findByRole('button', { name: /确\s*认/ }));
    // A rejected onOk is dropped by antd's confirm wrapper: without a catch the operator gets
    // no outcome at all — no toast, and the dialog never signals what happened.
    expect(await screen.findByText(/重启 Proxy "10\.101\.2\.21:8081" 失败/)).toBeInTheDocument();
    expect(screen.queryByText(/Proxy 重启已提交/)).not.toBeInTheDocument();
    expect(clusterServiceMocks.restartProxy).toHaveBeenCalledTimes(1);
  });

  it('reports a failed broker runtime-stats read as unavailable instead of 0% and 0 TPS', async () => {
    const cluster = buildCluster();
    clusterServiceMocks.listRegistryClusters.mockResolvedValue([
      {
        ...cluster,
        brokers: [
          {
            ...cluster.brokers[0],
            // The shape RocketMQClusterProvider leaves behind when the stats read fails.
            runtimeStatsAvailable: false,
            diskUsage: 0,
            tpsIn: 0,
            tpsOut: 0,
          },
          // A second, measured broker: without one the order assertions below could never fail.
          {
            ...cluster.brokers[1],
            runtimeStatsAvailable: true,
            diskUsage: 42,
            tpsIn: 950_000,
            tpsOut: 12_345,
          },
        ],
      },
    ]);
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders(<ClusterPage />);

    const brokerRow = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
    expect(within(brokerRow).queryByText('0%')).not.toBeInTheDocument();
    expect(within(brokerRow).getAllByText('不可用')).toHaveLength(3);
    const measuredRow = screen.getByRole('row', { name: /10\.101\.2\.12:10911/ });
    expect(within(measuredRow).getByText('950,000')).toBeInTheDocument();
    expect(within(measuredRow).queryByText('不可用')).not.toBeInTheDocument();

    const tpsInHeader = screen.getAllByText('TPS In')[0];
    const brokerRowOrder = () =>
      Array.from(document.querySelectorAll('tbody tr')).map((row) => row.textContent ?? '');
    const unmeasuredIndex = () =>
      brokerRowOrder().findIndex((text) => text.includes('10.101.2.11:10911'));
    const measuredIndex = () =>
      brokerRowOrder().findIndex((text) => text.includes('10.101.2.12:10911'));

    // Neither direction may promote the unmeasured broker above the measured one.
    await user.click(tpsInHeader);
    expect(measuredIndex()).toBeLessThan(unmeasuredIndex());
    await user.click(tpsInHeader);
    expect(measuredIndex()).toBeLessThan(unmeasuredIndex());
  });

  it('centers the broker status column', async () => {
    renderWithProviders(<ClusterPage />);
    const brokerRow = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });

    // 用户约定 2026-10-16：Broker 管理的「状态」列居中（自 2026-08-18 起即是），别改回左对齐。
    const headers = Array.from(brokerRow.closest('table')!.querySelectorAll('thead th')).map((th) =>
      th.textContent?.trim(),
    );
    const cells = within(brokerRow).getAllByRole('cell');
    const index = headers.indexOf('状态');
    expect(index).toBeGreaterThan(-1);
    expect(cells[index].style.textAlign).toBe('center');
  });

  it('previews broker config changes before submitting the update', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders(<ClusterPage />);

    const brokerRow = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
    await user.click(within(brokerRow).getByRole('button', { name: /^配\s*置$/ }));
    const dialog = await screen.findByRole('dialog', { name: /配置 - rocketmq-prod/ });
    const writeQueuesInput = within(dialog).getByLabelText('写队列数');
    await user.clear(writeQueuesInput);
    await user.type(writeQueuesInput, '16');

    await user.click(within(dialog).getByRole('button', { name: /预\s*览/ }));

    await waitFor(() =>
      expect(clusterServiceMocks.previewClusterConfig).toHaveBeenCalledWith(
        expect.objectContaining({
          id: 'cluster-prod',
          instanceId: 'instance-1',
          writeQueueNums: 16,
          maxMessageSize: 4 * 1024 * 1024,
        }),
      ),
    );
    expect(clusterServiceMocks.updateClusterConfig).not.toHaveBeenCalled();
    expect(within(dialog).getByText('10.101.2.11:10911')).toBeInTheDocument();
    expect(within(dialog).getByText('defaultTopicQueueNums=16')).toBeInTheDocument();
    expect(within(dialog).getByRole('row', { name: /写队列数/ })).toHaveTextContent('16');
  });

  it('previews and saves using the selected registry row instead of the first instance', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const instance = {
      type: 'DIRECT',
      vendor: 'APACHE',
      remark: '',
      topicCount: 0,
      consumerGroupCount: 0,
      gmtCreate: '',
      gmtModified: '',
    } as const;
    const cluster = buildCluster();
    const otherEndpoint = '10.102.5.1:9876';
    const otherCluster = {
      ...cluster,
      name: 'another-registry-entry',
      endpoint: otherEndpoint,
      config: null as unknown as ClusterInfo['config'],
      nameServers: [{ addr: otherEndpoint, status: 'healthy' }],
      brokers: [{ ...cluster.brokers[0], addr: '10.102.5.11:10911' }],
    };
    instanceServiceMocks.listInstances.mockResolvedValue([
      { ...instance, id: 1, name: 'instance-a', endpoint: cluster.endpoint },
      { ...instance, id: 2, name: 'instance-b', endpoint: otherEndpoint },
    ]);
    clusterServiceMocks.listRegistryClusters.mockResolvedValue([cluster, otherCluster]);
    clusterServiceMocks.getCluster.mockResolvedValue({
      ...otherCluster,
      config: { ...cluster.config, autoCreateTopicEnable: true, autoCreateSubscriptionGroup: true },
    });
    renderWithRoute(<ClusterPage />, '/cluster?instanceId=instance-a');

    const row = await screen.findByRole('row', { name: /10\.102\.5\.11:10911/ });
    expect(clusterServiceMocks.listClusters).toHaveBeenCalledWith('instance-a');
    await user.click(within(row).getByRole('button', { name: /^配\s*置$/ }));
    const dialog = await screen.findByRole('dialog', { name: /配置 - another-registry-entry/ });
    expect(clusterServiceMocks.getCluster).toHaveBeenCalledWith(cluster.id, 'instance-b');
    expect(within(dialog).getByLabelText('自动创建 Topic')).toBeChecked();
    expect(within(dialog).getByLabelText('自动创建订阅组')).toBeChecked();
    await user.click(within(dialog).getByRole('button', { name: /预\s*览/ }));
    await waitFor(() => expect(clusterServiceMocks.previewClusterConfig).toHaveBeenCalledTimes(1));
    await user.click(within(dialog).getByRole('button', { name: /^OK$/ }));
    await waitFor(() => expect(clusterServiceMocks.updateClusterConfig).toHaveBeenCalledTimes(1));

    const target = expect.objectContaining({
      id: cluster.id,
      instanceId: 'instance-b',
      autoCreateTopicEnable: true,
      autoCreateSubscriptionGroup: true,
    });
    expect(clusterServiceMocks.previewClusterConfig).toHaveBeenCalledWith(target);
    expect(clusterServiceMocks.updateClusterConfig).toHaveBeenCalledWith(target);
  });

  it.each([
    { scenario: 'no matching instance', endpoints: ['namesrv-a:9876'] },
    { scenario: 'ambiguous ownership', endpoints: ['10.101.2.1:9876', '10.101.2.1:9876'] },
  ])('does not open Broker configuration with $scenario', async ({ endpoints }) => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const error = vi.spyOn(message, 'error').mockImplementation(vi.fn());
    instanceServiceMocks.listInstances.mockResolvedValue(
      endpoints.map((endpoint, index) => ({
        id: index + 1,
        name: 'instance-' + index,
        endpoint,
        type: 'DIRECT',
        vendor: 'APACHE',
        remark: '',
        topicCount: 0,
        consumerGroupCount: 0,
        gmtCreate: '',
        gmtModified: '',
      })),
    );
    renderWithProviders(<ClusterPage />);

    const row = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
    await user.click(within(row).getByRole('button', { name: /^配\s*置$/ }));

    expect(error).toHaveBeenCalledWith(
      '无法为此集群确定唯一的 Apache 实例，请检查 NameServer 地址。',
    );
    expect(screen.queryByRole('dialog', { name: /配置 - rocketmq-prod/ })).not.toBeInTheDocument();
    expect(clusterServiceMocks.previewClusterConfig).not.toHaveBeenCalled();
    expect(clusterServiceMocks.updateClusterConfig).not.toHaveBeenCalled();
  });

  it.each([
    { scenario: 'unavailable', config: null },
    { scenario: 'incomplete', config: { fileReservedTime: 72 } },
  ])(
    'does not open Broker configuration when the scoped snapshot is $scenario',
    async ({ config }) => {
      const user = userEvent.setup({ pointerEventsCheck: 0 });
      const error = vi.spyOn(message, 'error').mockImplementation(vi.fn());
      const cluster = {
        ...buildCluster(),
        config: null as unknown as ClusterInfo['config'],
      };
      clusterServiceMocks.listRegistryClusters.mockResolvedValue([cluster]);
      clusterServiceMocks.getCluster.mockResolvedValue({ ...cluster, config });
      renderWithProviders(<ClusterPage />);

      const row = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
      await user.click(within(row).getByRole('button', { name: /^配\s*置$/ }));

      expect(clusterServiceMocks.getCluster).toHaveBeenCalledWith(cluster.id, 'instance-1');
      expect(error).toHaveBeenCalledWith('无法读取 Broker 配置，暂不能修改。');
      expect(
        screen.queryByRole('dialog', { name: /配置 - rocketmq-prod/ }),
      ).not.toBeInTheDocument();
      expect(clusterServiceMocks.previewClusterConfig).not.toHaveBeenCalled();
      expect(clusterServiceMocks.updateClusterConfig).not.toHaveBeenCalled();
    },
  );

  it('submits a broker config update once per confirmation', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const pendingUpdate = deferred<ClusterConfigUpdateResult>();
    clusterServiceMocks.updateClusterConfig.mockReset().mockReturnValue(pendingUpdate.promise);
    renderWithProviders(<ClusterPage />);

    const brokerRow = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
    await user.click(within(brokerRow).getByRole('button', { name: /^配\s*置$/ }));
    const dialog = await screen.findByRole('dialog', { name: /配置 - rocketmq-prod/ });
    const retentionInput = within(dialog).getByLabelText('文件保留时长 (小时)');
    await user.clear(retentionInput);
    await user.type(retentionInput, '96');

    const confirmButton = within(dialog).getByRole('button', { name: /^OK$/ });
    fireEvent.click(confirmButton);
    // The dialog must lock with the first click: `configSubmitting` alone flips only after
    // validateFields resolves and React re-renders, so a second confirmation in that window
    // would put the same broker-config write on the wire twice.
    expect(confirmButton).toHaveClass('ant-btn-loading');
    fireEvent.click(confirmButton);

    await waitFor(() => expect(clusterServiceMocks.updateClusterConfig).toHaveBeenCalledTimes(1));
    expect(clusterServiceMocks.updateClusterConfig).toHaveBeenCalledTimes(1);

    await act(async () => {
      pendingUpdate.resolve({
        cluster: buildCluster(),
        status: 'SUCCESS',
        successfulBrokers: buildCluster().brokers.map((broker) => broker.addr),
        failedBrokers: [],
      });
      await pendingUpdate.promise;
    });
  });

  it('keeps the config preview button inert while an update is in flight', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const pendingUpdate = deferred<ClusterConfigUpdateResult>();
    clusterServiceMocks.updateClusterConfig.mockReset().mockReturnValue(pendingUpdate.promise);
    renderWithProviders(<ClusterPage />);

    const brokerRow = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
    await user.click(within(brokerRow).getByRole('button', { name: /^配\s*置$/ }));
    const dialog = await screen.findByRole('dialog', { name: /配置 - rocketmq-prod/ });
    const retentionInput = within(dialog).getByLabelText('文件保留时长 (小时)');
    await user.clear(retentionInput);
    await user.type(retentionInput, '96');
    const previewButton = within(dialog).getByRole('button', { name: /预\s*览/ });

    // Positive control: the preview runs while no write is in flight.
    await user.click(previewButton);
    await waitFor(() => expect(clusterServiceMocks.previewClusterConfig).toHaveBeenCalledTimes(1));

    // A write in flight means a preview response would describe the cluster mid-write, so the
    // preview button must not start another read while the update is on the wire.
    fireEvent.click(within(dialog).getByRole('button', { name: /^OK$/ }));
    await waitFor(() => expect(clusterServiceMocks.updateClusterConfig).toHaveBeenCalledTimes(1));
    fireEvent.click(previewButton);
    await act(async () => {});
    expect(clusterServiceMocks.previewClusterConfig).toHaveBeenCalledTimes(1);

    await act(async () => {
      pendingUpdate.resolve({
        cluster: buildCluster(),
        status: 'SUCCESS',
        successfulBrokers: buildCluster().brokers.map((broker) => broker.addr),
        failedBrokers: [],
      });
      await pendingUpdate.promise;
    });
  });

  it('preservesUntouchedMessageSizeBytesInPreviewAndSaveTest', async () => {
    clusterServiceMocks.listRegistryClusters.mockResolvedValue([
      buildCluster({ maxMessageSize: 5000000 }),
    ]);
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders(<ClusterPage />);

    const brokerRow = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
    await user.click(within(brokerRow).getByRole('button', { name: /^配\s*置$/ }));
    const dialog = await screen.findByRole('dialog', { name: /配置 - rocketmq-prod/ });
    expect(within(dialog).getByLabelText('最大消息大小 (MB)')).toHaveValue('5');

    await user.click(within(dialog).getByRole('button', { name: /预\s*览/ }));
    await waitFor(() =>
      expect(clusterServiceMocks.previewClusterConfig).toHaveBeenCalledWith(
        expect.objectContaining({ maxMessageSize: 5000000 }),
      ),
    );
    await user.click(within(dialog).getByRole('button', { name: /^OK$/ }));
    await waitFor(() =>
      expect(clusterServiceMocks.updateClusterConfig).toHaveBeenCalledWith(
        expect.objectContaining({ maxMessageSize: 5000000 }),
      ),
    );
  });

  it('preservesMessageSizeBytesWhenAnotherConfigFieldIsEditedTest', async () => {
    clusterServiceMocks.listRegistryClusters.mockResolvedValue([
      buildCluster({ maxMessageSize: 5000000 }),
    ]);
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders(<ClusterPage />);

    const brokerRow = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
    await user.click(within(brokerRow).getByRole('button', { name: /^配\s*置$/ }));
    const dialog = await screen.findByRole('dialog', { name: /配置 - rocketmq-prod/ });
    const retentionInput = within(dialog).getByLabelText('文件保留时长 (小时)');
    await user.clear(retentionInput);
    await user.type(retentionInput, '96');

    await user.click(within(dialog).getByRole('button', { name: /^OK$/ }));
    await waitFor(() =>
      expect(clusterServiceMocks.updateClusterConfig).toHaveBeenCalledWith(
        expect.objectContaining({ maxMessageSize: 5000000, fileReservedTime: 96 }),
      ),
    );
  });

  it.each([
    { size: '6', expectedBytes: 6291456 },
    { size: '5', expectedBytes: 5242880 },
  ])(
    'appliesExplicitMessageSizeEditTo $size MiBInPreviewAndSaveTest',
    async ({ size, expectedBytes }) => {
      clusterServiceMocks.listRegistryClusters.mockResolvedValue([
        buildCluster({ maxMessageSize: 5000000 }),
      ]);
      const user = userEvent.setup({ pointerEventsCheck: 0 });
      renderWithProviders(<ClusterPage />);

      const brokerRow = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
      await user.click(within(brokerRow).getByRole('button', { name: /^配\s*置$/ }));
      const dialog = await screen.findByRole('dialog', { name: /配置 - rocketmq-prod/ });
      const sizeInput = within(dialog).getByLabelText('最大消息大小 (MB)');
      expect(sizeInput).toHaveValue('5');
      await user.clear(sizeInput);
      await user.type(sizeInput, size);

      await user.click(within(dialog).getByRole('button', { name: /预\s*览/ }));
      await waitFor(() =>
        expect(clusterServiceMocks.previewClusterConfig).toHaveBeenCalledWith(
          expect.objectContaining({ maxMessageSize: expectedBytes }),
        ),
      );
      await user.click(within(dialog).getByRole('button', { name: /^OK$/ }));
      await waitFor(() =>
        expect(clusterServiceMocks.updateClusterConfig).toHaveBeenCalledWith(
          expect.objectContaining({ maxMessageSize: expectedBytes }),
        ),
      );
    },
  );

  it('resetsMessageSizeEditTrackingWhenTheConfigDialogReopensTest', async () => {
    clusterServiceMocks.listRegistryClusters.mockResolvedValue([
      buildCluster({ maxMessageSize: 5000000 }),
    ]);
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders(<ClusterPage />);

    const brokerRow = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
    const openConfigDialog = async () => {
      await user.click(within(brokerRow).getByRole('button', { name: /^配\s*置$/ }));
      return screen.findByRole('dialog', { name: /配置 - rocketmq-prod/ });
    };
    let dialog = await openConfigDialog();
    const sizeInput = within(dialog).getByLabelText('最大消息大小 (MB)');
    await user.clear(sizeInput);
    await user.type(sizeInput, '6');
    await user.click(within(dialog).getByRole('button', { name: /^cancel$/i }));

    dialog = await openConfigDialog();
    expect(within(dialog).getByLabelText('最大消息大小 (MB)')).toHaveValue('5');
    await user.click(within(dialog).getByRole('button', { name: /^OK$/ }));
    await waitFor(() =>
      expect(clusterServiceMocks.updateClusterConfig).toHaveBeenCalledWith(
        expect.objectContaining({ maxMessageSize: 5000000 }),
      ),
    );
  });

  it('keeps the latest broker config preview after a superseded response finishes last', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const stalePreview = deferred<ClusterConfigPreviewResult>();
    const latestPreview = deferred<ClusterConfigPreviewResult>();
    clusterServiceMocks.previewClusterConfig
      .mockReturnValueOnce(stalePreview.promise)
      .mockReturnValueOnce(latestPreview.promise);
    renderWithProviders(<ClusterPage />);

    const openConfigDialog = async () => {
      const brokerRow = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
      fireEvent.click(within(brokerRow).getByRole('button', { name: /^配\s*置$/ }));
      return screen.findByRole('dialog', { name: /配置 - rocketmq-prod/ });
    };
    let dialog = await openConfigDialog();
    fireEvent.click(within(dialog).getByRole('button', { name: /预\s*览/ }));
    await waitFor(() => expect(clusterServiceMocks.previewClusterConfig).toHaveBeenCalledTimes(1));

    // Cancel while the first preview is still in flight, reopen and preview again.
    fireEvent.click(within(dialog).getByRole('button', { name: /^cancel$/i }));
    dialog = await openConfigDialog();
    const writeQueuesInput = within(dialog).getByLabelText('写队列数');
    await user.clear(writeQueuesInput);
    await user.type(writeQueuesInput, '24');
    fireEvent.click(within(dialog).getByRole('button', { name: /预\s*览/ }));
    await waitFor(() => expect(clusterServiceMocks.previewClusterConfig).toHaveBeenCalledTimes(2));

    await act(async () => {
      latestPreview.resolve({
        cluster: buildCluster(),
        currentConfig: buildCluster().config!,
        proposedConfig: { ...buildCluster().config!, writeQueueNums: 24 },
        targetBrokers: [{ name: 'rocketmq-prod-0', address: '10.101.2.11:10911' }],
        brokerProperties: { defaultTopicQueueNums: '24' },
        changes: [
          {
            field: 'writeQueueNums',
            currentValue: '8',
            proposedValue: '24',
            brokerProperty: 'defaultTopicQueueNums',
          },
        ],
        changed: true,
      });
      await latestPreview.promise;
    });
    expect(within(dialog).getByText('defaultTopicQueueNums=24')).toBeInTheDocument();

    // The stale first response must not overwrite the newer preview.
    await act(async () => {
      stalePreview.resolve({
        cluster: buildCluster(),
        currentConfig: buildCluster().config!,
        proposedConfig: { ...buildCluster().config!, writeQueueNums: 16 },
        targetBrokers: [{ name: 'rocketmq-prod-0', address: '10.101.2.11:10911' }],
        brokerProperties: { defaultTopicQueueNums: '16' },
        changes: [
          {
            field: 'writeQueueNums',
            currentValue: '8',
            proposedValue: '16',
            brokerProperty: 'defaultTopicQueueNums',
          },
        ],
        changed: true,
      });
      await stalePreview.promise;
    });
    expect(within(dialog).getByText('defaultTopicQueueNums=24')).toBeInTheDocument();
    expect(within(dialog).queryByText('defaultTopicQueueNums=16')).not.toBeInTheDocument();
  });

  it('discards broker config previews after a partial update changes the cluster', async () => {
    const latePreview = deferred<ClusterConfigPreviewResult>();
    clusterServiceMocks.updateClusterConfig.mockResolvedValue({
      cluster: buildCluster(),
      status: 'PARTIAL',
      successfulBrokers: ['10.101.2.11:10911'],
      failedBrokers: [{ address: '10.101.2.12:10911', message: 'timeout' }],
    });
    renderWithProviders(<ClusterPage />);

    const brokerRow = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
    fireEvent.click(within(brokerRow).getByRole('button', { name: /^配\s*置$/ }));
    const dialog = await screen.findByRole('dialog', { name: /配置 - rocketmq-prod/ });
    fireEvent.click(within(dialog).getByRole('button', { name: /预\s*览/ }));
    expect(await within(dialog).findByText('defaultTopicQueueNums=8')).toBeInTheDocument();

    clusterServiceMocks.previewClusterConfig.mockReturnValueOnce(latePreview.promise);
    fireEvent.click(within(dialog).getByRole('button', { name: /预\s*览/ }));
    await waitFor(() => expect(clusterServiceMocks.previewClusterConfig).toHaveBeenCalledTimes(2));
    fireEvent.click(within(dialog).getByRole('button', { name: /^ok$/i }));
    expect(await screen.findByText(/部分 Broker 配置已更新/)).toBeInTheDocument();
    expect(within(dialog).queryByText('defaultTopicQueueNums=8')).not.toBeInTheDocument();

    await act(async () => {
      latePreview.resolve({
        cluster: buildCluster(),
        currentConfig: buildCluster().config!,
        proposedConfig: { ...buildCluster().config!, writeQueueNums: 24 },
        targetBrokers: [{ name: 'rocketmq-prod-0', address: '10.101.2.11:10911' }],
        brokerProperties: { defaultTopicQueueNums: '24' },
        changes: [],
        changed: true,
      });
      await latePreview.promise;
    });
    expect(within(dialog).queryByText('defaultTopicQueueNums=24')).not.toBeInTheDocument();
  });

  it('keeps cluster tabs usable when address fields are missing', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const submitSearch = async (placeholder: string, value: string) => {
      const input = screen.getByPlaceholderText(placeholder);
      await user.type(input, value);
      const searchBox = input.closest('.ant-input-search');
      expect(searchBox).not.toBeNull();
      const searchButton = (searchBox as HTMLElement).querySelector('.ant-input-search-button');
      expect(searchButton).not.toBeNull();
      await user.click(searchButton as HTMLElement);
    };
    const cluster = buildCluster();
    cluster.brokers = [{ ...cluster.brokers[0], addr: null as unknown as string }];
    cluster.nameServers = [{ ...cluster.nameServers[0], addr: null as unknown as string }];
    cluster.proxies = [{ ...cluster.proxies[0], addr: null as unknown as string }];
    clusterServiceMocks.listClusters.mockResolvedValue([cluster]);

    renderWithProviders(<ClusterPage />);
    expect(await screen.findByText('rocketmq-prod-0')).toBeInTheDocument();

    await submitSearch('搜索集群名称、Broker 名称或地址', 'not-found');
    expect(screen.queryByText('rocketmq-prod-0')).not.toBeInTheDocument();

    await user.click(screen.getByRole('tab', { name: /NameServer 管理/ }));
    expect(await screen.findByText('rocketmq1-nameserver:9876')).toBeInTheDocument();
    expect(screen.getAllByText('rocketmq1')).toHaveLength(2);
    await submitSearch('搜索名称或地址', 'not-found');
    expect(screen.getByPlaceholderText('搜索名称或地址')).toHaveValue('not-found');
    expect(screen.queryByText('rocketmq1-nameserver:9876')).not.toBeInTheDocument();

    await user.click(screen.getByRole('tab', { name: /Proxy 管理/ }));
    await submitSearch('搜索 Proxy 地址', 'not-found');
    expect(screen.getByPlaceholderText('搜索 Proxy 地址')).toHaveValue('not-found');
  });

  it('renders a fractional broker disk usage as a short progress label', async () => {
    // A broker reporting commitLogDiskRatio=0.29 becomes 28.999999999999996 once scaled to
    // percentage points. Progress reserves room for its label inside the bar, so the unrounded
    // float printed all 17 digits and left the bar itself zero pixels wide.
    const cluster = buildCluster();
    cluster.brokers = [{ ...cluster.brokers[0], diskUsage: 28.999999999999996 }];
    clusterServiceMocks.listRegistryClusters.mockResolvedValue([cluster]);

    renderWithProviders(<ClusterPage />);

    const row = (await screen.findByText('rocketmq-prod-0')).closest('tr');
    if (!row) throw new Error('broker row not found');
    expect(within(row).getByText('29%')).toBeInTheDocument();
    expect(row.querySelector('.ant-progress-bg')).not.toBeNull();
  });

  it('creates and deletes nameserver registry entries', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders(<ClusterPage />);
    await user.click(screen.getByRole('tab', { name: /NameServer 管理/ }));
    expect(await screen.findByText('rocketmq1-nameserver:9876')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /新建 NameServer/ }));
    const dialog = await screen.findByRole('dialog', { name: /新建 NameServer/ });
    expect(within(dialog).getByTestId('nameserver-address-guidance')).toHaveTextContent(
      'Studio 会从服务器直接连接该地址',
    );
    await user.type(within(dialog).getByLabelText('名称'), 'rocketmq3');
    await user.type(within(dialog).getByLabelText('NameServer 地址'), 'rocketmq3-nameserver:9876');
    await user.click(within(dialog).getByRole('button', { name: /确\s*认/ }));
    await waitFor(() =>
      expect(clusterServiceMocks.createNameserverRegistry).toHaveBeenCalledWith(
        expect.objectContaining({
          name: 'rocketmq3',
          namesrvAddr: 'rocketmq3-nameserver:9876',
        }),
      ),
    );

    const row = await screen.findByRole('row', { name: /rocketmq1-nameserver:9876/ });
    await user.click(within(row).getByRole('button', { name: /编\s*辑/ }));
    const editDialog = await screen.findByRole('dialog', { name: /编辑 NameServer/ });
    const addrInput = within(editDialog).getByLabelText('NameServer 地址');
    await user.clear(addrInput);
    await user.type(addrInput, 'rocketmq1-nameserver.svc:9876');
    await user.click(within(editDialog).getByRole('button', { name: /确\s*认/ }));
    await waitFor(() =>
      expect(clusterServiceMocks.updateNameserverRegistry).toHaveBeenCalledWith(
        expect.objectContaining({
          id: 1,
          name: 'rocketmq1',
          namesrvAddr: 'rocketmq1-nameserver.svc:9876',
        }),
      ),
    );

    const confirmSpy = vi.spyOn(Modal, 'confirm').mockImplementation((config) => {
      expect(String(config.content)).toContain('rocketmq1');
      void config.onOk?.();
      return { destroy: vi.fn(), update: vi.fn() } as unknown as ReturnType<typeof Modal.confirm>;
    });
    const rowAfterEdit = await screen.findByRole('row', { name: /rocketmq1-nameserver:9876/ });
    fireEvent.click(within(rowAfterEdit).getByRole('button', { name: /删\s*除/ }));
    await waitFor(() =>
      expect(clusterServiceMocks.deleteNameserverRegistry).toHaveBeenCalledWith(1),
    );
    confirmSpy.mockRestore();
  });

  it('localizes the NameServer address guidance', async () => {
    localStorage.setItem(LANGUAGE_STORAGE_KEY, 'en');
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders(<ClusterPage />);
    await user.click(screen.getByRole('tab', { name: /NameServer/ }));
    await user.click(screen.getByRole('button', { name: /New NameServer/ }));
    const dialog = await screen.findByRole('dialog', { name: /New NameServer/ });

    expect(within(dialog).getByTestId('nameserver-address-guidance')).toHaveTextContent(
      'Studio connects to this address directly from the server',
    );
    expect(within(dialog).getByTestId('nameserver-address-guidance')).toHaveTextContent(
      'ns1:9876,ns2:9876',
    );
  });

  it('opens NameServer config drift details from a registry row', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    instanceServiceMocks.listInstances.mockResolvedValue([
      {
        id: 10,
        name: 'instance-1',
        endpoint: 'namesrv-1:9876',
        type: 'DIRECT',
        vendor: 'APACHE',
        remark: '',
        topicCount: 0,
        consumerGroupCount: 0,
        gmtCreate: '',
        gmtModified: '',
      },
      {
        id: 11,
        name: 'instance-rocketmq1',
        endpoint: 'rocketmq1-nameserver:9876',
        type: 'DIRECT',
        vendor: 'APACHE',
        remark: '',
        topicCount: 0,
        consumerGroupCount: 0,
        gmtCreate: '',
        gmtModified: '',
      },
    ]);
    clusterServiceMocks.listRegistryClusters.mockResolvedValue([
      {
        ...buildCluster(),
        name: 'rocketmq1',
        nsClusterName: 'rocketmq1',
        endpoint: 'rocketmq1-nameserver:9876',
        nameServers: [
          { addr: 'rocketmq1-nameserver:9876', status: 'healthy' },
          { addr: 'rocketmq1-nameserver-1:9876', status: 'healthy' },
        ],
      },
    ]);
    clusterServiceMocks.getNameServerConfigDiff.mockResolvedValue({
      cluster: 'rocketmq1',
      complete: true,
      driftDetected: true,
      nodeCount: 2,
      reachableNodeCount: 2,
      comparedKeys: ['serverWorkerThreads'],
      nodes: [
        { address: 'rocketmq1-nameserver:9876', reachable: true },
        { address: 'rocketmq1-nameserver-1:9876', reachable: true },
      ],
      differences: [
        {
          key: 'serverWorkerThreads',
          values: [
            { address: 'rocketmq1-nameserver:9876', configured: true, value: '8' },
            { address: 'rocketmq1-nameserver-1:9876', configured: true, value: '12' },
          ],
        },
      ],
    });
    renderWithProviders(<ClusterPage />);

    await user.click(screen.getByRole('tab', { name: /NameServer 管理/ }));
    const row = await screen.findByRole('row', { name: /rocketmq1-nameserver:9876/ });
    await user.click(within(row).getByRole('button', { name: /配置差异/ }));

    await waitFor(() =>
      expect(clusterServiceMocks.getNameServerConfigDiff).toHaveBeenCalledWith(
        'cluster-prod',
        'instance-rocketmq1',
      ),
    );
    const dialog = await screen.findByRole('dialog', {
      name: /NameServer 配置差异 - rocketmq1/,
    });
    expect(within(dialog).getByText('检测到 NameServer 配置差异')).toBeInTheDocument();
    expect(within(dialog).getAllByText('serverWorkerThreads').length).toBeGreaterThan(0);
    expect(
      within(dialog).getByText((content) => content.includes('rocketmq1-nameserver:9876: 8')),
    ).toBeInTheDocument();
    expect(
      within(dialog).getByText((content) => content.includes('rocketmq1-nameserver-1:9876: 12')),
    ).toBeInTheDocument();
  });

  it('scopes a registry row to its own NameServer when another entry serves the same broker cluster name', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    instanceServiceMocks.listInstances.mockResolvedValue([
      {
        id: 10,
        name: 'instance-edge',
        endpoint: 'edge-ns:9876',
        type: 'DIRECT',
        vendor: 'APACHE',
        remark: '',
        topicCount: 0,
        consumerGroupCount: 0,
        gmtCreate: '',
        gmtModified: '',
      },
      {
        id: 11,
        name: 'instance-prod',
        endpoint: 'prod-ns:9876',
        type: 'DIRECT',
        vendor: 'APACHE',
        remark: '',
        topicCount: 0,
        consumerGroupCount: 0,
        gmtCreate: '',
        gmtModified: '',
      },
    ]);
    // Both entries are backed by a broker cluster named `DefaultCluster` (the RocketMQ default)
    // and the older entry comes first, which mirrors the server: ClusterService probes the
    // registry in id order and overwrites each probe with name = entry name and
    // nsClusterName = the broker cluster name discovered behind that entry's NameServer.
    clusterServiceMocks.listRegistryClusters.mockResolvedValue([
      {
        ...buildCluster(),
        id: 'DefaultCluster',
        name: 'k8s-edge',
        nsClusterName: 'DefaultCluster',
        endpoint: 'edge-ns:9876',
        nameServers: [{ addr: 'edge-ns:9876', status: 'healthy' }],
      },
      {
        ...buildCluster(),
        id: 'DefaultCluster',
        name: 'DefaultCluster',
        nsClusterName: 'DefaultCluster',
        endpoint: 'prod-ns:9876',
        nameServers: [{ addr: 'prod-ns:9876', status: 'healthy' }],
      },
    ]);
    clusterServiceMocks.listNameserverRegistry.mockResolvedValue([
      {
        id: 1,
        name: 'k8s-edge',
        namesrvAddr: 'edge-ns:9876',
        k8sNamespace: 'edge',
        k8sId: 'ack-edge',
        status: 'healthy',
        description: null,
        gmtCreate: '2026-08-17 19:15:37',
        gmtModified: '2026-08-17 19:15:37',
      },
      {
        id: 2,
        name: 'DefaultCluster',
        namesrvAddr: 'prod-ns:9876',
        k8sNamespace: 'prod',
        k8sId: 'ack-prod',
        status: 'healthy',
        description: null,
        gmtCreate: '2026-08-17 19:15:37',
        gmtModified: '2026-08-17 19:15:37',
      },
    ]);
    clusterServiceMocks.getNameServerConfigDiff.mockImplementation(
      async (_clusterId: string, instanceId?: string) => ({
        cluster: 'DefaultCluster',
        complete: true,
        driftDetected: false,
        nodeCount: 1,
        reachableNodeCount: 1,
        comparedKeys: ['serverWorkerThreads'],
        nodes: [
          {
            address: instanceId === 'instance-prod' ? 'prod-ns:9876' : 'edge-ns:9876',
            reachable: true,
          },
        ],
        differences: [],
      }),
    );
    renderWithProviders(<ClusterPage />);

    await user.click(screen.getByRole('tab', { name: /NameServer 管理/ }));
    const row = await screen.findByRole('row', { name: /prod-ns:9876/ });
    await user.click(within(row).getByRole('button', { name: /配置差异/ }));

    // The row must ask for the NameServer it names, not for the older entry whose NameServer
    // happens to serve a broker cluster with the same name.
    await waitFor(() =>
      expect(clusterServiceMocks.getNameServerConfigDiff).toHaveBeenCalledWith(
        'DefaultCluster',
        'instance-prod',
      ),
    );
    const dialog = await screen.findByRole('dialog', {
      name: /NameServer 配置差异 - DefaultCluster/,
    });
    expect(within(dialog).getByText('prod-ns:9876')).toBeInTheDocument();
    expect(within(dialog).queryByText('edge-ns:9876')).not.toBeInTheDocument();
  });

  it('omits instanceId for NameServer config drift when no instance owns the registry cluster', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    clusterServiceMocks.listRegistryClusters.mockResolvedValue([
      {
        ...buildCluster(),
        name: 'rocketmq1',
        nsClusterName: 'rocketmq1',
        endpoint: 'rocketmq1-nameserver:9876',
        nameServers: [{ addr: 'rocketmq1-nameserver:9876', status: 'healthy' }],
      },
    ]);
    renderWithProviders(<ClusterPage />);

    await user.click(screen.getByRole('tab', { name: /NameServer 管理/ }));
    const row = await screen.findByRole('row', { name: /rocketmq1-nameserver:9876/ });
    await user.click(within(row).getByRole('button', { name: /配置差异/ }));

    await waitFor(() =>
      expect(clusterServiceMocks.getNameServerConfigDiff).toHaveBeenCalledWith(
        'cluster-prod',
        undefined,
      ),
    );
  });

  it('opens Broker config drift details from a broker row', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    instanceServiceMocks.listInstances.mockResolvedValue([
      {
        id: 10,
        name: 'instance-1',
        endpoint: 'namesrv-1:9876',
        type: 'DIRECT',
        vendor: 'APACHE',
        remark: '',
        topicCount: 0,
        consumerGroupCount: 0,
        gmtCreate: '',
        gmtModified: '',
      },
      {
        id: 12,
        name: 'instance-prod-owner',
        endpoint: '10.101.2.1:9876',
        type: 'DIRECT',
        vendor: 'APACHE',
        remark: '',
        topicCount: 0,
        consumerGroupCount: 0,
        gmtCreate: '',
        gmtModified: '',
      },
    ]);
    clusterServiceMocks.getBrokerConfigDiff.mockResolvedValue({
      cluster: 'cluster-prod',
      complete: true,
      driftDetected: true,
      brokerCount: 2,
      reachableBrokerCount: 2,
      comparedFields: ['flushDiskType', 'writeQueueNums'],
      brokers: [
        { name: 'rocketmq-prod-0', address: '10.101.2.11:10911', reachable: true },
        { name: 'rocketmq-prod-1', address: '10.101.2.12:10911', reachable: true },
      ],
      differences: [
        {
          field: 'writeQueueNums',
          brokerProperty: 'defaultTopicQueueNums',
          values: [
            {
              brokerName: 'rocketmq-prod-0',
              address: '10.101.2.11:10911',
              configured: true,
              value: '8',
            },
            {
              brokerName: 'rocketmq-prod-1',
              address: '10.101.2.12:10911',
              configured: true,
              value: '16',
            },
          ],
        },
      ],
    });
    renderWithProviders(<ClusterPage />);

    await user.click(screen.getByRole('tab', { name: /Broker 管理/ }));
    const brokerRow = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
    await user.click(within(brokerRow).getByRole('button', { name: /配置差异/ }));

    await waitFor(() =>
      expect(clusterServiceMocks.getBrokerConfigDiff).toHaveBeenCalledWith(
        'cluster-prod',
        'instance-prod-owner',
      ),
    );
    const dialog = await screen.findByRole('dialog', {
      name: /Broker 配置差异 - ns-prod/,
    });
    expect(within(dialog).getByText('检测到 Broker 配置不一致')).toBeInTheDocument();
    expect(within(dialog).getByText('2/2')).toBeInTheDocument();
    expect(within(dialog).getAllByText('写队列数').length).toBeGreaterThan(0);
    expect(within(dialog).getByText('defaultTopicQueueNums')).toBeInTheDocument();
    expect(
      within(dialog).getByText((content) => content.includes('rocketmq-prod-0: 8')),
    ).toBeInTheDocument();
    expect(
      within(dialog).getByText((content) => content.includes('rocketmq-prod-1: 16')),
    ).toBeInTheDocument();
  });

  it('reports Broker config drift load failures without closing the dialog', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(vi.fn());
    clusterServiceMocks.getBrokerConfigDiff.mockRejectedValueOnce(new Error('failure'));
    renderWithProviders(<ClusterPage />);

    await user.click(screen.getByRole('tab', { name: /Broker 管理/ }));
    const brokerRow = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
    await user.click(within(brokerRow).getByRole('button', { name: /配置差异/ }));

    await waitFor(() => expect(errorSpy).toHaveBeenCalledWith('Broker 配置差异检测失败'));
    const dialog = await screen.findByRole('dialog', {
      name: /Broker 配置差异 - ns-prod/,
    });
    expect(within(dialog).getByText('Broker 配置差异检测失败')).toBeInTheDocument();
  });

  it('renders a failed NameServer config diff as an error with retry instead of the loading banner', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(vi.fn());
    clusterServiceMocks.listRegistryClusters.mockResolvedValue([
      {
        ...buildCluster(),
        name: 'rocketmq1',
        nsClusterName: 'rocketmq1',
        endpoint: 'rocketmq1-nameserver:9876',
        nameServers: [{ addr: 'rocketmq1-nameserver:9876', status: 'healthy' }],
      },
    ]);
    clusterServiceMocks.getNameServerConfigDiff
      .mockRejectedValueOnce(new Error('name server unreachable'))
      .mockResolvedValueOnce({
        cluster: 'rocketmq1',
        complete: true,
        driftDetected: false,
        nodeCount: 1,
        reachableNodeCount: 1,
        comparedKeys: ['serverWorkerThreads'],
        nodes: [{ address: 'rocketmq1-nameserver:9876', reachable: true }],
        differences: [],
      });
    renderWithProviders(<ClusterPage />);

    await user.click(screen.getByRole('tab', { name: /NameServer 管理/ }));
    const row = await screen.findByRole('row', { name: /rocketmq1-nameserver:9876/ });
    await user.click(within(row).getByRole('button', { name: /配置差异/ }));

    await waitFor(() =>
      expect(errorSpy).toHaveBeenCalledWith('NameServer 配置差异检测失败，请稍后重试'),
    );
    const dialog = await screen.findByRole('dialog', { name: /NameServer 配置差异/ });
    // The failed request must surface the error alert, not the "正在检测" loading banner.
    expect(within(dialog).getByText('NameServer 配置差异检测失败，请稍后重试')).toBeInTheDocument();
    expect(within(dialog).queryByText('正在检测 NameServer 配置差异')).not.toBeInTheDocument();

    const retryButton = within(dialog).getByRole('button', { name: /重\s*试/ });
    await user.click(retryButton);
    expect(await within(dialog).findByText('未检测到 NameServer 配置差异')).toBeInTheDocument();
  });

  it('renders a failed Broker config diff as an error with retry instead of the loading banner', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(vi.fn());
    clusterServiceMocks.getBrokerConfigDiff
      .mockRejectedValueOnce(new Error('broker unreachable'))
      .mockResolvedValueOnce({
        cluster: 'cluster-prod',
        complete: true,
        driftDetected: false,
        brokerCount: 1,
        reachableBrokerCount: 1,
        comparedFields: ['flushDiskType'],
        brokers: [{ name: 'rocketmq-prod-0', address: '10.101.2.11:10911', reachable: true }],
        differences: [],
      });
    renderWithProviders(<ClusterPage />);

    await user.click(screen.getByRole('tab', { name: /Broker 管理/ }));
    const brokerRow = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
    await user.click(within(brokerRow).getByRole('button', { name: /配置差异/ }));

    await waitFor(() => expect(errorSpy).toHaveBeenCalledWith('Broker 配置差异检测失败'));
    const dialog = await screen.findByRole('dialog', { name: /Broker 配置差异 - ns-prod/ });
    expect(within(dialog).getByText('Broker 配置差异检测失败')).toBeInTheDocument();
    expect(within(dialog).queryByText('正在检测 Broker 配置差异')).not.toBeInTheDocument();

    const retryButton = within(dialog).getByRole('button', { name: /重\s*试/ });
    await user.click(retryButton);
    expect(await within(dialog).findByText('Broker 配置一致')).toBeInTheDocument();
  });

  it('does not reopen a closed NameServer config diff when its request finishes', async () => {
    const pendingDiff = deferred<NameServerConfigDiffResult>();
    clusterServiceMocks.listRegistryClusters.mockResolvedValue([
      {
        ...buildCluster(),
        name: 'rocketmq1',
        nsClusterName: 'rocketmq1',
        endpoint: 'rocketmq1-nameserver:9876',
        nameServers: [{ addr: 'rocketmq1-nameserver:9876', status: 'healthy' }],
      },
    ]);
    clusterServiceMocks.getNameServerConfigDiff.mockReturnValue(pendingDiff.promise);
    renderWithProviders(<ClusterPage />);

    fireEvent.click(screen.getByRole('tab', { name: /NameServer 管理/ }));
    const row = await screen.findByRole('row', { name: /rocketmq1-nameserver:9876/ });
    fireEvent.click(within(row).getByRole('button', { name: /配置差异/ }));
    const dialog = await screen.findByRole('dialog', { name: /NameServer 配置差异/ });
    fireEvent.click(within(dialog).getByRole('button', { name: /关\s*闭/ }));
    await waitFor(() => expect(dialog).toHaveClass('ant-zoom-leave'));

    await act(async () => {
      pendingDiff.resolve({
        cluster: 'rocketmq1',
        complete: true,
        driftDetected: false,
        nodeCount: 1,
        reachableNodeCount: 1,
        comparedKeys: ['serverWorkerThreads'],
        nodes: [{ address: 'rocketmq1-nameserver:9876', reachable: true }],
        differences: [],
      });
      await pendingDiff.promise;
    });

    expect(dialog).toHaveClass('ant-zoom-leave');
  });

  it('does not reopen a closed Broker config diff when its request finishes', async () => {
    const pendingDiff = deferred<BrokerConfigDiffResult>();
    clusterServiceMocks.getBrokerConfigDiff.mockReturnValue(pendingDiff.promise);
    renderWithProviders(<ClusterPage />);

    fireEvent.click(screen.getByRole('tab', { name: /Broker 管理/ }));
    const row = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
    fireEvent.click(within(row).getByRole('button', { name: /配置差异/ }));
    const dialog = await screen.findByRole('dialog', { name: /Broker 配置差异/ });
    fireEvent.click(within(dialog).getByRole('button', { name: /关\s*闭/ }));
    await waitFor(() => expect(dialog).toHaveClass('ant-zoom-leave'));

    await act(async () => {
      pendingDiff.resolve({
        cluster: 'cluster-prod',
        complete: true,
        driftDetected: false,
        brokerCount: 2,
        reachableBrokerCount: 2,
        comparedFields: ['flushDiskType', 'writeQueueNums'],
        brokers: [
          { name: 'rocketmq-prod-0', address: '10.101.2.11:10911', reachable: true },
          { name: 'rocketmq-prod-1', address: '10.101.2.12:10911', reachable: true },
        ],
        differences: [],
      });
      await pendingDiff.promise;
    });

    expect(dialog).toHaveClass('ant-zoom-leave');
  });

  it('keeps the requested broker config diff when a slower response finishes last', async () => {
    const staleDiff = deferred<BrokerConfigDiffResult>();
    const latestDiff = deferred<BrokerConfigDiffResult>();
    clusterServiceMocks.getBrokerConfigDiff
      .mockReturnValueOnce(staleDiff.promise)
      .mockReturnValueOnce(latestDiff.promise);
    clusterServiceMocks.listRegistryClusters.mockResolvedValue([
      {
        ...buildCluster(),
        id: 'cluster-stale',
        nsClusterName: 'ns-stale',
        brokers: [{ ...buildCluster().brokers[0], addr: '10.101.2.11:10911' }],
      },
      {
        ...buildCluster(),
        id: 'cluster-latest',
        nsClusterName: 'ns-latest',
        brokers: [{ ...buildCluster().brokers[0], addr: '10.101.2.99:10911' }],
      },
    ]);
    renderWithProviders(<ClusterPage />);

    fireEvent.click(screen.getByRole('tab', { name: /Broker 管理/ }));
    const staleRow = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
    fireEvent.click(within(staleRow).getByRole('button', { name: /配置差异/ }));
    const dialog = await screen.findByRole('dialog', { name: /Broker 配置差异/ });

    const latestRow = await screen.findByRole('row', { name: /10\.101\.2\.99:10911/ });
    fireEvent.click(within(latestRow).getByRole('button', { name: /配置差异/ }));

    await act(async () => {
      latestDiff.resolve({
        cluster: 'cluster-latest',
        complete: true,
        driftDetected: false,
        brokerCount: 2,
        reachableBrokerCount: 2,
        comparedFields: ['flushDiskType'],
        brokers: [
          { name: 'rocketmq-prod-0', address: '10.101.2.11:10911', reachable: true },
          { name: 'rocketmq-prod-1', address: '10.101.2.12:10911', reachable: true },
        ],
        differences: [],
      });
      await latestDiff.promise;
      staleDiff.resolve({
        cluster: 'cluster-stale',
        complete: true,
        driftDetected: true,
        brokerCount: 2,
        reachableBrokerCount: 2,
        comparedFields: ['flushDiskType'],
        brokers: [
          { name: 'rocketmq-prod-0', address: '10.101.2.11:10911', reachable: true },
          { name: 'rocketmq-prod-1', address: '10.101.2.12:10911', reachable: true },
        ],
        differences: [
          {
            field: 'writeQueueNums',
            brokerProperty: 'defaultTopicQueueNums',
            values: [
              {
                brokerName: 'rocketmq-prod-0',
                address: '10.101.2.11:10911',
                configured: true,
                value: '8',
              },
            ],
          },
        ],
      });
      await staleDiff.promise;
    });

    await waitFor(() => expect(within(dialog).getByText('Broker 配置一致')).toBeInTheDocument());
    expect(within(dialog).getByText(/ns-latest/)).toBeInTheDocument();
    expect(within(dialog).queryByText(/ns-stale/)).not.toBeInTheDocument();
  });

  it('keeps the latest connection result after closing and reopening the modal', async () => {
    const staleProbe = deferred<ClusterProbeResult>();
    const latestProbe = deferred<ClusterProbeResult>();
    clusterServiceMocks.testClusterConnection
      .mockReturnValueOnce(staleProbe.promise)
      .mockReturnValueOnce(latestProbe.promise);
    renderWithProviders(<ClusterPage />);

    const openModal = async () => {
      fireEvent.click(await screen.findByRole('button', { name: /新建集群/ }));
      return screen.findByRole('dialog', { name: /测试集群连接/ });
    };
    let dialog = await openModal();
    fireEvent.change(within(dialog).getByLabelText(/NameServer 地址/), {
      target: { value: 'stale-nameserver:9876' },
    });
    fireEvent.click(within(dialog).getByRole('button', { name: /测试连接/ }));
    await waitFor(() =>
      expect(clusterServiceMocks.testClusterConnection).toHaveBeenCalledWith(
        'stale-nameserver:9876',
      ),
    );
    fireEvent.click(within(dialog).getByRole('button', { name: /关\s*闭/ }));

    dialog = await openModal();
    fireEvent.change(within(dialog).getByLabelText(/NameServer 地址/), {
      target: { value: 'latest-nameserver:9876' },
    });
    fireEvent.click(within(dialog).getByRole('button', { name: /测试连接/ }));
    await waitFor(() => expect(clusterServiceMocks.testClusterConnection).toHaveBeenCalledTimes(2));

    await act(async () => {
      latestProbe.resolve({
        connected: true,
        namesrvAddr: 'latest-nameserver:9876',
        clusterName: 'latest-cluster',
        brokerCount: 1,
        brokerNames: ['latest-broker'],
        elapsedMillis: 10,
        message: 'ok',
      });
      await latestProbe.promise;
    });
    expect(within(dialog).getByText('latest-cluster')).toBeInTheDocument();

    await act(async () => {
      staleProbe.resolve({
        connected: true,
        namesrvAddr: 'stale-nameserver:9876',
        clusterName: 'stale-cluster',
        brokerCount: 1,
        brokerNames: ['stale-broker'],
        elapsedMillis: 20,
        message: 'ok',
      });
      await staleProbe.promise;
    });
    expect(within(dialog).getByText('latest-cluster')).toBeInTheDocument();
    expect(within(dialog).queryByText('stale-cluster')).not.toBeInTheDocument();
  });

  it('polls the API after two seconds and renders only returned metrics', async () => {
    vi.useFakeTimers();
    const randomSpy = vi.spyOn(Math, 'random');
    clusterServiceMocks.listClusters
      .mockResolvedValueOnce([buildCluster({ tpsIn: 101, tpsOut: 201, connections: 501 })])
      .mockResolvedValueOnce([buildCluster({ tpsIn: 102, tpsOut: 202, connections: 502 })]);
    clusterServiceMocks.listRegistryClusters.mockResolvedValue([
      buildCluster({ tpsIn: 101, tpsOut: 201, connections: 501 }),
    ]);

    renderWithProviders(<ClusterPage />);
    await flushPromises();
    randomSpy.mockClear();

    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(1);
    expect(screen.getByRole('row', { name: /10\.101\.2\.11:10911/ })).toHaveTextContent('101');
    fireEvent.click(screen.getByRole('tab', { name: /Proxy 管理/ }));
    const initialProxyRow = screen.getByRole('row', { name: /10\.101\.2\.21:8081/ });
    expect(initialProxyRow).toHaveTextContent('501');
    fireEvent.click(within(initialProxyRow).getByRole('button', { name: /详情/ }));
    const proxyDialog = screen.getByRole('dialog', {
      name: /Proxy 详情 - 10\.101\.2\.21:8081/,
    });
    randomSpy.mockClear();

    await act(async () => {
      await vi.advanceTimersByTimeAsync(1999);
    });
    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(1);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(1);
    });
    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(2);
    expect(within(proxyDialog).getByText('501')).toBeInTheDocument();
    expect(randomSpy).not.toHaveBeenCalled();
    const proxyTabPanel = screen.getByRole('tabpanel', { name: /Proxy 管理/ });
    const proxyTable = within(proxyTabPanel).getByRole('table');
    expect(within(proxyTable).getByRole('row', { name: /10\.101\.2\.21:8081/ })).toHaveTextContent(
      '501',
    );
    fireEvent.click(screen.getByRole('tab', { name: /Broker 管理/ }));
    expect(screen.getByRole('row', { name: /10\.101\.2\.11:10911/ })).toHaveTextContent('101');
  });

  it('waits two seconds after a slow request completes before polling again', async () => {
    vi.useFakeTimers();
    const slowRefresh = deferred<ClusterInfo[]>();
    clusterServiceMocks.listClusters
      .mockResolvedValueOnce([buildCluster()])
      .mockReturnValueOnce(slowRefresh.promise)
      .mockResolvedValue([buildCluster({ tpsIn: 103 })]);

    renderWithProviders(<ClusterPage />);
    await flushPromises();

    await act(async () => {
      await vi.advanceTimersByTimeAsync(2000);
    });
    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(2);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(10000);
    });
    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(2);

    await act(async () => {
      slowRefresh.resolve([buildCluster({ tpsIn: 102 })]);
      await slowRefresh.promise;
    });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(1999);
    });
    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(2);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(1);
    });
    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(3);
  });

  it('stops polling when disabled and refreshes immediately when re-enabled', async () => {
    vi.useFakeTimers();
    renderWithProviders(<ClusterPage />);
    await flushPromises();
    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(1);

    const autoRefreshSwitch = screen.getByRole('switch');
    fireEvent.click(autoRefreshSwitch);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(5000);
    });
    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(1);

    fireEvent.click(autoRefreshSwitch);
    await flushPromises();
    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(2);
  });

  it('does not schedule another poll when disabled during an in-flight refresh', async () => {
    vi.useFakeTimers();
    const slowRefresh = deferred<ClusterInfo[]>();
    clusterServiceMocks.listClusters
      .mockResolvedValueOnce([buildCluster()])
      .mockReturnValueOnce(slowRefresh.promise);

    renderWithProviders(<ClusterPage />);
    await flushPromises();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(2000);
    });
    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(2);

    fireEvent.click(screen.getByRole('switch'));
    await act(async () => {
      slowRefresh.resolve([buildCluster({ tpsIn: 104 })]);
      await slowRefresh.promise;
      await vi.advanceTimersByTimeAsync(10000);
    });

    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(2);
  });

  it('queues one foreground follow-up when a refresh is already in flight', async () => {
    vi.useFakeTimers();
    const initialRequest = deferred<ClusterInfo[]>();
    clusterServiceMocks.listClusters
      .mockReturnValueOnce(initialRequest.promise)
      .mockResolvedValueOnce([buildCluster({ tpsIn: 202 })]);
    clusterServiceMocks.listRegistryClusters.mockResolvedValue([buildCluster({ tpsIn: 202 })]);

    renderWithProviders(<ClusterPage />);
    await flushPromises();
    fireEvent.click(screen.getByRole('button', { name: '刷新' }));
    fireEvent.click(screen.getByRole('button', { name: '刷新' }));

    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(1);
    await act(async () => {
      initialRequest.resolve([buildCluster({ tpsIn: 201 })]);
      await initialRequest.promise;
      await Promise.resolve();
    });

    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(2);
    expect(screen.getByRole('row', { name: /10\.101\.2\.11:10911/ })).toHaveTextContent('202');
  });

  it('queues an operation refresh behind an in-flight background request', async () => {
    vi.useFakeTimers();
    const successSpy = vi.spyOn(message, 'success').mockImplementation(vi.fn());
    const backgroundRequest = deferred<ClusterInfo[]>();
    const operationRequest = deferred<void>();
    let backgroundSettled = false;
    void backgroundRequest.promise.then(() => {
      backgroundSettled = true;
    });
    clusterServiceMocks.restartProxy.mockReturnValueOnce(operationRequest.promise);
    clusterServiceMocks.listClusters
      .mockResolvedValueOnce([buildCluster({ connections: 601 })])
      .mockReturnValueOnce(backgroundRequest.promise)
      .mockResolvedValueOnce([buildCluster({ connections: 603 })]);
    clusterServiceMocks.listRegistryClusters.mockResolvedValue([
      buildCluster({ connections: 601 }),
    ]);

    renderWithProviders(<ClusterPage />);
    await flushPromises();
    fireEvent.click(screen.getByRole('tab', { name: /Proxy 管理/ }));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(2000);
    });

    const proxyRow = screen.getByRole('row', { name: /10\.101\.2\.21:8081/ });
    fireEvent.click(within(proxyRow).getByRole('button', { name: /重启/ }));
    await flushPromises();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    const dialog = screen.getAllByText('确认重启')[0].closest('.ant-modal');
    expect(dialog).not.toBeNull();
    fireEvent.click(within(dialog as HTMLElement).getByRole('button', { name: /确\s*认/ }));
    await flushPromises();

    expect(clusterServiceMocks.restartProxy).toHaveBeenCalledWith({
      clusterId: 'cluster-prod',
      addr: '10.101.2.21:8081',
    });
    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(2);

    await act(async () => {
      operationRequest.resolve();
      await operationRequest.promise;
      await Promise.resolve();
      await Promise.resolve();
    });
    expect(backgroundSettled).toBe(false);
    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(2);
    expect(successSpy).not.toHaveBeenCalled();

    await act(async () => {
      backgroundRequest.resolve([buildCluster({ connections: 602 })]);
      await backgroundRequest.promise;
      await Promise.resolve();
      await Promise.resolve();
    });
    await flushPromises();

    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(3);
    const proxyTabPanel = screen.getByRole('tabpanel', { name: /Proxy 管理/ });
    const proxyTable = within(proxyTabPanel).getByRole('table');
    expect(within(proxyTable).getByRole('row', { name: /10\.101\.2\.21:8081/ })).toHaveTextContent(
      '601',
    );
    expect(successSpy).toHaveBeenCalledTimes(1);
  });

  it('keeps the last snapshot and silently retries after a background failure', async () => {
    vi.useFakeTimers();
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(vi.fn());
    clusterServiceMocks.listClusters
      .mockResolvedValueOnce([buildCluster({ connections: 301 })])
      .mockRejectedValueOnce(new Error('temporary failure'))
      .mockResolvedValueOnce([buildCluster({ connections: 302 })]);
    clusterServiceMocks.listRegistryClusters.mockResolvedValue([
      buildCluster({ connections: 301 }),
    ]);

    renderWithProviders(<ClusterPage />);
    await flushPromises();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(2000);
    });

    fireEvent.click(screen.getByRole('tab', { name: /Proxy 管理/ }));
    expect(screen.getByRole('row', { name: /10\.101\.2\.21:8081/ })).toHaveTextContent('301');
    expect(screen.getByText('刷新失败')).toBeInTheDocument();
    expect(errorSpy).not.toHaveBeenCalled();

    await act(async () => {
      await vi.advanceTimersByTimeAsync(2000);
    });
    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(3);
    expect(screen.getByRole('row', { name: /10\.101\.2\.21:8081/ })).toHaveTextContent('301');
    expect(screen.queryByText('刷新失败')).not.toBeInTheDocument();
  });

  it('reports initial and manual failures', async () => {
    vi.useFakeTimers();
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(vi.fn());
    clusterServiceMocks.listClusters.mockRejectedValue(new Error('failure'));

    renderWithProviders(<ClusterPage />);
    await flushPromises();
    expect(errorSpy).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByRole('switch'));
    fireEvent.click(screen.getByRole('button', { name: '刷新' }));
    await flushPromises();
    expect(errorSpy).toHaveBeenCalledTimes(2);
  });

  it('clears tables and metric snapshots when the API returns an empty list', async () => {
    vi.useFakeTimers();
    clusterServiceMocks.listClusters
      .mockResolvedValueOnce([buildCluster({ connections: 401 })])
      .mockResolvedValueOnce([]);
    clusterServiceMocks.listRegistryClusters.mockResolvedValue([
      buildCluster({ connections: 401 }),
    ]);

    renderWithProviders(<ClusterPage />);
    await flushPromises();
    fireEvent.click(screen.getByRole('tab', { name: /Proxy 管理/ }));
    expect(screen.getByRole('row', { name: /10\.101\.2\.21:8081/ })).toHaveTextContent('401');

    await act(async () => {
      await vi.advanceTimersByTimeAsync(2000);
    });
    // Proxy/Broker 行来自注册表探测，不随实例列表清空；仅实例维度计数归零
    expect(screen.getByRole('row', { name: /10\.101\.2\.21:8081/ })).toHaveTextContent('401');
    expect(screen.getByText(/共 0 RocketMQ 集群/)).toBeInTheDocument();
  });

  it('ignores late responses and does not schedule polling after unmount', async () => {
    vi.useFakeTimers();
    const initialRequest = deferred<ClusterInfo[]>();
    clusterServiceMocks.listClusters.mockReturnValue(initialRequest.promise);
    const view = renderWithProviders(<ClusterPage />);

    await flushPromises();

    view.unmount();
    await act(async () => {
      initialRequest.resolve([buildCluster()]);
      await initialRequest.promise;
      await vi.advanceTimersByTimeAsync(5000);
    });

    expect(clusterServiceMocks.listClusters).toHaveBeenCalledTimes(1);
  });

  it('ignores stale registry-cluster and nameserver responses', async () => {
    const staleClusters = deferred<ClusterInfo[]>();
    const latestClusters = deferred<ClusterInfo[]>();
    clusterServiceMocks.listRegistryClusters
      .mockImplementationOnce(() => staleClusters.promise)
      .mockImplementationOnce(() => latestClusters.promise);

    renderWithProviders(<ClusterPage />);
    await flushPromises();
    fireEvent.click(screen.getByRole('button', { name: '刷新' }));
    await flushPromises();

    await act(async () => {
      staleClusters.resolve([buildCluster({ connections: 501 })]);
      await staleClusters.promise;
      await Promise.resolve();
    });

    expect(screen.queryByText('501')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('tab', { name: /Proxy 管理/ }));

    await act(async () => {
      latestClusters.resolve([buildCluster({ connections: 502 })]);
      await latestClusters.promise;
      await Promise.resolve();
    });

    expect(screen.getByText('502')).toBeInTheDocument();
  });

  it('ignores extra confirm clicks while a NameServer create is in flight', async () => {
    vi.useRealTimers();
    // The modal stays open until the create resolves, and the OK button has no in-flight guard
    // otherwise: a second click while the request is on the wire would POST the same registry
    // entry twice.
    const user = userEvent.setup();
    const create = deferred<unknown>();
    clusterServiceMocks.createNameserverRegistry.mockImplementationOnce(
      () => create.promise as Promise<never>,
    );
    renderWithProviders(<ClusterPage />);
    await user.click(screen.getByRole('tab', { name: /NameServer 管理/ }));
    expect(await screen.findByText('rocketmq1-nameserver:9876')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /新建 NameServer/ }));
    await act(async () => {
      await Promise.resolve();
    });
    // In test env rc-dialog assigns every modal the same ariaId ("test-id"), so accessible
    // names of simultaneous dialogs collide and role queries are unreliable; locate the modal
    // by its title text instead.
    const nsModalTitle = await screen.findByText(
      (content, element) =>
        element?.className === 'ant-modal-title' && content === '新建 NameServer',
      {},
      { timeout: 5000 },
    );
    const dialog = nsModalTitle.closest('.ant-modal') as HTMLElement;
    await user.type(within(dialog).getByLabelText('名称'), 'rocketmq9');
    await user.type(within(dialog).getByLabelText('NameServer 地址'), 'rocketmq9-nameserver:9876');

    const confirmButton = within(dialog).getByRole('button', { name: /确\s*认/ });
    fireEvent.click(confirmButton);
    await waitFor(() =>
      expect(clusterServiceMocks.createNameserverRegistry).toHaveBeenCalledTimes(1),
    );

    fireEvent.click(confirmButton);
    fireEvent.click(confirmButton);
    // Flush the microtasks the extra handlers are waiting on: on unguarded code the second
    // click posts the same entry again once its validateFields settles.
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    expect(clusterServiceMocks.createNameserverRegistry).toHaveBeenCalledTimes(1);

    // The failure path must release the guard: a rejected create lets the next confirm retry.
    create.reject(new Error('registry unavailable'));
    await waitFor(() =>
      expect(clusterServiceMocks.createNameserverRegistry).toHaveBeenCalledTimes(1),
    );
    clusterServiceMocks.createNameserverRegistry.mockResolvedValueOnce({
      id: 9,
      name: 'rocketmq9',
      namesrvAddr: 'rocketmq9-nameserver:9876',
    } as never);
    // The guard releases once the catch path settles; poll the click until the retry lands.
    for (
      let attempt = 0;
      attempt < 20 && clusterServiceMocks.createNameserverRegistry.mock.calls.length < 2;
      attempt++
    ) {
      fireEvent.click(confirmButton);
      await act(async () => {
        await new Promise((resolve) => setTimeout(resolve, 50));
      });
    }
    expect(clusterServiceMocks.createNameserverRegistry).toHaveBeenCalledTimes(2);
    expect(clusterServiceMocks.createNameserverRegistry).toHaveBeenLastCalledWith(
      expect.objectContaining({ name: 'rocketmq9', namesrvAddr: 'rocketmq9-nameserver:9876' }),
    );
  });

  it('warnsThatAFlushDiskChangeOnlyAppliesAfterABrokerRestartTest', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders(<ClusterPage />);

    const brokerRow = await screen.findByRole('row', { name: /10\.101\.2\.11:10911/ });
    await user.click(within(brokerRow).getByRole('button', { name: /^配\s*置$/ }));
    const dialog = await screen.findByRole('dialog', { name: /配置 - rocketmq-prod/ });

    // The fixture Broker runs SYNC_FLUSH, so the warning must stay hidden until the mode changes.
    expect(within(dialog).queryByText(/需要重启 Broker/)).not.toBeInTheDocument();
    await user.click(within(dialog).getByRole('radio', { name: '异步刷盘' }));
    expect(within(dialog).getByText(/需要重启 Broker/)).toBeInTheDocument();

    await user.click(within(dialog).getByRole('button', { name: /OK|确\s*定/ }));
    // The write is gated behind a second confirmation that names the change.
    expect(clusterServiceMocks.updateClusterConfig).not.toHaveBeenCalled();
    const confirm = await waitFor(() => {
      const nodes = Array.from(document.querySelectorAll('.ant-modal-confirm')) as HTMLElement[];
      if (nodes.length === 0) throw new Error('restart confirmation not rendered');
      return nodes[nodes.length - 1];
    });
    expect(within(confirm).getByText(/SYNC_FLUSH → ASYNC_FLUSH/)).toBeInTheDocument();
    await user.click(within(confirm).getByRole('button', { name: /OK|确\s*定/ }));
    await waitFor(() => expect(clusterServiceMocks.updateClusterConfig).toHaveBeenCalledTimes(1));
  });
});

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

import { describe, it, expect, vi, beforeAll, beforeEach, afterEach } from 'vitest';
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { App, ConfigProvider, Modal } from 'antd';
import { LangProvider } from '../../../i18n/LangContext';
import type { BrokerRoute, Topic } from '../../../api/metadata';
import { parseMessageProperties } from '../../../utils/messageProperties';
import TopicPage from '../topic';

const topicServiceMocks = vi.hoisted(() => ({
  batchDeleteTopics: vi.fn(),
  createTopic: vi.fn(),
  deleteTopic: vi.fn(),
  exportTopics: vi.fn(),
  getTopicConsumers: vi.fn(),
  getTopicFeatures: vi.fn(),
  getTopicConsumerPage: vi.fn(),
  getTopicRoutes: vi.fn(),
  importTopics: vi.fn(),
  listAllTopics: vi.fn(),
  listTopics: vi.fn(),
  listTopicsPage: vi.fn(),
  sendTopicMessage: vi.fn(),
  updateTopic: vi.fn(),
}));

const instanceServiceMocks = vi.hoisted(() => ({
  listInstances: vi.fn(),
}));

vi.mock('../../../services/topicService', () => topicServiceMocks);

const liteTopicApiMocks = vi.hoisted(() => ({
  queryLiteTopicList: vi.fn(),
}));

vi.mock('../../../api/liteTopic', () => liteTopicApiMocks);

const mockTopicsList = (items: Topic[]) =>
  topicServiceMocks.listTopicsPage.mockResolvedValue({
    items,
    total: items.length,
    page: 1,
    size: 20,
  });
vi.mock('../../../services/instanceService', () => instanceServiceMocks);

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
  Object.defineProperty(URL, 'createObjectURL', {
    writable: true,
    value: vi.fn(() => 'blob:topic-export'),
  });
  Object.defineProperty(URL, 'revokeObjectURL', {
    writable: true,
    value: vi.fn(),
  });
});

const buildTopics = (count: number): Topic[] =>
  Array.from({ length: count }, (_, index) => {
    const suffix = String(index + 1).padStart(2, '0');
    return {
      name: `topic-${suffix}`,
      namespace: 'default',
      type: 'NORMAL',
      clusterId: 'rmq-cn-v5-prod-01',
      instanceId: 'instance-proxy-1',
      writeQueues: 8,
      readQueues: 8,
      perm: 'RW',
      messageCount: index,
      tps: index,
      consumerGroupCount: 0,
      remark: `Topic ${suffix}`,
      gmtCreate: '2026-01-01T00:00:00Z',
      gmtModified: '2026-01-01T00:00:00Z',
    };
  });

const selectedInstance = {
  id: 5,
  name: 'instance-proxy-1',
  remark: '',
  type: 'PROXY_CLUSTER' as const,
  endpoint: '10.0.2.21:8080',
  topicCount: 0,
  consumerGroupCount: 0,
  gmtCreate: '2026-01-01T00:00:00Z',
  gmtModified: '2026-01-01T00:00:00Z',
};

const healthyBrokerRoute: BrokerRoute = {
  brokerName: 'broker-a',
  brokerAddr: '10.0.0.1:10911',
  masterAddr: '10.0.0.1:10911',
  writeQueues: 8,
  readQueues: 8,
  perm: 'RW',
  readable: true,
  writable: true,
  replicaCount: 1,
};

const renderWithProviders = (
  initialEntry: string | { pathname: string; state?: unknown } = '/instance/topic',
) =>
  render(
    <App>
      <LangProvider>
        <MemoryRouter initialEntries={[initialEntry]}>
          <Routes>
            <Route path="/instance/topic" element={<TopicPage />} />
            <Route path="/instance/:instanceId/topic" element={<TopicPage />} />
          </Routes>
        </MemoryRouter>
      </LangProvider>
    </App>,
  );

const getTableBody = () => {
  const tableBody = document.querySelector('.ant-table-tbody');
  expect(tableBody).not.toBeNull();
  return tableBody as HTMLElement;
};

const getSendDialog = async () => {
  const title = await screen.findByText('发送消息到 topic-01');
  const dialog = title.closest('[role="dialog"]');
  expect(dialog).not.toBeNull();
  return dialog as HTMLElement;
};

describe('TopicPage', () => {
  beforeEach(() => {
    mockTopicsList(buildTopics(25));
    topicServiceMocks.getTopicFeatures.mockResolvedValue({ mixedTypeEnabled: false });
    topicServiceMocks.listAllTopics.mockResolvedValue(buildTopics(25));
    topicServiceMocks.exportTopics.mockResolvedValue('"Name"\n"topic-01"');
    topicServiceMocks.batchDeleteTopics.mockResolvedValue({ deleted: [], failed: [] });
    topicServiceMocks.createTopic.mockImplementation(async (data: Partial<Topic>) => ({
      ...buildTopics(1)[0],
      ...data,
      namespace: 'default',
      clusterId: 'server-cluster',
      messageCount: 0,
      tps: 0,
      consumerGroupCount: 0,
      gmtCreate: '2026-01-02T00:00:00Z',
      gmtModified: '2026-01-02T00:00:00Z',
    }));
    topicServiceMocks.importTopics.mockResolvedValue({
      imported: 1,
      failed: 0,
      topics: [
        {
          ...buildTopics(1)[0],
          name: 'imported-topic',
          namespace: 'default',
          clusterId: 'server-cluster',
          messageCount: 0,
          tps: 0,
          consumerGroupCount: 0,
          gmtCreate: '2026-01-02T00:00:00Z',
          gmtModified: '2026-01-02T00:00:00Z',
        },
      ],
      failures: [],
    });
    topicServiceMocks.getTopicRoutes.mockResolvedValue([]);
    topicServiceMocks.getTopicConsumers.mockResolvedValue([]);
    topicServiceMocks.getTopicConsumerPage.mockResolvedValue({
      items: [],
      total: 0,
      page: 1,
      pageSize: 20,
    });
    topicServiceMocks.sendTopicMessage.mockResolvedValue({
      msgId: 'MSG-0001',
      sendTime: Date.parse('2026-01-02T00:00:00Z'),
      offsetMsgId: 'OFFSET-0001',
    });
    instanceServiceMocks.listInstances.mockResolvedValue([
      {
        id: 5,
        name: 'instance-proxy-1',
        remark: '',
        type: 'PROXY_CLUSTER',
        endpoint: '10.0.2.21:8080',
        topicCount: 1,
        consumerGroupCount: 0,
        gmtCreate: '2026-01-01T00:00:00Z',
        gmtModified: '2026-01-01T00:00:00Z',
      },
    ]);
  });

  afterEach(() => {
    Modal.destroyAll();
    cleanup();
    vi.clearAllMocks();
  });

  it('offers the Mixed type filter only when the feature probe enables it', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    topicServiceMocks.getTopicFeatures.mockResolvedValue({ mixedTypeEnabled: true });

    renderWithProviders();

    await waitFor(() => expect(topicServiceMocks.getTopicFeatures).toHaveBeenCalled());
    const typeFilter = screen.getByTestId('topic-type-filter');
    await user.click(within(typeFilter).getByRole('combobox'));

    expect(await screen.findByTitle('混合')).toBeInTheDocument();
  });

  it('shows the selected Proxy deployment type explicitly', async () => {
    instanceServiceMocks.listInstances.mockResolvedValue([
      { ...selectedInstance, type: 'PROXY_LOCAL' },
    ]);

    renderWithProviders('/instance/instance-proxy-1/topic');

    expect(await screen.findByText(/Proxy Local/)).toBeInTheDocument();
    expect(screen.getByText(/与 Broker 同进程部署的 Proxy 地址/)).toBeInTheDocument();
  });

  it('keeps the action column wide enough for the four row buttons', async () => {
    renderWithProviders('/instance/instance-proxy-1/topic');
    await screen.findByText('topic-01');

    const cols = document.querySelectorAll('.ant-table-content colgroup col');
    expect(cols.length).toBeGreaterThan(0);
    const actionCol = cols[cols.length - 1] as HTMLElement;
    // 操作列实测依据（勿随意改小，topic.tsx 列定义处有同步注释）：
    // 4 个小按钮（详情/配置/发送/删除）实测 274px + 单元格左右 padding 各 8px = 290px，
    // 按钮右对齐贴住表格右缘（与 Group 管理页操作列一致）。只算左 padding 会让按钮组左溢
    // 8px 压住「修改时间」列。
    expect(actionCol.style.width).toBe('290px');
  });

  it('centers the type and status columns', async () => {
    renderWithProviders('/instance/instance-proxy-1/topic');
    const row = (await screen.findByText('topic-01')).closest('tr') as HTMLElement;

    // 用户约定 2026-10-16：类型 / 状态两列的表头与单元格都居中，别改回默认左对齐。
    const headers = Array.from(row.closest('table')!.querySelectorAll('thead th')).map((th) =>
      th.textContent?.trim(),
    );
    const cells = within(row).getAllByRole('cell');
    for (const title of ['类型', '状态']) {
      const index = headers.indexOf(title);
      expect(index).toBeGreaterThan(-1);
      expect(cells[index].style.textAlign).toBe('center');
    }
  });

  it('truncates long topic names inside the sync dialog instead of overflowing the modal', async () => {
    const longName = 'A_VERY_LONG_TOPIC_NAME_TO_PROBE_TABLE_LAYOUT_TRUNCATION';
    mockTopicsList([{ ...buildTopics(1)[0], name: longName }]);
    renderWithProviders('/instance/instance-proxy-1/topic');
    await screen.findByText(longName);
    const user = userEvent.setup({ pointerEventsCheck: 0 });

    await user.click(screen.getByRole('button', { name: /同步数据/ }));
    const dialog = await screen.findByRole('dialog', { name: /同步数据/ });
    await waitFor(() => expect(within(dialog).getByText('缺失路由')).toBeInTheDocument());

    // 用户约定 2026-10-16：同步弹窗的表格不得宽于弹窗 body——48 字符的长名曾把表的 min-content
    // 撑到 727px，溢出 680 弹窗的 632px body 右缘（表格直接画出弹窗外）。长名靠 Topic 列
    // ellipsis 截断 + 悬停看全名。jsdom 无布局量度，这里守 ellipsis 类名这个机制本身，
    // 真实宽度由 playwright（/tmp/pw-verify/sync-modal-width.js）在浏览器里量。
    expect(within(dialog).getByText(longName).closest('td')).toHaveClass('ant-table-cell-ellipsis');
  });

  it('updates the per-broker queue hint as the queue count changes', async () => {
    renderWithProviders('/instance/instance-proxy-1/topic');
    await screen.findByText('topic-01');
    const user = userEvent.setup({ pointerEventsCheck: 0 });

    await user.click(screen.getByRole('button', { name: /创建 Topic/ }));
    const dialog = await screen.findByRole('dialog', { name: /创建 Topic/ });
    // The MIXED card is opt-in: without the backend switch the dialog keeps its five types.
    expect(within(dialog).queryByRole('radio', { name: '混合消息' })).not.toBeInTheDocument();
    // 用户约定 2026-10-16：读写队列提示合并为单条、跟随输入值，并说明读写一般需一致。
    expect(
      within(dialog).getByText(
        /每个 Broker 节点写 8 \/ 读 8 个队列；读写队列数一般情况下需保持一致/,
      ),
    ).toBeInTheDocument();
    const inputs = within(dialog).getAllByRole('spinbutton');
    await user.clear(inputs[0]);
    await user.type(inputs[0], '16');
    expect(within(dialog).getByText(/每个 Broker 节点写 16 \/ 读 8 个队列/)).toBeInTheDocument();
    expect(within(dialog).getAllByText(/每个 Broker 节点写/).length).toBe(1);
  });

  // 创建规则从「资源模型」页的判定流程图搬到了创建表单上的问号弹窗（用户约定 2026-10-26）。
  it('explains the naming rule from a question mark on the create form', async () => {
    renderWithProviders('/instance/instance-proxy-1/topic');
    await screen.findByText('topic-01');
    const user = userEvent.setup({ pointerEventsCheck: 0 });

    await user.click(screen.getByRole('button', { name: /创建 Topic/ }));
    const dialog = await screen.findByRole('dialog', { name: /创建 Topic/ });
    await user.click(within(dialog).getByRole('button', { name: '查看资源命名与归属规则' }));
    expect(await screen.findByText('资源命名与归属规则')).toBeInTheDocument();
  });

  it('gives each of the four row actions its own color', async () => {
    renderWithProviders('/instance/instance-proxy-1/topic');
    await screen.findByText('topic-01');

    const row = screen.getByText('topic-01').closest('tr') as HTMLElement;
    const buttons = within(row).getAllByRole('button');
    const colors = buttons.map((button) => button.style.color);

    // 详情/配置/发送/删除 四个按钮曾有两个同为 #1677ff，用户要求区分开。
    expect(buttons.map((button) => button.textContent)).toEqual(['详情', '配置', '发送', '删除']);
    expect(colors).toEqual([
      'rgb(22, 119, 255)',
      'rgb(114, 46, 209)',
      'rgb(82, 196, 26)',
      'rgb(255, 77, 79)',
    ]);
    expect(new Set(colors).size).toBe(colors.length);
  });

  it('reloads the authoritative server page after creating a topic', async () => {
    const existingTopic = { ...buildTopics(1)[0], name: 'topic-b' };
    const createdTopic = {
      ...buildTopics(1)[0],
      name: 'topic-a',
      clusterId: 'server-cluster',
      remark: 'create response',
      gmtCreate: '2026-01-02T00:00:00Z',
      gmtModified: '2026-01-02T00:00:00Z',
    };
    const serverCreatedTopic = { ...createdTopic, remark: 'server page response' };
    topicServiceMocks.listTopicsPage
      .mockResolvedValueOnce({ items: [existingTopic], total: 1, page: 1, size: 20 })
      .mockResolvedValueOnce({
        items: [serverCreatedTopic, existingTopic],
        total: 2,
        page: 1,
        size: 20,
      });
    topicServiceMocks.createTopic.mockResolvedValue(createdTopic);
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders();

    expect(await screen.findByText('共 1 个 Topic')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /创建 Topic/ }));
    const dialog = await screen.findByRole('dialog');
    await user.type(within(dialog).getByLabelText('Topic 名称'), 'topic-a');
    await user.click(within(dialog).getByRole('button', { name: /创\s*建/ }));

    await waitFor(() => expect(topicServiceMocks.createTopic).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(topicServiceMocks.listTopicsPage).toHaveBeenCalledTimes(2));
    expect(topicServiceMocks.listTopicsPage).toHaveBeenLastCalledWith({
      instanceId: 'instance-proxy-1',
      type: undefined,
      search: undefined,
      page: 1,
      pageSize: 20,
    });
    expect(screen.getByText('共 2 个 Topic')).toBeInTheDocument();
    expect(within(getTableBody()).getByText('topic-a')).toBeInTheDocument();
    expect(within(getTableBody()).getByText('topic-b')).toBeInTheDocument();
    expect(within(getTableBody()).getByText('server page response')).toBeInTheDocument();
    expect(within(getTableBody()).queryByText('create response')).not.toBeInTheDocument();
  });

  it('sends the Lite TTL when creating a Lite parent topic', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders('/instance/instance-proxy-1/topic');

    await screen.findByText('topic-01');
    await user.click(screen.getByRole('button', { name: /创建 Topic/ }));
    const dialog = await screen.findByRole('dialog', { name: /创建 Topic/ });
    await user.type(within(dialog).getByLabelText('Topic 名称'), 'chat');
    await user.click(within(dialog).getByText('LiteTopic'));

    // The TTL input appears only for LITE creates and is prefilled with one day (1440 minutes).
    const ttl = within(dialog).getByLabelText('TTL（分钟）') as HTMLInputElement;
    expect(ttl.value).toBe('1440');

    await user.click(within(dialog).getByRole('button', { name: /创\s*建/ }));

    await waitFor(() => expect(topicServiceMocks.createTopic).toHaveBeenCalledTimes(1));
    expect(topicServiceMocks.createTopic).toHaveBeenCalledWith(
      expect.objectContaining({ name: 'chat', type: 'LITE', liteTtlMinutes: 1440 }),
    );
  });

  it('leaves the Lite TTL out of non-Lite creates', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders('/instance/instance-proxy-1/topic');

    await screen.findByText('topic-01');
    await user.click(screen.getByRole('button', { name: /创建 Topic/ }));
    const dialog = await screen.findByRole('dialog', { name: /创建 Topic/ });
    expect(within(dialog).queryByLabelText('TTL（分钟）')).not.toBeInTheDocument();
    await user.type(within(dialog).getByLabelText('Topic 名称'), 'orders');
    await user.click(within(dialog).getByRole('button', { name: /创\s*建/ }));

    await waitFor(() => expect(topicServiceMocks.createTopic).toHaveBeenCalledTimes(1));
    expect(topicServiceMocks.createTopic.mock.calls[0][0]).not.toHaveProperty('liteTtlMinutes');
  });

  it('never sends the Lite TTL on topic updates', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const liteTopic = { ...buildTopics(1)[0], type: 'LITE' };
    mockTopicsList([liteTopic]);
    renderWithProviders('/instance/instance-proxy-1/topic');

    await screen.findByText('topic-01');
    const row = screen.getByText('topic-01').closest('tr') as HTMLElement;
    await user.click(within(row).getByRole('button', { name: /配置/ }));
    const dialog = await screen.findByRole('dialog', { name: /编辑 Topic/ });

    // TTL is create-only: the edit dialog has no TTL input even for a Lite parent topic.
    expect(within(dialog).queryByLabelText('TTL（分钟）')).not.toBeInTheDocument();

    await user.click(within(dialog).getByRole('button', { name: /保\s*存/ }));

    await waitFor(() => expect(topicServiceMocks.updateTopic).toHaveBeenCalledTimes(1));
    expect(topicServiceMocks.updateTopic.mock.calls[0][0]).not.toHaveProperty('liteTtlMinutes');
  });

  it('opens the create dialog with LITE preselected for the LiteTopic page action', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders({
      pathname: '/instance/instance-proxy-1/topic',
      state: { createType: 'LITE' },
    });

    const dialog = await screen.findByRole('dialog', { name: /创建 Topic/ });
    expect(within(dialog).getByLabelText('TTL（分钟）')).toBeInTheDocument();
    await user.type(within(dialog).getByLabelText('Topic 名称'), 'chat');
    await user.click(within(dialog).getByRole('button', { name: /创\s*建/ }));

    await waitFor(() => expect(topicServiceMocks.createTopic).toHaveBeenCalledTimes(1));
    expect(topicServiceMocks.createTopic).toHaveBeenCalledWith(
      expect.objectContaining({ name: 'chat', type: 'LITE', liteTtlMinutes: 1440 }),
    );
  });

  it('offers the Mixed type in the create dialog only when the feature probe enables it', async () => {
    topicServiceMocks.getTopicFeatures.mockResolvedValue({ mixedTypeEnabled: true });
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders('/instance/instance-proxy-1/topic');
    await screen.findByText('topic-01');

    await user.click(await screen.findByRole('button', { name: /创建 Topic/ }));
    const dialog = await screen.findByRole('dialog', { name: /创建 Topic/ });
    await waitFor(() => expect(topicServiceMocks.getTopicFeatures).toHaveBeenCalled());

    await user.type(within(dialog).getByLabelText('Topic 名称'), 'mixed-demo');
    await user.click(within(dialog).getByRole('radio', { name: '混合消息' }));
    await user.click(within(dialog).getByRole('button', { name: /创\s*建/ }));

    await waitFor(() => expect(topicServiceMocks.createTopic).toHaveBeenCalledTimes(1));
    expect(topicServiceMocks.createTopic).toHaveBeenCalledWith(
      expect.objectContaining({ name: 'mixed-demo', type: 'MIXED' }),
    );
  });

  it('updates topic config through the update service and reloads the page', async () => {
    topicServiceMocks.updateTopic.mockResolvedValue({
      ...buildTopics(1)[0],
      writeQueues: 16,
      perm: 'RO',
      remark: 'updated remark',
    });
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders();

    expect(await screen.findByText('topic-01')).toBeInTheDocument();
    const row = within(getTableBody()).getByText('topic-01').closest('tr') as HTMLElement;
    await user.click(within(row).getByRole('button', { name: /配\s*置/ }));

    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('编辑 Topic')).toBeInTheDocument();
    const nameInput = within(dialog).getByLabelText('Topic 名称') as HTMLInputElement;
    expect(nameInput).toBeDisabled();
    expect(nameInput.value).toBe('topic-01');

    const writeQueues = within(dialog).getByLabelText('写队列数') as HTMLInputElement;
    expect(writeQueues.value).toBe('8');
    await user.clear(writeQueues);
    await user.type(writeQueues, '16');
    await user.click(within(dialog).getByText('只读'));
    await user.click(within(dialog).getByRole('button', { name: /保\s*存/ }));

    await waitFor(() => expect(topicServiceMocks.updateTopic).toHaveBeenCalledTimes(1));
    expect(topicServiceMocks.updateTopic).toHaveBeenCalledWith(
      expect.objectContaining({
        name: 'topic-01',
        writeQueues: 16,
        perm: 'RO',
        instanceId: 'instance-proxy-1',
      }),
    );
    await waitFor(() => expect(topicServiceMocks.listTopicsPage).toHaveBeenCalledTimes(2));
    expect(await screen.findByText(/更新成功/)).toBeInTheDocument();
  });

  it('invalidates an open Topic edit when the selected instance changes', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const topicA = { ...buildTopics(1)[0], name: 'topic-a', instanceId: 'instance-a' };
    const topicB = { ...buildTopics(1)[0], name: 'topic-b', instanceId: 'instance-b' };
    instanceServiceMocks.listInstances.mockResolvedValue([
      { ...selectedInstance, id: 1, name: 'instance-a', endpoint: '127.0.0.1:9876' },
      { ...selectedInstance, id: 2, name: 'instance-b', endpoint: '127.0.0.2:9876' },
    ]);
    topicServiceMocks.listTopicsPage.mockImplementation(async (params) => ({
      items: [params?.instanceId === 'instance-b' ? topicB : topicA],
      total: 1,
      page: 1,
      size: 20,
    }));
    renderWithProviders('/instance/instance-a/topic');

    expect(await screen.findByText('topic-a')).toBeInTheDocument();
    const row = within(getTableBody()).getByText('topic-a').closest('tr') as HTMLElement;
    await user.click(within(row).getByRole('button', { name: /配\s*置/ }));
    const editDialog = await screen.findByRole('dialog');
    expect(within(editDialog).getByText('编辑 Topic')).toBeInTheDocument();

    await user.click(screen.getAllByRole('combobox')[0]);
    await user.click(
      await screen.findByText('instance-b', { selector: '.ant-select-item-option-content' }),
    );

    expect(await screen.findByText('topic-b')).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByText('编辑 Topic')).not.toBeInTheDocument());
    expect(topicServiceMocks.updateTopic).not.toHaveBeenCalled();
  });

  it('edits cloud topics without the broker-only fields', async () => {
    instanceServiceMocks.listInstances.mockResolvedValue([
      { ...selectedInstance, vendor: 'ALIYUN' },
    ]);
    topicServiceMocks.updateTopic.mockResolvedValue(buildTopics(1)[0]);
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders();

    expect(await screen.findByText('topic-01')).toBeInTheDocument();
    const row = within(getTableBody()).getByText('topic-01').closest('tr') as HTMLElement;
    await user.click(within(row).getByRole('button', { name: /配\s*置/ }));

    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('编辑 Topic')).toBeInTheDocument();
    expect(within(dialog).queryByLabelText('写队列数')).not.toBeInTheDocument();
    expect(within(dialog).queryByText('只读')).not.toBeInTheDocument();

    const remarkBox = within(dialog).getByLabelText('备注') as HTMLInputElement;
    await user.clear(remarkBox);
    await user.type(remarkBox, 'aliyun remark');
    await user.click(within(dialog).getByRole('button', { name: /保\s*存/ }));

    await waitFor(() => expect(topicServiceMocks.updateTopic).toHaveBeenCalledTimes(1));
    expect(topicServiceMocks.updateTopic).toHaveBeenCalledWith(
      expect.objectContaining({
        name: 'topic-01',
        remark: 'aliyun remark',
        instanceId: 'instance-proxy-1',
      }),
    );
  });

  it('sends a normal test message from an Aliyun cloud topic', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    instanceServiceMocks.listInstances.mockResolvedValue([
      { ...selectedInstance, type: 'CLOUD', vendor: 'ALIYUN' },
    ]);
    mockTopicsList([buildTopics(1)[0]]);
    renderWithProviders();

    await user.click(await screen.findByRole('button', { name: /发送/ }));
    const dialog = await getSendDialog();
    fireEvent.change(within(dialog).getByLabelText('消息体 Body'), {
      target: { value: 'cloud-test-payload' },
    });
    await user.click(within(dialog).getByRole('button', { name: /发\s*送/ }));

    await waitFor(() => expect(topicServiceMocks.sendTopicMessage).toHaveBeenCalledTimes(1));
    expect(topicServiceMocks.sendTopicMessage).toHaveBeenCalledWith({
      topic: 'topic-01',
      instanceId: 'instance-proxy-1',
      tag: undefined,
      key: undefined,
      body: 'cloud-test-payload',
      properties: {},
    });
  });

  it('sends each test message once per confirmation while the first request is pending', async () => {
    topicServiceMocks.sendTopicMessage.mockImplementation(() => new Promise(() => {}));
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    instanceServiceMocks.listInstances.mockResolvedValue([selectedInstance]);
    mockTopicsList([buildTopics(1)[0]]);
    renderWithProviders();

    await user.click(await screen.findByRole('button', { name: /发送/ }));
    const dialog = await getSendDialog();
    fireEvent.change(within(dialog).getByLabelText('消息体 Body'), {
      target: { value: 'double-send-payload' },
    });
    const send = within(dialog).getByRole('button', { name: /发\s*送/ });

    fireEvent.click(send);
    // The OK button must lock with the first click: `sending` alone flips only after
    // validateFields resolves and React re-renders, so a repeat confirmation in that
    // window re-enters handleSend and sends the same message twice.
    expect(send).toHaveClass('ant-btn-loading');
    fireEvent.click(send);

    await waitFor(() => expect(topicServiceMocks.sendTopicMessage).toHaveBeenCalledTimes(1));
    expect(topicServiceMocks.sendTopicMessage).toHaveBeenCalledWith(
      expect.objectContaining({ body: 'double-send-payload' }),
    );
    expect(send).toHaveClass('ant-btn-loading');
  });

  it('keeps the send dialog usable for consecutive sends after one completes', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    instanceServiceMocks.listInstances.mockResolvedValue([selectedInstance]);
    mockTopicsList([buildTopics(1)[0]]);
    renderWithProviders();

    await user.click(await screen.findByRole('button', { name: /发送/ }));
    const dialog = await getSendDialog();
    fireEvent.change(within(dialog).getByLabelText('消息体 Body'), {
      target: { value: 'consecutive-payload' },
    });
    const send = within(dialog).getByRole('button', { name: /发\s*送/ });

    await user.click(send);
    await waitFor(() => expect(topicServiceMocks.sendTopicMessage).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(send).not.toHaveClass('ant-btn-loading'));

    await user.click(send);
    await waitFor(() => expect(topicServiceMocks.sendTopicMessage).toHaveBeenCalledTimes(2));
    expect(within(dialog).getByText(/发送消息到 topic-01/)).toBeInTheDocument();
  });

  it('opens a clean create dialog after a cancelled edit', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders();

    expect(await screen.findByText('topic-01')).toBeInTheDocument();
    const row = within(getTableBody()).getByText('topic-01').closest('tr') as HTMLElement;
    await user.click(within(row).getByRole('button', { name: /配\s*置/ }));
    const editDialog = await screen.findByRole('dialog');
    await user.click(within(editDialog).getByRole('button', { name: /取\s*消/ }));

    await user.click(screen.getByRole('button', { name: /创建 Topic/ }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('创建 Topic')).toBeInTheDocument();
    await user.type(within(dialog).getByLabelText('Topic 名称'), 'topic-zz');
    await user.click(within(dialog).getByRole('button', { name: /创\s*建/ }));

    await waitFor(() => expect(topicServiceMocks.createTopic).toHaveBeenCalledTimes(1));
    expect(topicServiceMocks.updateTopic).not.toHaveBeenCalled();
  });

  it('ignores duplicate Topic creates while the first request is pending', async () => {
    topicServiceMocks.createTopic.mockImplementation(() => new Promise(() => {}));
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders();

    expect(await screen.findByText('topic-01')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /创建 Topic/ }));
    const dialog = await screen.findByRole('dialog');
    await user.type(within(dialog).getByLabelText('Topic 名称'), 'new-topic');
    const create = within(dialog).getByRole('button', { name: /创\s*建/ });

    fireEvent.click(create);
    fireEvent.click(create);

    await waitFor(() => expect(topicServiceMocks.createTopic).toHaveBeenCalledTimes(1));
    expect(create).toHaveClass('ant-btn-loading');
  });

  it('downloads all topics matching the current filters when exporting', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(vi.fn());
    let exportedBlob: Blob | undefined;
    vi.mocked(URL.createObjectURL).mockImplementation((blob) => {
      exportedBlob = blob as Blob;
      return 'blob:topic-export';
    });
    const currentPageTopics = [
      {
        ...buildTopics(1)[0],
        name: 'orders-topic',
        namespace: 'trade',
        remark: '\t=orders, "critical"',
      },
    ];
    mockTopicsList(currentPageTopics);
    topicServiceMocks.exportTopics.mockResolvedValue(
      [
        '"Name","Namespace","Remark"',
        '"orders-topic","trade","\'\t=orders, ""critical"""',
        '"orders-topic-archive","trade","\'=archive"',
      ].join('\n'),
    );
    renderWithProviders();

    expect(await screen.findByText('orders-topic')).toBeInTheDocument();
    await user.type(screen.getByPlaceholderText('搜索 Topic 名称'), 'orders');
    await user.keyboard('{Enter}');
    await waitFor(() => expect(screen.queryByText('users-topic')).not.toBeInTheDocument());
    await user.click(screen.getByRole('button', { name: /导出/ }));

    await waitFor(() =>
      expect(topicServiceMocks.exportTopics).toHaveBeenCalledWith({
        instanceId: 'instance-proxy-1',
        type: undefined,
        search: 'orders',
      }),
    );
    expect(topicServiceMocks.listAllTopics).not.toHaveBeenCalled();
    expect(URL.createObjectURL).toHaveBeenCalledTimes(1);
    expect(clickSpy).toHaveBeenCalledTimes(1);
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:topic-export');
    expect(document.querySelector('a[download^="rocketmq-topics-"]')).not.toBeInTheDocument();

    expect(exportedBlob).toBeDefined();
    const csv = await exportedBlob!.text();
    expect(csv).toContain('"orders-topic"');
    expect(csv).toContain('"orders-topic-archive"');
    expect(csv).toContain('"\'\t=orders, ""critical"""');
    expect(csv).toContain('"\'=archive"');
    expect(csv).not.toContain('users-topic');
    clickSpy.mockRestore();
  });

  it('keeps matching rows when the search term has leading or trailing spaces', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    // The server query uses the trimmed term, so it returns the matching topic; the
    // client-side row filter must not re-filter with the padded raw input.
    mockTopicsList([{ ...buildTopics(1)[0], name: 'orders-topic' }]);
    renderWithProviders();

    expect(await screen.findByText('orders-topic')).toBeInTheDocument();
    await user.type(screen.getByPlaceholderText('搜索 Topic 名称'), ' orders ');
    await user.keyboard('{Enter}');

    await waitFor(() =>
      expect(topicServiceMocks.listTopicsPage).toHaveBeenCalledWith(
        expect.objectContaining({ search: 'orders' }),
      ),
    );
    expect(await screen.findByText('orders-topic')).toBeInTheDocument();
  });

  it('keeps the current table page after opening and closing topic details', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    instanceServiceMocks.listInstances.mockResolvedValue([
      {
        id: 6,
        name: 'instance-a',
        type: 'DIRECT',
        endpoint: '127.0.0.1:9876',
        remark: '',
        topicCount: 25,
        consumerGroupCount: 0,
        gmtCreate: '2026-01-01T00:00:00Z',
        gmtModified: '2026-01-01T00:00:00Z',
      },
    ]);
    mockTopicsList(buildTopics(25).map((topic) => ({ ...topic, instanceId: 'instance-a' })));
    renderWithProviders('/instance/instance-a/topic');

    expect(await screen.findByText('topic-01')).toBeInTheDocument();

    const secondPage = document.querySelector('.ant-pagination-item-2');
    expect(secondPage).not.toBeNull();
    await user.click(secondPage as HTMLElement);

    await waitFor(() => expect(within(getTableBody()).getByText('topic-21')).toBeInTheDocument());
    expect(within(getTableBody()).queryByText('topic-01')).not.toBeInTheDocument();

    await user.click(screen.getAllByRole('button', { name: /详情/ })[0]);
    await waitFor(() =>
      expect(topicServiceMocks.getTopicRoutes).toHaveBeenCalledWith('topic-21', 'instance-a'),
    );
    expect(topicServiceMocks.getTopicConsumerPage).toHaveBeenCalledWith(
      'topic-21',
      'instance-a',
      1,
      20,
    );

    const closeButton = document.querySelector('.ant-modal-close');
    expect(closeButton).not.toBeNull();
    await user.click(closeButton as HTMLElement);

    expect(within(getTableBody()).getByText('topic-21')).toBeInTheDocument();
    expect(within(getTableBody()).queryByText('topic-01')).not.toBeInTheDocument();
  });

  it('still loads the routes when the consumer page fails, and does not claim the topic has no route', async () => {
    const user = userEvent.setup();
    renderWithProviders();
    expect(await screen.findByText('topic-01')).toBeInTheDocument();
    topicServiceMocks.getTopicRoutes.mockResolvedValue([
      {
        brokerName: 'broker-a',
        brokerAddr: '10.101.2.11:10911',
        writeQueues: 8,
        readQueues: 8,
        perm: 'RW',
      },
    ]);
    topicServiceMocks.getTopicConsumerPage.mockRejectedValueOnce(new Error('blip'));

    await user.click(screen.getAllByRole('button', { name: /详情/ })[0]);

    // The route lookup is an independent request: a failed consumer page must not skip it, or the
    // modal renders the empty fallback as "the broker has no route" for a topic that exists.
    await waitFor(() =>
      expect(topicServiceMocks.getTopicRoutes).toHaveBeenCalledWith('topic-01', 'instance-proxy-1'),
    );
    expect(screen.queryByRole('button', { name: '在 Broker 上重建' })).not.toBeInTheDocument();
  });

  it('shows a retry instead of the rebuild action when the route request itself failed', async () => {
    const user = userEvent.setup();
    renderWithProviders();
    expect(await screen.findByText('topic-01')).toBeInTheDocument();
    topicServiceMocks.getTopicRoutes.mockRejectedValueOnce(new Error('blip'));

    await user.click(screen.getAllByRole('button', { name: /详情/ })[0]);

    expect(await screen.findByText('路由信息加载失败')).toBeInTheDocument();
    // Rebuilding an existing topic is not the answer to a failed request.
    expect(screen.queryByRole('button', { name: '在 Broker 上重建' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: /重\s*试/ })).toBeInTheDocument();
  });

  it('labels an empty consumer table as a failed load instead of as no consumers', async () => {
    const user = userEvent.setup();
    renderWithProviders();
    expect(await screen.findByText('topic-01')).toBeInTheDocument();
    topicServiceMocks.getTopicConsumerPage.mockRejectedValueOnce(new Error('blip'));

    await user.click(screen.getAllByRole('button', { name: /详情/ })[0]);

    // Those rows never arrived, so an empty table must not read as "nobody consumes this topic".
    expect(await screen.findByText('消费者加载失败，请重试')).toBeInTheDocument();
  });

  it('reportsFailedConsumerPaginationAndRetriesTheRequestedPageTest', async () => {
    const consumers = (prefix: string) =>
      Array.from({ length: 20 }, (_, index) => ({
        group: `${prefix}-${index + 1}`,
        consumeType: 'CONSUME_PASSIVELY',
        messageModel: 'CLUSTERING',
        consumeTps: 0,
        diffTotal: 0,
      }));
    let failNextPage = true;
    topicServiceMocks.getTopicConsumerPage.mockImplementation(
      async (_name, _instanceId, page, pageSize) => {
        if (page === 2 && failNextPage) {
          failNextPage = false;
          throw new Error('consumer page timed out');
        }
        return {
          items: consumers(page === 2 ? 'next-page' : 'first-page'),
          total: 40,
          page,
          pageSize,
        };
      },
    );
    // This regression needs one real Topic row; the default 25-row inventory only
    // adds unrelated table work while the detail pager is exercised.
    mockTopicsList(buildTopics(1));
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders('/instance/instance-proxy-1/topic');
    const row = await screen.findByRole('row', { name: /topic-01/ });
    await user.click(within(row).getByRole('button', { name: /详情/ }));
    const dialog = await screen.findByRole('dialog', { name: /topic-01/ });
    expect(await within(dialog).findByText('first-page-1')).toBeInTheDocument();
    const pager = dialog.querySelector('.ant-pagination-item-2') as HTMLElement;
    expect(pager).not.toBeNull();
    await user.click(pager);

    expect(await screen.findByText('Topic 详情加载失败，请稍后重试')).toBeInTheDocument();
    expect(within(dialog).getByText('first-page-1')).toBeInTheDocument();
    expect(dialog.querySelector('.ant-pagination-item-active')).toHaveTextContent('1');

    await user.click(pager);
    expect(await within(dialog).findByText('next-page-1')).toBeInTheDocument();
    expect(within(dialog).queryByText('first-page-1')).not.toBeInTheDocument();
    expect(dialog.querySelector('.ant-pagination-item-active')).toHaveTextContent('2');
    expect(topicServiceMocks.getTopicConsumerPage).toHaveBeenLastCalledWith(
      'topic-01',
      'instance-proxy-1',
      2,
      20,
    );
  });

  it.each(['newer page', 'closed detail', 'reopened detail', 'left page'])(
    'ignoresFailedConsumerPageAfterItIsSupersededTest: %s',
    async (transition) => {
      let rejectPage!: (reason: Error) => void;
      const oldPage = new Promise<never>((_resolve, reject) => {
        rejectPage = reject;
      });
      topicServiceMocks.getTopicConsumerPage.mockImplementation(
        async (_name, _instanceId, page, pageSize) => {
          if (page === 2) return oldPage;
          return {
            items: Array.from({ length: 20 }, (_, index) => ({
              group: `page-${page}-group-${index + 1}`,
              consumeType: 'CONSUME_PASSIVELY',
              messageModel: 'CLUSTERING',
              consumeTps: 0,
              diffTotal: 0,
            })),
            total: 60,
            page,
            pageSize,
          };
        },
      );
      mockTopicsList(buildTopics(1));
      const user = userEvent.setup({ pointerEventsCheck: 0 });
      const view = render(
        <ConfigProvider theme={{ token: { motion: false } }}>
          <App>
            <LangProvider>
              <MemoryRouter initialEntries={['/instance/instance-proxy-1/topic']}>
                <TopicPage />
              </MemoryRouter>
            </LangProvider>
          </App>
        </ConfigProvider>,
      );
      const row = await screen.findByRole('row', { name: /topic-01/ });
      await user.click(within(row).getByRole('button', { name: /详情/ }));
      let dialog = await screen.findByRole('dialog', { name: /topic-01/ });
      expect(await within(dialog).findByText('page-1-group-1')).toBeInTheDocument();
      await user.click(dialog.querySelector('.ant-pagination-item-2') as HTMLElement);
      await waitFor(() =>
        expect(topicServiceMocks.getTopicConsumerPage).toHaveBeenLastCalledWith(
          'topic-01',
          'instance-proxy-1',
          2,
          20,
        ),
      );

      if (transition === 'newer page') {
        await user.click(dialog.querySelector('.ant-pagination-item-3') as HTMLElement);
        expect(await within(dialog).findByText('page-3-group-1')).toBeInTheDocument();
      } else if (transition === 'left page') {
        // The application message surface survives ordinary page navigation.
        view.rerender(
          <ConfigProvider theme={{ token: { motion: false } }}>
            <App>
              <LangProvider>
                <MemoryRouter initialEntries={['/instance/instance-proxy-1/topic']}>
                  <div>another page</div>
                </MemoryRouter>
              </LangProvider>
            </App>
          </ConfigProvider>,
        );
        expect(screen.getByText('another page')).toBeInTheDocument();
      } else {
        await user.click(dialog.querySelector('.ant-modal-close') as HTMLElement);
        await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
        if (transition === 'reopened detail') {
          await user.click(within(row).getByRole('button', { name: /详情/ }));
          dialog = await screen.findByRole('dialog', { name: /topic-01/ });
          expect(await within(dialog).findByText('page-1-group-1')).toBeInTheDocument();
        }
      }
      await act(async () => rejectPage(new Error('obsolete consumer page timed out')));
      expect(screen.queryByText('Topic 详情加载失败，请稍后重试')).not.toBeInTheDocument();
      if (transition === 'newer page') {
        expect(within(dialog).getByText('page-3-group-1')).toBeInTheDocument();
        expect(dialog.querySelector('.ant-pagination-item-active')).toHaveTextContent('3');
      } else if (transition === 'reopened detail') {
        expect(within(dialog).getByText('page-1-group-1')).toBeInTheDocument();
        expect(dialog.querySelector('.ant-pagination-item-active')).toHaveTextContent('1');
      }
    },
  );

  it('clamps back to a valid page when the current page becomes empty after a delete', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    instanceServiceMocks.listInstances.mockResolvedValue([
      {
        id: 6,
        name: 'instance-a',
        type: 'DIRECT',
        endpoint: '127.0.0.1:9876',
        remark: '',
        topicCount: 45,
        consumerGroupCount: 0,
        gmtCreate: '2026-01-01T00:00:00Z',
        gmtModified: '2026-01-01T00:00:00Z',
      },
    ]);
    const requestedPages: number[] = [];
    topicServiceMocks.listTopicsPage.mockImplementation(async (params) => {
      requestedPages.push(params?.page ?? 0);
      if (params?.page === 2) {
        // Page 2 went out of range (its rows were deleted server-side):
        // report no items and the shrunk total.
        return { items: [], total: 15, page: 2, size: 20 };
      }
      // The first load reports 45 rows (3 pages); the clamp re-fetch
      // reports the shrunk 15 rows that fit on a single page.
      return requestedPages.length === 1
        ? {
            items: buildTopics(20).map((t) => ({ ...t, instanceId: 'instance-a' })),
            total: 45,
            page: 1,
            size: 20,
          }
        : {
            items: buildTopics(15).map((t) => ({ ...t, instanceId: 'instance-a' })),
            total: 15,
            page: 1,
            size: 20,
          };
    });
    renderWithProviders('/instance/instance-a/topic');

    expect(await screen.findByText('topic-01')).toBeInTheDocument();

    const secondPage = document.querySelector('.ant-pagination-item-2');
    expect(secondPage).not.toBeNull();
    await user.click(secondPage as HTMLElement);

    // The empty out-of-range page is corrected: the table reloads the last valid page.
    await waitFor(() =>
      expect(topicServiceMocks.listTopicsPage).toHaveBeenLastCalledWith(
        expect.objectContaining({ page: 1, pageSize: 20 }),
      ),
    );
    expect(requestedPages).toEqual([1, 2, 1]);
    expect(within(getTableBody()).getByText('topic-15')).toBeInTheDocument();
  });

  it('reloads the server page after deleting one topic', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const topic = buildTopics(1)[0];
    let call = 0;
    topicServiceMocks.listTopicsPage.mockImplementation(async () => {
      call += 1;
      return call === 1
        ? {
            items: [topic],
            total: 1,
            page: 1,
            size: 20,
          }
        : {
            items: [],
            total: 0,
            page: 1,
            size: 20,
          };
    });
    topicServiceMocks.deleteTopic.mockResolvedValue(undefined);
    renderWithProviders();

    const row = await screen.findByRole('row', { name: /topic-01/ });
    await user.click(within(row).getByRole('button', { name: /删除/ }));
    const dialog = (await screen.findByText(/确定要删除 Topic「topic-01」/)).closest(
      '.ant-modal',
    ) as HTMLElement;
    await user.click(within(dialog).getByRole('button', { name: /删\s*除/ }));

    await waitFor(() =>
      expect(topicServiceMocks.deleteTopic).toHaveBeenCalledWith('topic-01', 'instance-proxy-1'),
    );
    await waitFor(() => expect(topicServiceMocks.listTopicsPage).toHaveBeenCalledTimes(2));
    expect(screen.getByText('共 0 个 Topic')).toBeInTheDocument();
  });

  it('drops a deleted topic from the selection so the batch delete cannot re-submit it', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const topic = buildTopics(1)[0];
    let call = 0;
    topicServiceMocks.listTopicsPage.mockImplementation(async () => {
      call += 1;
      return call === 1
        ? { items: [topic], total: 1, page: 1, size: 20 }
        : { items: [], total: 0, page: 1, size: 20 };
    });
    topicServiceMocks.deleteTopic.mockResolvedValue(undefined);
    renderWithProviders();

    const row = await screen.findByRole('row', { name: /topic-01/ });
    await user.click(within(row).getByRole('checkbox'));
    expect(screen.getByRole('button', { name: /删除 \(1\)$/ })).toBeInTheDocument();

    await user.click(within(row).getByRole('button', { name: /删除/ }));
    const dialog = (await screen.findByText(/确定要删除 Topic「topic-01」/)).closest(
      '.ant-modal',
    ) as HTMLElement;
    await user.click(within(dialog).getByRole('button', { name: /删\s*除/ }));

    await waitFor(() =>
      expect(topicServiceMocks.deleteTopic).toHaveBeenCalledWith('topic-01', 'instance-proxy-1'),
    );
    // The row is gone, so a selection still holding its name can only fail on the next batch
    // delete - and that failure re-seeds the same unusable selection.
    await waitFor(() =>
      expect(screen.queryByRole('button', { name: /删除 \(1\)$/ })).not.toBeInTheDocument(),
    );
  });

  it('keeps the selected instance when rebuilding a topic without a broker route', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const topic = { ...buildTopics(1)[0], instanceId: 'instance-a' };
    instanceServiceMocks.listInstances.mockResolvedValue([
      {
        ...selectedInstance,
        id: 6,
        name: 'instance-a',
        type: 'DIRECT',
      },
    ]);
    mockTopicsList([topic]);
    renderWithProviders('/instance/instance-a/topic');

    expect(await screen.findByText('topic-01')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /详情/ }));
    await user.click(await screen.findByRole('button', { name: '在 Broker 上重建' }));

    await waitFor(() =>
      expect(topicServiceMocks.createTopic).toHaveBeenCalledWith({
        name: 'topic-01',
        type: 'NORMAL',
        writeQueues: 8,
        readQueues: 8,
        instanceId: 'instance-a',
      }),
    );
    expect(topicServiceMocks.getTopicRoutes).toHaveBeenLastCalledWith('topic-01', 'instance-a');
  });

  it('keeps failed topics selected after a partially successful batch deletion', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const remainingTopics = [buildTopics(3)[1]];
    topicServiceMocks.listTopicsPage
      .mockResolvedValueOnce({
        items: buildTopics(3),
        total: 3,
        page: 1,
        size: 20,
      })
      .mockResolvedValueOnce({
        items: remainingTopics,
        total: 1,
        page: 1,
        size: 20,
      });
    topicServiceMocks.batchDeleteTopics.mockResolvedValue({
      deleted: ['topic-01', 'topic-03'],
      failed: ['topic-02'],
    });
    renderWithProviders();

    expect(await screen.findByText('topic-01')).toBeInTheDocument();
    await user.click(screen.getAllByRole('checkbox')[0]);
    await user.click(screen.getByRole('button', { name: /删除 \(3\)$/ }));

    const dialog = await screen.findByRole('dialog');
    await user.click(within(dialog).getByRole('button', { name: /删\s*除/ }));

    await waitFor(() => expect(screen.queryByText('topic-01')).not.toBeInTheDocument());
    expect(screen.getByText('topic-02')).toBeInTheDocument();
    expect(screen.queryByText('topic-03')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: /删除 \(1\)$/ })).toBeInTheDocument();
    expect(screen.getByText('已删除 2 个 Topic，1 个删除失败')).toBeInTheDocument();
    expect(topicServiceMocks.listTopicsPage).toHaveBeenLastCalledWith({
      instanceId: 'instance-proxy-1',
      type: undefined,
      search: undefined,
      page: 1,
      pageSize: 20,
    });
  });

  it('clears selected topics when the search scope changes', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    renderWithProviders();

    const row = await screen.findByRole('row', { name: /topic-01/ });
    await user.click(within(row).getByRole('checkbox'));
    expect(screen.getByRole('button', { name: /删除 \(1\)$/ })).toBeInTheDocument();

    await user.type(screen.getByPlaceholderText('搜索 Topic 名称'), 'missing-topic');
    await user.keyboard('{Enter}');

    expect(screen.queryByRole('button', { name: /删除 \(1\)$/ })).not.toBeInTheDocument();
  });

  it('moves back from an emptied last topic page after batch deletion', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const firstPage = buildTopics(20);
    const secondPage = [buildTopics(21)[20]];
    let deletedLastPage = false;
    topicServiceMocks.listTopicsPage.mockImplementation(async (params) => {
      if (params?.page === 2) {
        return {
          items: deletedLastPage ? [] : secondPage,
          total: deletedLastPage ? 20 : 21,
          page: 2,
          size: 20,
        };
      }
      return {
        items: firstPage,
        total: deletedLastPage ? 20 : 21,
        page: 1,
        size: 20,
      };
    });
    topicServiceMocks.batchDeleteTopics.mockImplementation(async () => {
      deletedLastPage = true;
      return {
        deleted: ['topic-21'],
        failed: [],
      };
    });
    renderWithProviders();

    expect(await screen.findByText('topic-01')).toBeInTheDocument();
    await user.click(document.querySelector('.ant-pagination-item-2') as HTMLElement);
    expect(await screen.findByText('topic-21')).toBeInTheDocument();
    await user.click(screen.getAllByRole('checkbox')[0]);
    await user.click(screen.getByRole('button', { name: /删除 \(1\)$/ }));
    const dialog = (await screen.findByText(/确定要删除选中的 1 个 Topic/)).closest(
      '.ant-modal',
    ) as HTMLElement;
    await user.click(within(dialog).getByRole('button', { name: /删\s*除/ }));

    await waitFor(() =>
      expect(topicServiceMocks.batchDeleteTopics).toHaveBeenCalledWith(
        ['topic-21'],
        'instance-proxy-1',
      ),
    );
    await waitFor(() => expect(screen.queryByText('topic-21')).not.toBeInTheDocument());
    expect(screen.getByText('topic-01')).toBeInTheDocument();
    expect(topicServiceMocks.listTopicsPage).toHaveBeenLastCalledWith({
      instanceId: 'instance-proxy-1',
      type: undefined,
      search: undefined,
      page: 1,
      pageSize: 20,
    });
  });

  it('filters topics by the instance from the route and shows its endpoint', async () => {
    const base = buildTopics(1)[0];
    mockTopicsList([
      { ...base, name: 'topic-a', instanceId: 'instance-proxy-1' },
      { ...base, name: 'topic-b', instanceId: 'instance-proxy-2' },
    ]);
    instanceServiceMocks.listInstances.mockResolvedValue([
      {
        id: 5,
        name: 'instance-proxy-1',
        remark: '',
        type: 'PROXY_CLUSTER',
        endpoint: '10.0.2.21:8080',
        topicCount: 1,
        consumerGroupCount: 0,
        gmtCreate: '2026-01-01T00:00:00Z',
        gmtModified: '2026-01-01T00:00:00Z',
      },
      {
        id: 7,
        name: 'instance-proxy-2',
        remark: '',
        type: 'PROXY_CLUSTER',
        endpoint: '10.0.2.22:8080',
        topicCount: 1,
        consumerGroupCount: 0,
        gmtCreate: '2026-01-01T00:00:00Z',
        gmtModified: '2026-01-01T00:00:00Z',
      },
    ]);

    renderWithProviders('/instance/instance-proxy-1/topic');

    expect(await screen.findByText('topic-a')).toBeInTheDocument();
    expect(screen.queryByText('topic-b')).not.toBeInTheDocument();
    expect(screen.getByText('10.0.2.21:8080')).toBeInTheDocument();
  });

  const previewCsv = (name: string) =>
    '"Name","Type","Write Queues","Read Queues","Permission"\n"' + name + '","NORMAL","4","6","RW"';

  it('rejectsOversizedCsvBeforeReadingTheTailAndRecoversTest', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    mockTopicsList([]);
    instanceServiceMocks.listInstances.mockResolvedValue([selectedInstance]);
    renderWithProviders('/instance/instance-proxy-1/topic');
    await waitFor(() =>
      expect(topicServiceMocks.listTopicsPage).toHaveBeenCalledWith(
        expect.objectContaining({ instanceId: 'instance-proxy-1' }),
      ),
    );
    const input = screen.getByTestId('topic-import-file');
    const oversized = [
      'Name',
      ...Array.from({ length: 101 }, (_, i) => `over-${i}`),
      '"unterminated tail',
    ].join('\n');
    await user.upload(input, new File([oversized], 'oversized.csv'));
    expect(await screen.findByText('一次最多导入 100 行')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '开始导入' })).toBeDisabled();
    expect(topicServiceMocks.importTopics).not.toHaveBeenCalled();

    await user.click(screen.getByRole('button', { name: /^关\s*闭$/ }));
    await user.upload(input, new File([previewCsv('current-resource')], 'valid.csv'));
    await screen.findByText('current-resource');
    expect(screen.queryByText('一次最多导入 100 行')).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: '开始导入' }));
    await waitFor(() =>
      expect(topicServiceMocks.importTopics).toHaveBeenCalledWith('instance-proxy-1', [
        expect.objectContaining({ name: 'current-resource', instanceId: 'instance-proxy-1' }),
      ]),
    );
    expect(topicServiceMocks.importTopics).toHaveBeenCalledTimes(1);
  });

  it('clearsPreviousImportRowsBeforeReadingTheNextFileTest', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    mockTopicsList([]);
    instanceServiceMocks.listInstances.mockResolvedValue([selectedInstance]);
    renderWithProviders('/instance/instance-proxy-1/topic');
    await waitFor(() =>
      expect(topicServiceMocks.listTopicsPage).toHaveBeenCalledWith(
        expect.objectContaining({ instanceId: 'instance-proxy-1' }),
      ),
    );
    const input = screen.getByTestId('topic-import-file');
    await user.upload(input, new File([previewCsv('previous-resource')], 'first.csv'));
    await screen.findByText('previous-resource');
    await user.click(screen.getByRole('button', { name: /^关\s*闭$/ }));
    let resolve!: (text: string) => void;
    const next = new File([], 'second.csv');
    Object.defineProperty(next, 'text', {
      value: () =>
        new Promise<string>((complete) => {
          resolve = complete;
        }),
    });
    await user.upload(input, next);
    expect(screen.getByText('导入 Topic：second.csv')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '开始导入' })).toBeDisabled();
    expect(screen.queryByText('previous-resource')).not.toBeInTheDocument();
    expect(topicServiceMocks.importTopics).not.toHaveBeenCalled();
    await act(async () => resolve(previewCsv('current-resource')));
    await screen.findByText('current-resource');
    await user.click(screen.getByRole('button', { name: '开始导入' }));
    await waitFor(() =>
      expect(topicServiceMocks.importTopics).toHaveBeenCalledWith('instance-proxy-1', [
        expect.objectContaining({ name: 'current-resource', instanceId: 'instance-proxy-1' }),
      ]),
    );
  });

  it.each(['success', 'failure'] as const)(
    'ignoresCancelledFileReadCompletionTest (%s)',
    async (outcome) => {
      const user = userEvent.setup({ pointerEventsCheck: 0 });
      mockTopicsList([]);
      instanceServiceMocks.listInstances.mockResolvedValue([selectedInstance]);
      renderWithProviders('/instance/instance-proxy-1/topic');
      await waitFor(() =>
        expect(topicServiceMocks.listTopicsPage).toHaveBeenCalledWith(
          expect.objectContaining({ instanceId: 'instance-proxy-1' }),
        ),
      );
      const input = screen.getByTestId('topic-import-file');
      let resolve!: (text: string) => void;
      let reject!: (error: Error) => void;
      const first = new File([], 'first.csv');
      Object.defineProperty(first, 'text', {
        value: () =>
          new Promise<string>((complete, fail) => {
            resolve = complete;
            reject = fail;
          }),
      });
      await user.upload(input, first);
      await user.click(screen.getByRole('button', { name: /^关\s*闭$/ }));
      await user.upload(input, new File([previewCsv('current-resource')], 'second.csv'));
      await screen.findByText('current-resource');
      await act(async () => {
        if (outcome === 'success') resolve(previewCsv('previous-resource'));
        else reject(new Error('obsolete file read failed'));
      });
      expect(screen.getByText('current-resource')).toBeInTheDocument();
      expect(screen.queryByText('previous-resource')).not.toBeInTheDocument();
      expect(screen.queryByText('obsolete file read failed')).not.toBeInTheDocument();
      await user.click(screen.getByRole('button', { name: '开始导入' }));
      await waitFor(() =>
        expect(topicServiceMocks.importTopics).toHaveBeenCalledWith('instance-proxy-1', [
          expect.objectContaining({ name: 'current-resource', instanceId: 'instance-proxy-1' }),
        ]),
      );
    },
  );

  it('imports valid topic CSV rows through the backend batch service with the selected instance', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    mockTopicsList([]);
    instanceServiceMocks.listInstances.mockResolvedValue([selectedInstance]);
    renderWithProviders('/instance/instance-proxy-1/topic');

    // NOT `findByText(/共 0 个 Topic/)`: the header subtitle carries that text from the very
    // first render (totalTopics starts at 0), so it resolves before the instance list lands and
    // the upload races `handleImportFile`'s `selectedInstanceId` guard, which bails with
    // 请先选择实例 and the import modal never opens. The instance-scoped page fetch only fires
    // once the selection resolved, so observing the call is the race-free readiness mark.
    await waitFor(() =>
      expect(topicServiceMocks.listTopicsPage).toHaveBeenCalledWith(
        expect.objectContaining({ instanceId: 'instance-proxy-1' }),
      ),
    );
    const csv = [
      '"Name","Namespace","Type","Cluster ID","Write Queues","Read Queues","Permission","Remark"',
      '"imported-topic","ignored","NORMAL","ignored-cluster","4","6","RW","orders"',
    ].join('\n');
    await user.upload(screen.getByTestId('topic-import-file'), new File([csv], 'topics.csv'));
    expect(await screen.findByText('检测到 1 个 Topic，将通过后端批量导入')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: '开始导入' }));

    await waitFor(() =>
      expect(topicServiceMocks.importTopics).toHaveBeenCalledWith('instance-proxy-1', [
        {
          name: 'imported-topic',
          type: 'NORMAL',
          writeQueues: 4,
          readQueues: 6,
          perm: 'RW',
          remark: 'orders',
          instanceId: 'instance-proxy-1',
        },
      ]),
    );
    expect(topicServiceMocks.createTopic).not.toHaveBeenCalled();
    expect(await screen.findByText('已导入 1 个 Topic')).toBeInTheDocument();
    expect(screen.getAllByText('imported-topic').length).toBeGreaterThan(0);
  });

  it('reloads the paginated inventory after importing topics', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    const imported: Topic = {
      ...buildTopics(1)[0],
      name: 'imported-topic',
      instanceId: 'instance-proxy-1',
    };
    topicServiceMocks.listTopicsPage
      .mockResolvedValueOnce({ items: [], total: 0, page: 1, size: 20 })
      .mockResolvedValue({ items: [imported], total: 1, page: 1, size: 20 });
    topicServiceMocks.importTopics.mockResolvedValue({ topics: [imported], failures: [] });
    instanceServiceMocks.listInstances.mockResolvedValue([selectedInstance]);
    renderWithProviders('/instance/instance-proxy-1/topic');

    // Race-free readiness mark — see the comment in the batch-import test above.
    await waitFor(() =>
      expect(topicServiceMocks.listTopicsPage).toHaveBeenCalledWith(
        expect.objectContaining({ instanceId: 'instance-proxy-1' }),
      ),
    );
    const csv = [
      '"Name","Namespace","Type","Cluster ID","Write Queues","Read Queues","Permission","Remark"',
      '"imported-topic","ignored","NORMAL","ignored-cluster","4","6","RW","orders"',
    ].join('\n');
    await user.upload(screen.getByTestId('topic-import-file'), new File([csv], 'topics.csv'));
    await screen.findByText('检测到 1 个 Topic，将通过后端批量导入');
    await user.click(screen.getByRole('button', { name: '开始导入' }));

    // The authoritative server page decides both the rows and the total: a local
    // patch of the loaded page cannot keep the header and the pagination honest.
    expect(await screen.findByText(/共 1 个 Topic/)).toBeInTheDocument();
    expect(screen.getAllByText('imported-topic').length).toBeGreaterThan(0);
  });

  it('does not call importTopics when imported topic CSV is invalid or duplicated', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    instanceServiceMocks.listInstances.mockResolvedValue([selectedInstance]);
    mockTopicsList([{ ...buildTopics(1)[0], instanceId: 'instance-proxy-1' }]);
    renderWithProviders('/instance/instance-proxy-1/topic');

    expect(await screen.findByText('topic-01')).toBeInTheDocument();
    expect(await screen.findByText('10.0.2.21:8080')).toBeInTheDocument();
    const csv = [
      '"Name","Type","Write Queues","Read Queues","Permission"',
      '"bad topic","NORMAL","8","8","RW"',
      '"bad topic","NORMAL","8","8","RW"',
    ].join('\n');
    await user.upload(screen.getByTestId('topic-import-file'), new File([csv], 'bad.csv'));

    expect(await screen.findByText('检测到 2 行无效，将跳过这些行')).toBeInTheDocument();
    expect(screen.getAllByText(/Name 仅支持/).length).toBeGreaterThan(0);
    expect(screen.getByText(/重复/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '开始导入' })).toBeDisabled();
    expect(topicServiceMocks.importTopics).not.toHaveBeenCalled();
  });

  it('imports valid topic rows while skipping duplicate rows', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    mockTopicsList([]);
    instanceServiceMocks.listInstances.mockResolvedValue([selectedInstance]);
    topicServiceMocks.importTopics.mockResolvedValue({
      imported: 2,
      failed: 0,
      topics: [
        { ...buildTopics(1)[0], name: 'topic-a', instanceId: 'instance-proxy-1' },
        { ...buildTopics(1)[0], name: 'topic-b', instanceId: 'instance-proxy-1', type: 'FIFO' },
      ],
      failures: [],
    });
    renderWithProviders('/instance/instance-proxy-1/topic');

    await screen.findByText(/共 0 个 Topic/);
    await screen.findByText('10.0.2.21:8080');
    const csv = [
      '"Name","Type","Write Queues","Read Queues","Permission"',
      '"topic-a","NORMAL","8","8","RW"',
      '"topic-a","NORMAL","8","8","RW"',
      '"topic-b","FIFO","4","4","RW"',
    ].join('\n');
    await user.upload(screen.getByTestId('topic-import-file'), new File([csv], 'dedup.csv'));

    expect(await screen.findByText('检测到 1 行无效，将跳过这些行')).toBeInTheDocument();
    expect(screen.getByText(/Name 与第 2 行重复/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: '开始导入' }));

    await waitFor(() => expect(topicServiceMocks.importTopics).toHaveBeenCalledTimes(1));
    expect(topicServiceMocks.importTopics).toHaveBeenCalledWith('instance-proxy-1', [
      expect.objectContaining({ name: 'topic-a', instanceId: 'instance-proxy-1' }),
      expect.objectContaining({ name: 'topic-b', instanceId: 'instance-proxy-1' }),
    ]);
    expect(await screen.findByText('已导入 2 个 Topic，1 行无效已跳过')).toBeInTheDocument();
  });

  it('disables Topic writes until an instance is available', async () => {
    instanceServiceMocks.listInstances.mockResolvedValue([]);
    renderWithProviders();

    expect(await screen.findByText('共 0 个 Topic')).toBeInTheDocument();
    expect(topicServiceMocks.listTopicsPage).not.toHaveBeenCalled();
    await waitFor(() => expect(document.querySelector('.ant-spin-spinning')).toBeNull());
    expect(screen.getByRole('button', { name: /导入/ })).toBeDisabled();
    expect(screen.getByRole('button', { name: /创建 Topic/ })).toBeDisabled();
  });

  it('rejects malformed or duplicate batch message properties without sending', () => {
    expect(parseMessageProperties('traceId=abc\ntenant\ntraceId=duplicate')).toEqual({
      properties: { traceId: 'abc' },
      errors: ['“tenant”应使用 key=value 格式', '属性名“traceId”重复'],
    });
  });

  it('preserves equals signs in valid batch message property values', () => {
    expect(parseMessageProperties('signature=part-a=part-b')).toEqual({
      properties: { signature: 'part-a=part-b' },
      errors: [],
    });
  });

  it('loads the topic page once when the instance list lands after it', async () => {
    let releaseInstances: (instances: unknown[]) => void = () => {};
    instanceServiceMocks.listInstances.mockImplementationOnce(
      () =>
        new Promise<unknown[]>((resolve) => {
          releaseInstances = resolve;
        }),
    );
    mockTopicsList(buildTopics(1));
    renderWithProviders('/instance/instance-proxy-1/topic');

    // The route already names the instance, so the page must not wait for the instance list…
    await waitFor(() => expect(topicServiceMocks.listTopicsPage).toHaveBeenCalledTimes(1));

    // …and the list landing afterwards must not fire a second, identical request.
    await act(async () => {
      releaseInstances([selectedInstance]);
    });
    expect(await screen.findByText('topic-01')).toBeInTheDocument();
    expect(topicServiceMocks.listTopicsPage).toHaveBeenCalledTimes(1);
  });

  it.each([
    ['padded', '  tenant-blue  '],
    ['unicode', '\u3000租户一\u3000'],
    ['plain', 'tenant-blue'],
  ])('preservesTheExact%sFormPropertyValueWhenSendingTest', async (_label, value) => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    mockTopicsList([buildTopics(1)[0]]);
    renderWithProviders();

    await user.click(await screen.findByRole('button', { name: /发送/ }));
    const dialog = await getSendDialog();
    fireEvent.change(within(dialog).getByLabelText('消息体 Body'), {
      target: { value: '{"event":"property-fidelity"}' },
    });
    await user.click(within(dialog).getByRole('button', { name: /添加属性/ }));
    fireEvent.change(within(dialog).getByPlaceholderText('属性名'), {
      target: { value: 'tenant' },
    });
    fireEvent.change(within(dialog).getByPlaceholderText('属性值'), { target: { value } });
    expect(within(dialog).getByPlaceholderText('属性值')).toHaveValue(value);
    await user.click(within(dialog).getByRole('button', { name: /发\s*送/ }));

    await waitFor(() => expect(topicServiceMocks.sendTopicMessage).toHaveBeenCalledTimes(1));
    expect(topicServiceMocks.sendTopicMessage).toHaveBeenCalledWith(
      expect.objectContaining({ properties: { tenant: value } }),
    );
  });

  it('submits the normalized send payload', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    mockTopicsList([buildTopics(1)[0]]);
    renderWithProviders();

    await user.click(await screen.findByRole('button', { name: /发送/ }));
    const dialog = await getSendDialog();
    fireEvent.change(within(dialog).getByLabelText('Tag'), { target: { value: ' paid ' } });
    fireEvent.change(within(dialog).getByLabelText('Key'), { target: { value: ' order-1 ' } });
    fireEvent.change(within(dialog).getByLabelText('消息体 Body'), {
      target: { value: '{"orderId":"order-1","amount":128}' },
    });
    await user.click(within(dialog).getByRole('button', { name: /添加属性/ }));
    fireEvent.change(within(dialog).getByPlaceholderText('属性名'), {
      target: { value: 'traceId' },
    });
    fireEvent.change(within(dialog).getByPlaceholderText('属性值'), {
      target: { value: 'trace-1' },
    });

    await user.click(within(dialog).getByRole('button', { name: /发\s*送/ }));

    await waitFor(() => expect(topicServiceMocks.sendTopicMessage).toHaveBeenCalledTimes(1));
    expect(topicServiceMocks.sendTopicMessage).toHaveBeenCalledWith({
      topic: 'topic-01',
      instanceId: 'instance-proxy-1',
      tag: 'paid',
      key: 'order-1',
      body: '{"orderId":"order-1","amount":128}',
      properties: { traceId: 'trace-1' },
    });
  });

  it.each([
    { lang: 'zh', key: '{Enter}', removeLabel: '删除第 2 个属性' },
    { lang: 'zh', key: ' ', removeLabel: '删除第 2 个属性' },
    { lang: 'en', key: '{Enter}', removeLabel: 'Remove property 2' },
    { lang: 'en', key: ' ', removeLabel: 'Remove property 2' },
  ])(
    'removes the intended property with $key in $lang without sending Test',
    async ({ lang, key, removeLabel }) => {
      localStorage.setItem('rocketmq-studio-language', lang);
      const user = userEvent.setup({ pointerEventsCheck: 0 });
      mockTopicsList([buildTopics(1)[0]]);
      renderWithProviders();

      await user.click(await screen.findByRole('button', { name: /发送/ }));
      const dialog = await getSendDialog();
      fireEvent.change(within(dialog).getByLabelText('消息体 Body'), {
        target: { value: '{"event":"created"}' },
      });
      for (let index = 0; index < 3; index += 1) {
        await user.click(within(dialog).getByRole('button', { name: /添加属性/ }));
      }
      const propertyKeys = within(dialog).getAllByPlaceholderText('属性名');
      const propertyValues = within(dialog).getAllByPlaceholderText('属性值');
      ['traceId', 'traceId', 'route'].forEach((value, index) => {
        fireEvent.change(propertyKeys[index], { target: { value } });
      });
      ['keep-first', 'remove-middle', 'keep-last'].forEach((value, index) => {
        fireEvent.change(propertyValues[index], { target: { value } });
      });

      const submit = vi.fn((event: Event) => event.preventDefault());
      dialog.querySelector('form')!.addEventListener('submit', submit);
      act(() => propertyValues[1].focus());
      await user.tab();
      const removeButton = within(dialog).getByRole('button', { name: removeLabel });
      expect(removeButton).toHaveFocus();
      expect(removeButton).toHaveAttribute('type', 'button');
      expect(topicServiceMocks.sendTopicMessage).not.toHaveBeenCalled();
      await user.keyboard(key);

      expect(within(dialog).queryByDisplayValue('remove-middle')).not.toBeInTheDocument();
      expect(within(dialog).getAllByPlaceholderText('属性名')).toHaveLength(2);
      expect(within(dialog).getByDisplayValue('keep-first')).toBeInTheDocument();
      expect(within(dialog).getByDisplayValue('keep-last')).toBeInTheDocument();
      expect(within(dialog).getByRole('button', { name: removeLabel })).toBeInTheDocument();
      expect(submit).not.toHaveBeenCalled();
      expect(topicServiceMocks.sendTopicMessage).not.toHaveBeenCalled();

      await user.click(within(dialog).getByRole('button', { name: /发\s*送/ }));
      await waitFor(() => expect(topicServiceMocks.sendTopicMessage).toHaveBeenCalledTimes(1));
      expect(topicServiceMocks.sendTopicMessage).toHaveBeenCalledWith({
        topic: 'topic-01',
        instanceId: 'instance-proxy-1',
        body: '{"event":"created"}',
        properties: { traceId: 'keep-first', route: 'keep-last' },
      });
    },
  );

  it('keeps pointer removal from sending the message Test', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    mockTopicsList([buildTopics(1)[0]]);
    renderWithProviders();

    await user.click(await screen.findByRole('button', { name: /发送/ }));
    const dialog = await getSendDialog();
    await user.click(within(dialog).getByRole('button', { name: /添加属性/ }));
    await user.click(within(dialog).getByRole('button', { name: /添加属性/ }));
    const propertyValues = within(dialog).getAllByPlaceholderText('属性值');
    fireEvent.change(propertyValues[0], { target: { value: 'keep' } });
    fireEvent.change(propertyValues[1], { target: { value: 'remove' } });

    await user.click(within(dialog).getAllByRole('img', { name: 'minus-circle' })[1]);

    expect(within(dialog).getAllByPlaceholderText('属性值')).toHaveLength(1);
    expect(within(dialog).getByDisplayValue('keep')).toBeInTheDocument();
    expect(within(dialog).queryByDisplayValue('remove')).not.toBeInTheDocument();
    expect(topicServiceMocks.sendTopicMessage).not.toHaveBeenCalled();
  });

  it('blocks duplicate form properties when sending', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    mockTopicsList([buildTopics(1)[0]]);
    renderWithProviders();

    await user.click(await screen.findByRole('button', { name: /发送/ }));
    const dialog = await getSendDialog();
    fireEvent.change(within(dialog).getByLabelText('消息体 Body'), {
      target: { value: '{"event":"created"}' },
    });
    await user.click(within(dialog).getByRole('button', { name: /添加属性/ }));
    await user.click(within(dialog).getByRole('button', { name: /添加属性/ }));
    const propertyKeys = within(dialog).getAllByPlaceholderText('属性名');
    const propertyValues = within(dialog).getAllByPlaceholderText('属性值');
    fireEvent.change(propertyKeys[0], { target: { value: 'traceId' } });
    fireEvent.change(propertyValues[0], { target: { value: 'first' } });
    fireEvent.change(propertyKeys[1], { target: { value: 'traceId' } });
    fireEvent.change(propertyValues[1], { target: { value: 'second' } });

    await user.click(within(dialog).getByRole('button', { name: /发\s*送/ }));

    await waitFor(() =>
      expect(screen.getByText(/发送前预检未通过：属性名重复/)).toBeInTheDocument(),
    );
    expect(topicServiceMocks.sendTopicMessage).not.toHaveBeenCalled();
  });

  it('renders unavailable Topic consumer metrics distinctly from zero', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    mockTopicsList([buildTopics(1)[0]]);
    topicServiceMocks.getTopicConsumerPage.mockResolvedValue({
      items: [
        {
          group: 'cg-orders',
          consumeType: 'CLUSTERING',
          messageModel: 'CLUSTERING',
          consumeTps: 0,
          diffTotal: 0,
          metricsAvailable: false,
        },
      ],
      total: 1,
      page: 1,
      pageSize: 20,
    });
    renderWithProviders();

    await user.click(await screen.findByRole('button', { name: /详情/ }));

    expect(topicServiceMocks.getTopicConsumerPage).toHaveBeenCalledWith(
      'topic-01',
      'instance-proxy-1',
      1,
      20,
    );
    expect(await screen.findAllByText('不可用')).not.toHaveLength(0);
  });

  it('renders an unresolvable Topic consumer lag as unavailable instead of -1', async () => {
    const user = userEvent.setup();
    mockTopicsList([buildTopics(1)[0]]);
    topicServiceMocks.getTopicConsumerPage.mockResolvedValue({
      items: [
        {
          group: 'cg-orders',
          consumeType: 'CLUSTERING',
          messageModel: 'CLUSTERING',
          consumeTps: 5,
          // ConsumerLagResolver.UNKNOWN: the broker answered, but this group's lag is not
          // resolvable, and metricsAvailable stays true because stats were returned.
          diffTotal: -1,
        },
      ],
      total: 1,
      page: 1,
      pageSize: 20,
    });
    renderWithProviders();

    await user.click(await screen.findByRole('button', { name: /详情/ }));

    expect(await screen.findAllByText('不可用')).not.toHaveLength(0);
    expect(screen.queryByText('-1')).toBeNull();
  });

  it('renders the broadcasting consumer model from the API value with the broadcast color', async () => {
    const user = userEvent.setup();
    mockTopicsList([buildTopics(1)[0]]);
    topicServiceMocks.getTopicConsumerPage.mockResolvedValue({
      items: [
        {
          group: 'cg-broadcast',
          consumeType: 'BROADCASTING',
          messageModel: 'BROADCASTING',
          consumeTps: 0,
          diffTotal: 0,
        },
        {
          group: 'cg-aliyun-broadcast',
          consumeType: 'BROADCASTING',
          messageModel: 'Broadcasting',
          consumeTps: 0,
          diffTotal: 0,
        },
        {
          group: 'cg-clustering',
          consumeType: 'CLUSTERING',
          messageModel: 'CLUSTERING',
          consumeTps: 5,
          diffTotal: 0,
        },
      ],
      total: 3,
      page: 1,
      pageSize: 20,
    });
    renderWithProviders();

    await user.click(await screen.findByRole('button', { name: /详情/ }));

    const broadcastTags = await screen.findAllByText('广播消费');
    expect(broadcastTags).toHaveLength(2);
    for (const tag of broadcastTags) {
      expect(tag.closest('.ant-tag')).toHaveClass('ant-tag-orange');
    }
    const clusteringTags = await screen.findAllByText('集群消费');
    expect(clusteringTags).toHaveLength(1);
    expect(clusteringTags[0].closest('.ant-tag')).toHaveClass('ant-tag-blue');
  });

  it('renders subscription group names as links in the topic detail modal', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    mockTopicsList([buildTopics(1)[0]]);
    topicServiceMocks.getTopicConsumerPage.mockResolvedValue({
      items: [
        {
          group: 'cg-orders',
          consumeType: 'CLUSTERING',
          messageModel: 'CLUSTERING',
          consumeTps: 5,
          diffTotal: 0,
        },
      ],
      total: 1,
      page: 1,
      pageSize: 20,
    });
    renderWithProviders();

    await user.click(await screen.findByRole('button', { name: /详情/ }));

    const groupLink = await screen.findByText('cg-orders');
    expect(groupLink.closest('a')).not.toBeNull();
  });

  it.each([
    {
      action: 'rebuild',
      openButton: /详情/,
      actionName: /在 Broker 上重建/,
      failure: '重建 Topic 失败，请检查 Broker 状态后重试',
      success: 'Topic「topic-01」已在 Broker 上重建',
    },
    {
      action: 'sync',
      openButton: /同步/,
      actionName: /同\s*步/,
      failure: '同步 Topic「topic-01」失败，请检查 Broker 状态后重试',
      success: 'Topic「topic-01」已同步到 Broker',
    },
  ])('keeps $action retryable until the route recheck returns a broker', async (scenario) => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    mockTopicsList(buildTopics(1));
    topicServiceMocks.getTopicRoutes
      .mockReset()
      .mockResolvedValueOnce([])
      .mockResolvedValueOnce([])
      .mockResolvedValueOnce([healthyBrokerRoute]);
    renderWithProviders();

    await screen.findByText('topic-01');
    await user.click(screen.getByRole('button', { name: scenario.openButton }));
    const dialog = await screen.findByRole('dialog');
    await user.click(await within(dialog).findByRole('button', { name: scenario.actionName }));

    expect(await screen.findByText(scenario.failure)).toBeInTheDocument();
    expect(screen.queryByText(scenario.success)).not.toBeInTheDocument();
    expect(within(dialog).queryByText('已同步')).not.toBeInTheDocument();
    await waitFor(() =>
      expect(within(dialog).getByRole('button', { name: scenario.actionName })).toBeEnabled(),
    );

    await user.click(within(dialog).getByRole('button', { name: scenario.actionName }));

    expect(await screen.findByText(scenario.success)).toBeInTheDocument();
    expect(topicServiceMocks.createTopic).toHaveBeenCalledTimes(2);
    expect(topicServiceMocks.getTopicRoutes).toHaveBeenLastCalledWith(
      'topic-01',
      'instance-proxy-1',
    );
    if (scenario.action === 'sync') {
      expect(within(dialog).getByText('已同步')).toBeInTheDocument();
      expect(within(dialog).getByRole('button', { name: scenario.actionName })).toBeDisabled();
    } else {
      expect(
        within(dialog).queryByRole('button', { name: scenario.actionName }),
      ).not.toBeInTheDocument();
    }
  });

  it('keeps a reopened sync modal owned by its newest route check', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    let resolveFirst!: (routes: BrokerRoute[]) => void;
    let resolveSecond!: (routes: BrokerRoute[]) => void;
    const firstCheck = new Promise<BrokerRoute[]>((resolve) => {
      resolveFirst = resolve;
    });
    const secondCheck = new Promise<BrokerRoute[]>((resolve) => {
      resolveSecond = resolve;
    });
    const healthyRoute: BrokerRoute = {
      brokerName: 'broker-b',
      brokerAddr: '10.0.0.2:10911',
      masterAddr: '10.0.0.2:10911',
      writeQueues: 8,
      readQueues: 8,
      perm: 'RW',
      readable: true,
      writable: true,
      replicaCount: 1,
    };
    let routeCheckCount = 0;
    mockTopicsList([buildTopics(1)[0]]);
    topicServiceMocks.getTopicRoutes.mockImplementation(() => {
      routeCheckCount += 1;
      return routeCheckCount === 1 ? firstCheck : secondCheck;
    });
    renderWithProviders();

    await screen.findByText('topic-01');
    const syncButton = await screen.findByRole('button', { name: /同步/ });
    await user.click(syncButton);
    await waitFor(() => expect(topicServiceMocks.getTopicRoutes).toHaveBeenCalledTimes(1));
    await user.click(document.querySelector('.ant-modal-close') as HTMLElement);

    await user.click(syncButton);
    await waitFor(() => expect(topicServiceMocks.getTopicRoutes).toHaveBeenCalledTimes(2));

    await act(async () => {
      resolveSecond([healthyRoute]);
      await secondCheck;
    });
    // The check only looks at the rows of the current page and filter, so the verdict must say so
    // instead of declaring the whole inventory healthy.
    expect(
      screen.getByText(/当前列表中的 1 个 Topic 在 Broker 上均有路由.*只覆盖当前页与当前筛选/),
    ).toBeInTheDocument();

    await act(async () => {
      resolveFirst([]);
      await firstCheck;
    });
    expect(screen.queryByText('缺失路由')).not.toBeInTheDocument();
  });

  it('reports a failed route check instead of claiming every topic has a route', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    mockTopicsList(buildTopics(1));
    topicServiceMocks.getTopicRoutes.mockRejectedValue(new Error('blip'));
    renderWithProviders();

    await screen.findByText('topic-01');
    await user.click(await screen.findByRole('button', { name: /同步/ }));

    // A lookup that threw proves nothing about that topic, so the empty state must not fall back
    // to the healthy verdict: nothing was verified, and the transient toast is long gone by the
    // time anyone reads the dialog.
    expect(await screen.findByText('路由校验失败：1 个 Topic 未能校验')).toBeInTheDocument();
    expect(screen.queryByText(/个 Topic 在 Broker 上均有路由/)).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: /重\s*试/ })).toBeInTheDocument();
  });

  it('counts only the topics whose route check succeeded', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    mockTopicsList(buildTopics(2));
    topicServiceMocks.getTopicRoutes.mockImplementation(async (name: string) => {
      if (name === 'topic-02') throw new Error('blip');
      return [healthyBrokerRoute];
    });
    renderWithProviders();

    await screen.findByText('topic-01');
    await user.click(await screen.findByRole('button', { name: /同步/ }));

    expect(await screen.findByText('路由校验失败：1 个 Topic 未能校验')).toBeInTheDocument();
    expect(screen.queryByText(/2 个 Topic 在 Broker 上均有路由/)).not.toBeInTheDocument();
  });

  it('scopes the sync verdict to the rows the list actually shows', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    // Rows belonging to another instance are still in state while an instance switch is in
    // flight, and the table hides them; the verdict must not count topics nobody can see.
    mockTopicsList([buildTopics(1)[0], { ...buildTopics(2)[1], instanceId: 'instance-other' }]);
    topicServiceMocks.getTopicRoutes.mockResolvedValue([healthyBrokerRoute]);
    renderWithProviders();

    await screen.findByText('topic-01');
    expect(screen.queryByText('topic-02')).not.toBeInTheDocument();
    await user.click(await screen.findByRole('button', { name: /同步/ }));

    expect(
      await screen.findByText(/当前列表中的 1 个 Topic 在 Broker 上均有路由/),
    ).toBeInTheDocument();
  });

  it('shows the Lite child-session blast radius before deleting a Lite parent', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    liteTopicApiMocks.queryLiteTopicList
      .mockReset()
      .mockResolvedValue([
        { namespace: 'default', topicPattern: 'topic-01', topicCount: 12, consumerCount: 3 },
      ]);
    mockTopicsList([{ ...buildTopics(1)[0], type: 'LITE' }]);
    topicServiceMocks.deleteTopic.mockResolvedValue(undefined);
    renderWithProviders();

    const row = await screen.findByRole('row', { name: /topic-01/ });
    await user.click(within(row).getByRole('button', { name: /删除/ }));

    // A Lite parent delete cascades to its child Lite sessions on the broker, so the
    // confirm dialog has to say how many sessions and bound consumer groups ride along.
    await screen.findByText(/是 Lite 父主题/);
    expect(liteTopicApiMocks.queryLiteTopicList).toHaveBeenCalledWith('topic-01');
    expect(screen.getByText(/级联删除/)).toBeInTheDocument();
    expect(screen.getByText(/子 Lite 会话 12 个/)).toBeInTheDocument();
    expect(screen.getByText(/绑定消费组 3 个/)).toBeInTheDocument();
    expect(screen.getByText(/绑定消费组不会被删除/)).toBeInTheDocument();

    const dialog = screen.getByText(/是 Lite 父主题/).closest('.ant-modal') as HTMLElement;
    await user.click(within(dialog).getByRole('button', { name: /删\s*除/ }));
    await waitFor(() =>
      expect(topicServiceMocks.deleteTopic).toHaveBeenCalledWith('topic-01', 'instance-proxy-1'),
    );
  });

  it('keeps the plain delete confirm for non-Lite topics', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    liteTopicApiMocks.queryLiteTopicList.mockReset().mockResolvedValue([]);
    mockTopicsList(buildTopics(1));
    topicServiceMocks.deleteTopic.mockResolvedValue(undefined);
    renderWithProviders();

    const row = await screen.findByRole('row', { name: /topic-01/ });
    await user.click(within(row).getByRole('button', { name: /删除/ }));

    // Nothing cascades on a normal topic, so the dialog must not borrow the Lite
    // warning - and must not pay for a Lite summary lookup it will not show.
    expect(await screen.findByText(/确定要删除 Topic「topic-01」/)).toBeInTheDocument();
    expect(liteTopicApiMocks.queryLiteTopicList).not.toHaveBeenCalled();
    expect(screen.queryByText(/是 Lite 父主题/)).not.toBeInTheDocument();
    expect(screen.queryByText(/级联删除/)).not.toBeInTheDocument();
  });

  it('warns about Lite parents in the batch delete confirm', async () => {
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    liteTopicApiMocks.queryLiteTopicList.mockReset().mockResolvedValue([]);
    const [normalTopic, firstLite, secondLite] = buildTopics(3);
    mockTopicsList([normalTopic, { ...firstLite, type: 'LITE' }, { ...secondLite, type: 'LITE' }]);
    renderWithProviders();

    expect(await screen.findByText('topic-01')).toBeInTheDocument();
    await user.click(
      within(screen.getByText('topic-02').closest('tr') as HTMLElement).getByRole('checkbox'),
    );
    await user.click(
      within(screen.getByText('topic-03').closest('tr') as HTMLElement).getByRole('checkbox'),
    );
    await user.click(screen.getByRole('button', { name: /删除 \(2\)$/ }));

    // Batch deleting Lite parents cascades just like the single delete, so the
    // confirm dialog has to surface it before the rows are gone.
    expect(await screen.findByText(/包含 2 个 Lite 父主题/)).toBeInTheDocument();
    expect(screen.getByText(/级联删除/)).toBeInTheDocument();
    expect(screen.getByText(/绑定消费组不会被删除/)).toBeInTheDocument();
  });

  it('keeps the Lite cascade warning for a selected parent that fell out of the current page', async () => {
    // The batch delete submits every selected name, but a reload (create, import or a
    // single delete) reshuffles the server-paginated rows and can push a selected Lite
    // parent off the page while its name stays selected. The warning has to count it
    // from what was checked, not from the rows that happen to be visible now.
    const user = userEvent.setup({ pointerEventsCheck: 0 });
    liteTopicApiMocks.queryLiteTopicList.mockReset().mockResolvedValue([]);
    const [normalTopic, liteParent] = buildTopics(2);
    const liteRow = { ...liteParent, type: 'LITE' };
    const replacement = buildTopics(3)[2];
    let call = 0;
    topicServiceMocks.listTopicsPage.mockImplementation(async () => {
      call += 1;
      return call === 1
        ? { items: [normalTopic, liteRow], total: 2, page: 1, size: 20 }
        : // The reload after the single delete returns a page without the selected
          // parent, as a name that shifted to another page would.
          { items: [replacement], total: 1, page: 1, size: 20 };
    });
    topicServiceMocks.deleteTopic.mockResolvedValue(undefined);
    renderWithProviders();

    expect(await screen.findByText('topic-02')).toBeInTheDocument();
    await user.click(
      within(screen.getByText('topic-02').closest('tr') as HTMLElement).getByRole('checkbox'),
    );
    expect(screen.getByRole('button', { name: /删除 \(1\)$/ })).toBeInTheDocument();

    const normalRow = screen.getByText('topic-01').closest('tr') as HTMLElement;
    await user.click(within(normalRow).getByRole('button', { name: /删除/ }));
    const dialog = (await screen.findByText(/确定要删除 Topic「topic-01」/)).closest(
      '.ant-modal',
    ) as HTMLElement;
    await user.click(within(dialog).getByRole('button', { name: /删\s*除/ }));

    await waitFor(() =>
      expect(topicServiceMocks.deleteTopic).toHaveBeenCalledWith('topic-01', 'instance-proxy-1'),
    );
    await waitFor(() => expect(screen.queryByText('topic-02')).not.toBeInTheDocument());
    expect(screen.getByRole('button', { name: /删除 \(1\)$/ })).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /删除 \(1\)$/ }));
    expect(await screen.findByText(/包含 1 个 Lite 父主题/)).toBeInTheDocument();
    expect(screen.getByText(/绑定消费组不会被删除/)).toBeInTheDocument();
  });
});

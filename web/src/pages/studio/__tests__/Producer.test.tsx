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

import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { App } from 'antd';
import { LangProvider, useLang } from '../../../i18n/LangContext';
import ProducerPage from '../Producer';
import {
  type ProducerConnection,
  type ProducerConnectionResult,
  fetchProducerGroups,
  fetchTopicList,
  queryProducerConnection,
} from '../../../api/producer';
import { listInstances } from '../../../services/instanceService';

vi.mock('../../../api/producer', () => ({
  fetchProducerGroups: vi.fn(),
  fetchTopicList: vi.fn(),
  queryProducerConnection: vi.fn(),
}));

vi.mock('../../../services/instanceService', () => ({
  listInstances: vi.fn(),
}));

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

const renderWithProviders = (ui: React.ReactElement) => {
  return render(
    <App>
      <LangProvider>{ui}</LangProvider>
    </App>,
  );
};

const LanguageSwitch = () => {
  const { setLang } = useLang();
  return (
    <button type="button" onClick={() => setLang('en')}>
      switch-language
    </button>
  );
};

const producerResult = (connectionSet: ProducerConnection[]): ProducerConnectionResult => ({
  connectionSet,
  complete: true,
  failedBrokers: [],
  failedProducerGroups: [],
  summary: {
    totalConnections: connectionSet.length,
    uniqueClientCount: new Set(connectionSet.map((connection) => connection.clientId)).size,
    uniqueAddressCount: new Set(connectionSet.map((connection) => connection.clientAddr)).size,
    uniqueLanguageCount: new Set(connectionSet.map((connection) => connection.language)).size,
    uniqueVersionCount: new Set(connectionSet.map((connection) => connection.versionDesc)).size,
    languages: connectionSet.map((connection) => ({ value: connection.language, count: 1 })),
    versions: connectionSet.map((connection) => ({ value: connection.versionDesc, count: 1 })),
    duplicateClientIds: [],
    warnings: connectionSet.length === 0 ? ['NO_CONNECTIONS'] : [],
    readiness: connectionSet.length === 0 ? 'UNAVAILABLE' : 'READY',
  },
});

describe('ProducerPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(listInstances).mockResolvedValue([
      {
        id: 1,
        name: 'instance-1',
        remark: '',
        type: 'DIRECT',
        endpoint: '127.0.0.1:9876',
        topicCount: 0,
        consumerGroupCount: 0,
        gmtCreate: '2026-08-01T00:00:00',
        gmtModified: '2026-08-01T00:00:00',
      },
    ]);
    vi.mocked(fetchTopicList).mockResolvedValue(['order-events', 'payment-events']);
    vi.mocked(fetchProducerGroups).mockResolvedValue(['pg-order', 'pg-payment']);
    vi.mocked(queryProducerConnection).mockResolvedValue(producerResult([]));
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('loads topic options after mount', async () => {
    renderWithProviders(<ProducerPage />);

    await waitFor(() => {
      expect(fetchTopicList).toHaveBeenCalledWith('instance-1');
    });
    expect(fetchProducerGroups).not.toHaveBeenCalled();
  });

  it('uses an Apache instance rather than a cloud instance for producer diagnostics', async () => {
    vi.mocked(listInstances).mockResolvedValue([
      {
        id: 1,
        name: 'cloud-instance',
        remark: '',
        type: 'DIRECT',
        endpoint: 'cloud:9876',
        vendor: 'ALIYUN',
        topicCount: 0,
        consumerGroupCount: 0,
        gmtCreate: '2026-08-01T00:00:00',
        gmtModified: '2026-08-01T00:00:00',
      },
      {
        id: 2,
        name: 'apache-instance',
        remark: '',
        type: 'DIRECT',
        endpoint: 'apache:9876',
        vendor: 'APACHE',
        topicCount: 0,
        consumerGroupCount: 0,
        gmtCreate: '2026-08-01T00:00:00',
        gmtModified: '2026-08-01T00:00:00',
      },
    ]);
    renderWithProviders(<ProducerPage />);

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledWith('apache-instance'));
    expect(screen.queryByText('cloud-instance')).not.toBeInTheDocument();
  });

  it('renders topic options loaded from the API', async () => {
    const user = userEvent.setup();
    renderWithProviders(<ProducerPage />);

    await waitFor(() => {
      expect(fetchTopicList).toHaveBeenCalledTimes(1);
    });

    await user.click(screen.getAllByRole('combobox')[1]);
    await screen.findByRole('option', { name: 'order-events' });
    expect(await screen.findByRole('option', { name: 'payment-events' })).toBeInTheDocument();
  });

  it('reports a failed instance discovery with a retry that recovers the selector', async () => {
    vi.mocked(listInstances).mockRejectedValueOnce(new Error('instance discovery failed'));
    const user = userEvent.setup();
    renderWithProviders(<ProducerPage />);

    expect(await screen.findByText('实例列表加载失败，请稍后重试')).toBeInTheDocument();
    expect(fetchTopicList).not.toHaveBeenCalled();

    await user.click(screen.getByRole('button', { name: '重试' }));

    await waitFor(() => expect(listInstances).toHaveBeenCalledTimes(2));
    await user.click(screen.getAllByRole('combobox')[0]);
    expect(await screen.findByRole('option', { name: 'instance-1' })).toBeInTheDocument();
    expect(screen.queryByText('实例列表加载失败，请稍后重试')).not.toBeInTheDocument();
  });

  it('keeps the loaded topic options when the topic refresh fails', async () => {
    const user = userEvent.setup();
    render(
      <App>
        <LangProvider>
          <LanguageSwitch />
          <ProducerPage />
        </LangProvider>
      </App>,
    );

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledTimes(1));
    // A language change re-runs the topic effect (it feeds a localized error
    // message); make every refresh from here on fail.
    vi.mocked(fetchTopicList).mockRejectedValue(new Error('topic list failed'));
    await user.click(screen.getByRole('button', { name: 'switch-language' }));
    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledTimes(2));
    expect(await screen.findByText('Failed to fetch topic list')).toBeInTheDocument();

    // The failed refresh must not repaint the selector as an empty success.
    await user.click(screen.getAllByRole('combobox')[1]);
    expect(await screen.findByRole('option', { name: 'order-events' })).toBeInTheDocument();
    expect(await screen.findByRole('option', { name: 'payment-events' })).toBeInTheDocument();
  });

  it('keeps the loaded producer group options when the selector lookup fails', async () => {
    const user = userEvent.setup();
    renderWithProviders(<ProducerPage />);

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledTimes(1));
    const [, topicSelect, groupInput] = screen.getAllByRole('combobox');
    fireEvent.mouseDown(topicSelect.parentElement!);
    await user.click(
      await screen.findByText('order-events', { selector: '.ant-select-item-option-content' }),
    );

    await user.click(groupInput);
    await waitFor(() => expect(fetchProducerGroups).toHaveBeenCalledTimes(1));
    expect(await screen.findByRole('option', { name: 'pg-order' })).toBeInTheDocument();

    // Every lookup from here on fails; the search keeps firing per keystroke.
    vi.mocked(fetchProducerGroups).mockRejectedValue(new Error('group lookup failed'));
    await user.type(groupInput, 'pay');
    await waitFor(() =>
      expect(vi.mocked(fetchProducerGroups).mock.calls.length).toBeGreaterThan(1),
    );
    expect((await screen.findAllByText('获取生产者组列表失败')).length).toBeGreaterThan(0);

    // The failed lookup must not repaint the selector as an empty success: the
    // query 'pay' still filters the retained options down to pg-payment.
    expect(screen.getByRole('option', { name: 'pg-payment' })).toBeInTheDocument();
  });

  it('discovers producer groups from selector interactions after topic selection', async () => {
    const user = userEvent.setup();
    renderWithProviders(<ProducerPage />);

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledTimes(1));
    const [, topicSelect, groupInput] = screen.getAllByRole('combobox');
    fireEvent.mouseDown(topicSelect.parentElement!);
    await user.click(
      await screen.findByText('order-events', { selector: '.ant-select-item-option-content' }),
    );

    await user.click(groupInput);
    await user.type(groupInput, 'payment');

    await waitFor(() => {
      expect(fetchProducerGroups).toHaveBeenLastCalledWith('instance-1', {
        topic: 'order-events',
        query: 'payment',
        limit: 20,
      });
    });
    expect(await screen.findByRole('option', { name: 'pg-payment' })).toBeInTheDocument();
  });

  it('queries producer connections with the required topic and group', async () => {
    const user = userEvent.setup();
    vi.mocked(queryProducerConnection).mockResolvedValue(
      producerResult([
        {
          clientId: 'producer-1',
          clientAddr: '192.168.1.10',
          language: 'JAVA',
          versionDesc: '5.1.0',
        },
      ]),
    );
    renderWithProviders(<ProducerPage />);

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledTimes(1));
    const [, topicSelect, groupInput] = screen.getAllByRole('combobox');
    fireEvent.mouseDown(topicSelect.parentElement!);
    await user.click(
      await screen.findByText('order-events', { selector: '.ant-select-item-option-content' }),
    );
    await user.type(groupInput, 'order-producer');
    await user.click(screen.getByRole('button', { name: /搜索/ }));

    await waitFor(() => {
      expect(queryProducerConnection).toHaveBeenCalledWith(
        'instance-1',
        'order-events',
        'order-producer',
      );
    });
    expect(await screen.findByText('producer-1')).toBeInTheDocument();
    expect(await screen.findByText('生产者连接健康')).toBeInTheDocument();
    expect(screen.getByText('就绪')).toBeInTheDocument();
  });

  it('queries all active producer groups when producer group is empty', async () => {
    vi.mocked(queryProducerConnection).mockResolvedValue(
      producerResult([
        {
          clientId: 'producer-all-1',
          clientAddr: '192.168.1.10',
          topic: 'order-events',
          producerGroup: 'pg-order',
          language: 'JAVA',
          versionDesc: '5.1.0',
        },
      ]),
    );
    const user = userEvent.setup();
    renderWithProviders(<ProducerPage />);

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledTimes(1));
    const [, topicSelect] = screen.getAllByRole('combobox');
    fireEvent.mouseDown(topicSelect.parentElement!);
    await user.click(
      await screen.findByText('order-events', { selector: '.ant-select-item-option-content' }),
    );
    await user.click(screen.getByRole('button', { name: /搜索/ }));

    await waitFor(() => {
      expect(queryProducerConnection).toHaveBeenCalledWith('instance-1', 'order-events', undefined);
    });
    expect(await screen.findByText('producer-all-1')).toBeInTheDocument();
    expect(screen.getByText('pg-order')).toBeInTheDocument();
  });

  it('renders producer connection warnings from the summary', async () => {
    const user = userEvent.setup();
    vi.mocked(queryProducerConnection).mockResolvedValue({
      connectionSet: [
        {
          clientId: 'producer-a',
          clientAddr: '192.168.1.10',
          language: 'JAVA',
          versionDesc: '5.1.0',
        },
        {
          clientId: 'producer-a',
          clientAddr: '192.168.1.11',
          language: 'JAVA',
          versionDesc: '5.2.0',
        },
      ],
      complete: true,
      failedBrokers: [],
      failedProducerGroups: [],
      summary: {
        totalConnections: 2,
        uniqueClientCount: 1,
        uniqueAddressCount: 2,
        uniqueLanguageCount: 1,
        uniqueVersionCount: 2,
        languages: [{ value: 'JAVA', count: 2 }],
        versions: [
          { value: '5.1.0', count: 1 },
          { value: '5.2.0', count: 1 },
        ],
        duplicateClientIds: ['producer-a'],
        warnings: ['DUPLICATE_CLIENT_ID', 'MIXED_CLIENT_VERSION'],
        readiness: 'WARNING',
      },
    });
    renderWithProviders(<ProducerPage />);

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledTimes(1));
    const [, topicSelect, groupInput] = screen.getAllByRole('combobox');
    fireEvent.mouseDown(topicSelect.parentElement!);
    await user.click(
      await screen.findByText('order-events', { selector: '.ant-select-item-option-content' }),
    );
    await user.type(groupInput, 'order-producer');
    await user.click(screen.getByRole('button', { name: /搜索/ }));

    expect(await screen.findByText('存在重复 Client ID')).toBeInTheDocument();
    expect(screen.getByText('存在多个客户端版本')).toBeInTheDocument();
    expect(screen.getByText('JAVA: 2')).toBeInTheDocument();
  });

  it('surfaces partial topic-wide producer scans with failed targets', async () => {
    vi.mocked(queryProducerConnection).mockResolvedValue({
      connectionSet: [],
      complete: false,
      failedBrokers: ['broker-a:10911'],
      failedProducerGroups: ['pg-orders'],
      summary: {
        totalConnections: 0,
        uniqueClientCount: 0,
        uniqueAddressCount: 0,
        uniqueLanguageCount: 0,
        uniqueVersionCount: 0,
        languages: [],
        versions: [],
        duplicateClientIds: [],
        warnings: ['NO_CONNECTIONS', 'INCOMPLETE_SCAN'],
        readiness: 'WARNING',
      },
    });
    const user = userEvent.setup();
    renderWithProviders(<ProducerPage />);

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledTimes(1));
    const [, topicSelect] = screen.getAllByRole('combobox');
    fireEvent.mouseDown(topicSelect.parentElement!);
    await user.click(
      await screen.findByText('order-events', { selector: '.ant-select-item-option-content' }),
    );
    await user.click(screen.getByRole('button', { name: /搜索/ }));

    expect(await screen.findByText('扫描结果不完整')).toBeInTheDocument();
    expect(screen.getByText('Broker 失败：broker-a:10911')).toBeInTheDocument();
    expect(screen.getByText('生产者组失败：pg-orders')).toBeInTheDocument();
    expect(screen.queryByText('暂无生产者连接')).not.toBeInTheDocument();
  });

  it('exports the current producer connection diagnostics as CSV', async () => {
    const createObjectURL = vi.fn((blob: Blob | MediaSource) => {
      expect(blob).toBeInstanceOf(Blob);
      return 'blob:producer-connections';
    });
    const revokeObjectURL = vi.fn();
    Object.defineProperty(URL, 'createObjectURL', {
      writable: true,
      value: createObjectURL,
    });
    Object.defineProperty(URL, 'revokeObjectURL', {
      writable: true,
      value: revokeObjectURL,
    });
    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
    const user = userEvent.setup();
    vi.mocked(queryProducerConnection).mockResolvedValue({
      connectionSet: [
        {
          clientId: '@producer-a',
          clientAddr: '192.168.1.10',
          topic: 'order-events',
          producerGroup: 'order-producer',
          language: 'JAVA',
          versionDesc: '5.1.0',
        },
      ],
      complete: true,
      failedBrokers: [],
      failedProducerGroups: [],
      summary: {
        totalConnections: 1,
        uniqueClientCount: 1,
        uniqueAddressCount: 1,
        uniqueLanguageCount: 1,
        uniqueVersionCount: 1,
        languages: [{ value: 'JAVA', count: 1 }],
        versions: [{ value: '5.1.0', count: 1 }],
        duplicateClientIds: [],
        warnings: ['INCOMPLETE_CLIENT_METADATA'],
        readiness: 'WARNING',
      },
    });
    renderWithProviders(<ProducerPage />);

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledTimes(1));
    const [, topicSelect, groupInput] = screen.getAllByRole('combobox');
    fireEvent.mouseDown(topicSelect.parentElement!);
    await user.click(
      await screen.findByText('order-events', { selector: '.ant-select-item-option-content' }),
    );
    await user.type(groupInput, 'order-producer');
    await user.click(screen.getByRole('button', { name: /搜索/ }));
    expect(await screen.findByText('@producer-a')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /导出/ }));

    expect(clickSpy).toHaveBeenCalledTimes(1);
    const blob = createObjectURL.mock.calls[0][0] as Blob;
    await expect(blob.text()).resolves.toBe(
      [
        '"Instance ID","Topic","Producer Group","Readiness","Warnings","Client ID","Address","Language","Version"',
        '"instance-1","order-events","order-producer","WARNING","INCOMPLETE_CLIENT_METADATA","\'@producer-a","192.168.1.10","JAVA","5.1.0"',
      ].join('\n'),
    );
    expect(
      document.querySelector('a[download^="rocketmq-producer-connections-"]'),
    ).not.toBeInTheDocument();
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:producer-connections');
  });

  it('keeps manual producer group queries available when suggestions fail', async () => {
    vi.mocked(fetchProducerGroups).mockRejectedValue(new Error('broker unavailable'));
    const user = userEvent.setup();
    renderWithProviders(<ProducerPage />);

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledTimes(1));
    const [, topicSelect, groupInput] = screen.getAllByRole('combobox');
    fireEvent.mouseDown(topicSelect.parentElement!);
    await user.click(
      await screen.findByText('order-events', { selector: '.ant-select-item-option-content' }),
    );
    await user.click(groupInput);
    await user.type(groupInput, 'manual-producer');
    await user.click(screen.getByRole('button', { name: /搜索/ }));

    await waitFor(() => {
      expect(queryProducerConnection).toHaveBeenCalledWith(
        'instance-1',
        'order-events',
        'manual-producer',
      );
    });
  });

  it('clears stale producer query state before loading a new instance', async () => {
    vi.mocked(listInstances).mockResolvedValue([
      {
        id: 1,
        name: 'instance-1',
        remark: '',
        type: 'DIRECT',
        endpoint: '127.0.0.1:9876',
        topicCount: 0,
        consumerGroupCount: 0,
        gmtCreate: '2026-08-01T00:00:00',
        gmtModified: '2026-08-01T00:00:00',
      },
      {
        id: 2,
        name: 'instance-2',
        remark: '',
        type: 'DIRECT',
        endpoint: '127.0.0.2:9876',
        topicCount: 0,
        consumerGroupCount: 0,
        gmtCreate: '2026-08-01T00:00:00',
        gmtModified: '2026-08-01T00:00:00',
      },
    ]);
    vi.mocked(fetchTopicList).mockResolvedValueOnce(['order-events']).mockResolvedValueOnce([]);
    vi.mocked(queryProducerConnection).mockResolvedValue(
      producerResult([
        {
          clientId: 'producer-1',
          clientAddr: '192.168.1.10',
          language: 'JAVA',
          versionDesc: '5.1.0',
        },
      ]),
    );
    const user = userEvent.setup();
    const { container } = renderWithProviders(<ProducerPage />);

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledWith('instance-1'));
    const [instanceSelect, topicSelect, groupInput] = screen.getAllByRole('combobox');
    fireEvent.mouseDown(topicSelect.parentElement!);
    await user.click(
      await screen.findByText('order-events', { selector: '.ant-select-item-option-content' }),
    );
    await user.click(groupInput);
    await user.type(groupInput, 'order-producer');
    await user.click(screen.getByRole('button', { name: /搜索/ }));
    expect(await screen.findByText('producer-1')).toBeInTheDocument();

    fireEvent.mouseDown(instanceSelect.parentElement!);
    await user.click(
      await screen.findByText('instance-2', {
        selector: '.ant-select-item-option-content',
      }),
    );

    await waitFor(() => expect(fetchTopicList).toHaveBeenLastCalledWith('instance-2'));
    // scope to the page container: antd keeps closed dropdown portals in document.body
    expect(within(container).queryByText('producer-1')).not.toBeInTheDocument();
    expect(within(container).queryByText('order-events')).not.toBeInTheDocument();
  });

  it('clears stale results when a new producer query fails', async () => {
    const user = userEvent.setup();
    vi.mocked(queryProducerConnection)
      .mockResolvedValueOnce(
        producerResult([
          {
            clientId: 'producer-1',
            clientAddr: '192.168.1.10',
            language: 'JAVA',
            versionDesc: '5.1.0',
          },
        ]),
      )
      .mockRejectedValueOnce(new Error('broker unavailable'));
    renderWithProviders(<ProducerPage />);

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledTimes(1));
    const [, topicSelect, groupInput] = screen.getAllByRole('combobox');
    fireEvent.mouseDown(topicSelect.parentElement!);
    await user.click(
      await screen.findByText('order-events', { selector: '.ant-select-item-option-content' }),
    );
    await user.type(groupInput, 'order-producer');
    const search = screen.getByRole('button', { name: /搜索/ });
    await user.click(search);
    expect(await screen.findByText('producer-1')).toBeInTheDocument();

    await user.click(search);

    await waitFor(() => expect(queryProducerConnection).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(screen.queryByText('producer-1')).not.toBeInTheDocument());
    expect(screen.queryByText('生产者连接健康')).not.toBeInTheDocument();
  });

  it('ignores duplicate producer queries while the first request is pending', async () => {
    const user = userEvent.setup();
    let resolveQuery: ((value: ProducerConnectionResult) => void) | undefined;
    vi.mocked(queryProducerConnection).mockImplementation(
      () =>
        new Promise((resolve) => {
          resolveQuery = resolve;
        }),
    );
    renderWithProviders(<ProducerPage />);

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledTimes(1));
    const [, topicSelect, groupInput] = screen.getAllByRole('combobox');
    fireEvent.mouseDown(topicSelect.parentElement!);
    await user.click(
      await screen.findByText('order-events', { selector: '.ant-select-item-option-content' }),
    );
    await user.type(groupInput, 'order-producer');
    const search = screen.getByRole('button', { name: /搜索/ });
    await user.click(search);
    await waitFor(() => expect(queryProducerConnection).toHaveBeenCalledTimes(1));
    fireEvent.click(search);

    expect(queryProducerConnection).toHaveBeenCalledTimes(1);
    resolveQuery?.(producerResult([]));
    await waitFor(() => expect(search).not.toHaveClass('ant-btn-loading'));
  });

  it('discards a slow connection response after the topic changes', async () => {
    const user = userEvent.setup();
    let resolveTopicAQuery: ((value: ProducerConnectionResult) => void) | undefined;
    vi.mocked(queryProducerConnection)
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveTopicAQuery = resolve;
          }),
      )
      .mockResolvedValueOnce(
        producerResult([
          {
            clientId: 'payment-producer-1',
            clientAddr: '192.168.1.20',
            topic: 'payment-events',
            producerGroup: 'pg-payment',
            language: 'JAVA',
            versionDesc: '5.1.0',
          },
        ]),
      );
    const { container } = renderWithProviders(<ProducerPage />);

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledTimes(1));
    const [, topicSelect] = screen.getAllByRole('combobox');
    fireEvent.mouseDown(topicSelect.parentElement!);
    await user.click(
      await screen.findByText('order-events', { selector: '.ant-select-item-option-content' }),
    );
    await user.click(screen.getByRole('button', { name: /搜索/ }));
    await waitFor(() => expect(queryProducerConnection).toHaveBeenCalledTimes(1));

    // While the order-events query is still pending, switch the topic.
    fireEvent.mouseDown(topicSelect.parentElement!);
    await user.click(
      await screen.findByText('payment-events', { selector: '.ant-select-item-option-content' }),
    );

    resolveTopicAQuery?.(
      producerResult([
        {
          clientId: 'stale-producer',
          clientAddr: '192.168.1.10',
          language: 'JAVA',
          versionDesc: '5.1.0',
        },
      ]),
    );
    await waitFor(() => {
      expect(within(container).queryByText('stale-producer')).not.toBeInTheDocument();
    });
    expect(within(container).queryByText('生产者连接健康')).not.toBeInTheDocument();

    // The topic switch must also release the in-flight slot so a fresh query runs.
    await user.click(screen.getByRole('button', { name: /搜索/ }));
    await waitFor(() => {
      expect(queryProducerConnection).toHaveBeenLastCalledWith(
        'instance-1',
        'payment-events',
        undefined,
      );
    });
    expect(await screen.findByText('payment-producer-1')).toBeInTheDocument();
  });

  it('clears stale connection results when the producer group changes', async () => {
    const user = userEvent.setup();
    vi.mocked(queryProducerConnection).mockResolvedValue(
      producerResult([
        {
          clientId: 'producer-1',
          clientAddr: '192.168.1.10',
          topic: 'order-events',
          producerGroup: 'pg-order',
          language: 'JAVA',
          versionDesc: '5.1.0',
        },
      ]),
    );
    renderWithProviders(<ProducerPage />);

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledTimes(1));
    const [, topicSelect, groupInput] = screen.getAllByRole('combobox');
    fireEvent.mouseDown(topicSelect.parentElement!);
    await user.click(
      await screen.findByText('order-events', { selector: '.ant-select-item-option-content' }),
    );
    await user.type(groupInput, 'pg-order');
    await user.click(screen.getByRole('button', { name: /搜索/ }));

    expect(await screen.findByText('producer-1')).toBeInTheDocument();
    expect(await screen.findByText('生产者连接健康')).toBeInTheDocument();

    // Editing the group after a completed query is a criteria change like a topic edit:
    // the rows on screen no longer describe what the form would search for.
    await user.type(groupInput, '-v2');

    await waitFor(() => {
      expect(screen.queryByText('producer-1')).not.toBeInTheDocument();
    });
    expect(screen.queryByText('生产者连接健康')).not.toBeInTheDocument();
    expect(screen.queryByText('就绪')).not.toBeInTheDocument();
  });

  it('discards a slow connection response after the producer group changes', async () => {
    const user = userEvent.setup();
    let resolveGroupAQuery: ((value: ProducerConnectionResult) => void) | undefined;
    vi.mocked(queryProducerConnection)
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveGroupAQuery = resolve;
          }),
      )
      .mockResolvedValueOnce(
        producerResult([
          {
            clientId: 'payment-producer-1',
            clientAddr: '192.168.1.20',
            topic: 'order-events',
            producerGroup: 'pg-payment',
            language: 'JAVA',
            versionDesc: '5.1.0',
          },
        ]),
      );
    renderWithProviders(<ProducerPage />);

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledTimes(1));
    const [, topicSelect, groupInput] = screen.getAllByRole('combobox');
    fireEvent.mouseDown(topicSelect.parentElement!);
    await user.click(
      await screen.findByText('order-events', { selector: '.ant-select-item-option-content' }),
    );
    await user.type(groupInput, 'pg-order');
    await user.click(screen.getByRole('button', { name: /搜索/ }));
    await waitFor(() => expect(queryProducerConnection).toHaveBeenCalledTimes(1));

    // While the pg-order query is still pending, edit the group.
    await user.type(groupInput, '2');

    resolveGroupAQuery?.(
      producerResult([
        {
          clientId: 'stale-producer',
          clientAddr: '192.168.1.10',
          language: 'JAVA',
          versionDesc: '5.1.0',
        },
      ]),
    );
    await waitFor(() => {
      expect(screen.queryByText('stale-producer')).not.toBeInTheDocument();
    });
    expect(screen.queryByText('生产者连接健康')).not.toBeInTheDocument();

    // The group edit must also release the in-flight slot so a fresh query runs.
    await user.click(screen.getByRole('button', { name: /搜索/ }));
    await waitFor(() => {
      expect(queryProducerConnection).toHaveBeenLastCalledWith(
        'instance-1',
        'order-events',
        'pg-order2',
      );
    });
    expect(await screen.findByText('payment-producer-1')).toBeInTheDocument();
  });

  it('does not discover producer groups before a topic is selected', async () => {
    const user = userEvent.setup();
    renderWithProviders(<ProducerPage />);

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledTimes(1));
    const groupInput = screen.getAllByRole('combobox')[2];
    await user.click(groupInput);
    await user.type(groupInput, 'order');

    expect(fetchProducerGroups).not.toHaveBeenCalled();
  });

  it('keeps the picked topic and producer group when the display language changes', async () => {
    const user = userEvent.setup();
    render(
      <App>
        <LangProvider>
          <LanguageSwitch />
          <ProducerPage />
        </LangProvider>
      </App>,
    );

    await waitFor(() => expect(fetchTopicList).toHaveBeenCalledTimes(1));
    const [, topicSelect, groupInput] = screen.getAllByRole('combobox');
    fireEvent.mouseDown(topicSelect.parentElement!);
    await user.click(
      await screen.findByText('order-events', { selector: '.ant-select-item-option-content' }),
    );
    await user.type(groupInput, 'order-producer');

    // The topic-list effect re-runs on a language change (it feeds a localized error
    // message) and it used to clear both inputs on every run, so picking a language
    // silently discarded the operator's query scope.
    await user.click(screen.getByRole('button', { name: 'switch-language' }));

    expect(
      screen.getByText('order-events', { selector: '.ant-select-selection-item' }),
    ).toBeInTheDocument();
    expect(screen.getAllByRole('combobox')[2]).toHaveValue('order-producer');

    // The preserved scope is still the one the query runs with.
    await user.click(screen.getByRole('button', { name: /Search/ }));
    await waitFor(() => {
      expect(queryProducerConnection).toHaveBeenCalledWith(
        'instance-1',
        'order-events',
        'order-producer',
      );
    });
  });
});

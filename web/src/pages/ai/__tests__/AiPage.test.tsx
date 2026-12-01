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

import { beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { App } from 'antd';
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router-dom';
import { LangProvider } from '../../../i18n/LangContext';
import { LANGUAGE_STORAGE_KEY } from '../../../i18n/languagePreference';
import { attachRunStream, executeTool, listTools, openRunStream } from '../../../api/ai';
import {
  createConversation,
  getAgentCapabilities,
  getConversationTimeline,
  listConversations,
  stopRun,
} from '../../../api/aiConversations';
import type {
  AiConversationVO,
  AiTimelineVO,
  TimelineEvent,
  TimelineItem,
} from '../../../api/aiEvents';
import { listClusters, type ClusterInfo } from '../../../api/cluster';
import type { Instance } from '../../../api/instance';
import { getLlmConfig, getLlmModels, type LlmConfig } from '../../../api/llm';
import { listInstances } from '../../../services/instanceService';
import useAuthStore from '../../../stores/authStore';
import { useEngineStore } from '../../../stores/engineStore';
import AiPage from '../index';
import { COMPOSER_DRAFT_STORAGE_KEY } from '../hooks/useComposerDraft';
import HomePage from '../../home';

/**
 * The page shell, end to end: route param in, hooks wired, `ChatThread` + `Composer` out.
 *
 * The properties worth pinning here (the units live in the hook and component tests):
 * 1. a cold load of `/ai/c/{id}` renders the PERSISTED timeline, not a client-side cache;
 * 2. a send streams run_started → deltas → done and the persisted rows replace the live bubble;
 * 3. navigating away mid-run does not kill it — coming back re-attaches via `/runs/{id}/stream`
 *    with the replay cursor of what is already rendered;
 * 4. the server's 409 to a double send surfaces, and the composer never admits a second send
 *    while one is in flight;
 * 5. `rmqctlAvailable:false` renders the NEUTRAL notice (InfoBanner treatment, no yellow Alert);
 * 6. the home-page draft handoff POSTs the conversation, replace-navigates to `/ai/c/{id}`,
 *    auto-sends EXACTLY once and strips the router state so a reload cannot replay the prompt.
 */

const dataModeMocks = vi.hoisted(() => ({ useMock: false }));

vi.mock('../../../api/ai', () => ({
  AiStreamError: class AiStreamError extends Error {},
  attachRunStream: vi.fn(),
  executeTool: vi.fn(),
  listTools: vi.fn(),
  openRunStream: vi.fn(),
}));

vi.mock('../../../api/aiConversations', () => ({
  createConversation: vi.fn(),
  getAgentCapabilities: vi.fn(),
  getConversationTimeline: vi.fn(),
  listConversations: vi.fn(),
  stopRun: vi.fn(),
  // The page asks for follow-up chips once a transcript tail is idle; the suite never asserts on
  // them, so the default answer is "nothing to suggest".
  suggestFollowups: vi.fn().mockResolvedValue([]),
}));

vi.mock('../../../api/llm', () => ({
  getLlmConfig: vi.fn(),
  getLlmModels: vi.fn(),
}));

vi.mock('../../../api/cluster', () => ({
  listClusters: vi.fn(),
}));

vi.mock('../../../services/instanceService', () => ({
  listInstances: vi.fn(),
}));

vi.mock('../../../stores/dataModeStore', () => ({
  useDataModeStore: Object.assign(
    (selector: (state: typeof dataModeMocks) => unknown) => selector(dataModeMocks),
    { getState: () => dataModeMocks },
  ),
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
  Element.prototype.scrollIntoView = vi.fn();
});

/* ─── Route harness ─── */

/** Navigation controls so a test can leave a run mid-flight and come back to it. */
const NavProbe = () => {
  const navigate = useNavigate();
  return (
    <div>
      <button type="button" onClick={() => navigate('/ai')}>
        probe-bare
      </button>
      <button type="button" onClick={() => navigate('/ai/c/7')}>
        probe-conversation
      </button>
      <button type="button" onClick={() => navigate('/')}>
        probe-home
      </button>
    </div>
  );
};

/** The live location, so the replace-navigation dance is assertable from the test. */
const LocationProbe = () => {
  const location = useLocation();
  return (
    <div data-testid="probe-location">
      {JSON.stringify({ pathname: location.pathname, state: location.state })}
    </div>
  );
};

const readProbeLocation = (): { pathname: string; state: unknown } =>
  JSON.parse(screen.getByTestId('probe-location').textContent ?? '{}');

const renderRouted = (path: string, state?: unknown) =>
  render(
    <App>
      <LangProvider>
        <MemoryRouter initialEntries={[state === undefined ? path : { pathname: path, state }]}>
          <NavProbe />
          <LocationProbe />
          <Routes>
            <Route
              path="/"
              element={
                <button type="button" onClick={() => useEngineStore.getState().setEngine('qoder')}>
                  choose-qoder
                </button>
              }
            />
            <Route path="/ai" element={<AiPage />} />
            <Route path="/ai/c/:conversationId" element={<AiPage />} />
          </Routes>
        </MemoryRouter>
      </LangProvider>
    </App>,
  );

/** The harness of the pre-persistence suite: the bare `/ai` route with optional router state. */
const renderPage = (state?: unknown) => renderRouted('/ai', state);

/* ─── Fixtures ─── */

function item(seq: number, event: TimelineEvent, runId = 41): TimelineItem {
  return { id: seq, turn: 1, seq, runId, createdAt: '2026-09-20T02:12:00', event };
}

function timelinePage(
  items: TimelineItem[],
  activeRun: AiTimelineVO['activeRun'] = null,
  nextAfter: number | null = null,
): AiTimelineVO {
  return { items, nextAfter, activeRun };
}

const CONVERSATION_7: AiConversationVO = {
  id: 7,
  title: '查看集群状态',
  owner: 'admin',
  engine: 'claude-code',
  model: 'gpt-4o',
  mode: 'chat',
  lastSeq: 0,
  archived: false,
  createdAt: '2026-09-20T02:12:00',
  updatedAt: '2026-09-20T02:12:00',
};

const PLACEHOLDER = '输入你的问题或指令，例如：查看集群状态、创建 Topic、诊断消费延迟...';

/** Let the requestAnimationFrame-coalesced tick of `useAgentRun` fire (jsdom paints at ~16ms). */
async function flushFrame(): Promise<void> {
  await act(async () => {
    await new Promise((resolve) => setTimeout(resolve, 32));
  });
}

async function typeAndWaitForReady(text: string): Promise<HTMLElement> {
  const input = await screen.findByPlaceholderText(PLACEHOLDER);
  await waitFor(() => expect(getLlmModels).toHaveBeenCalled());
  fireEvent.change(input, { target: { value: text } });
  return input;
}

describe('AiPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    dataModeMocks.useMock = false;
    localStorage.clear();
    sessionStorage.clear();
    useAuthStore.setState({ user: null, userId: null, admin: null });
    useEngineStore.setState({ engine: 'claude-code' });
    vi.mocked(getLlmConfig).mockResolvedValue({
      provider: 'openai',
      apiBase: 'https://api.openai.com/v1',
      model: 'gpt-4o',
      maxTokens: 1024,
      temperature: 0.2,
      enabled: true,
      ready: true,
    });
    vi.mocked(getLlmModels).mockResolvedValue({ status: 0, data: [{ id: 'gpt-4o' }] });
    vi.mocked(getAgentCapabilities).mockResolvedValue({
      rmqctlAvailable: true,
      claudeAvailable: true,
      qoderAvailable: false,
      mcpEnabled: true,
      l3ToolsAllowed: false,
    });
    vi.mocked(getConversationTimeline).mockResolvedValue(timelinePage([]));
    vi.mocked(createConversation).mockResolvedValue(CONVERSATION_7);
    vi.mocked(listConversations).mockResolvedValue({ items: [], total: 0, page: 1, size: 20 });
    vi.mocked(stopRun).mockResolvedValue({
      id: 41,
      conversationId: 7,
      turn: 1,
      status: 'STOPPED',
      engine: 'claude-code',
      model: 'gpt-4o',
      stopReason: 'USER_STOP',
    });
    vi.mocked(listClusters).mockResolvedValue([]);
    vi.mocked(listInstances).mockResolvedValue([]);
    vi.mocked(listTools).mockResolvedValue([]);
  });

  it.each([new Error('timeline unavailable'), {}])(
    'offers recovery for a failed timeline load: %s',
    async (failure) => {
      vi.mocked(getConversationTimeline).mockRejectedValueOnce(failure);
      renderRouted('/ai/c/7');
      const alert = await screen.findByRole('alert');
      expect(alert).toHaveTextContent('会话记录加载失败');
      expect(screen.queryByTestId('ai-welcome-starters')).not.toBeInTheDocument();
      vi.mocked(getConversationTimeline).mockResolvedValue(
        timelinePage([item(1, { type: 'user', text: 'recovered transcript' })]),
      );
      await userEvent.setup().click(within(alert).getByRole('button', { name: /重\s*试/ }));
      expect(await screen.findByText('recovered transcript')).toBeInTheDocument();
      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
      expect(getConversationTimeline).toHaveBeenLastCalledWith(7, { after: 0, limit: 200 });
    },
  );

  it('rendersThePersistedTimelineOnAColdLoadTest', async () => {
    vi.mocked(getConversationTimeline).mockResolvedValue(
      timelinePage([
        item(1, { type: 'user', text: '查看集群路由' }),
        item(2, { type: 'thinking', text: '先看 topic 路由', source: 'model' }),
        item(3, { type: 'text', text: '集群当前有 2 个 broker。' }),
        item(4, { type: 'run_status', status: 'COMPLETED' }),
      ]),
    );

    renderRouted('/ai/c/7');

    expect(await screen.findByText('查看集群路由')).toBeInTheDocument();
    expect(await screen.findByText('集群当前有 2 个 broker。')).toBeInTheDocument();
    // Model reasoning comes back as a collapsed 思考过程 disclosure — NOT mislabelled as an
    // enhancement rewrite, which was the bug the source field exists to fix.
    const thinking = screen.getByTestId('ai-thinking-block');
    expect(within(thinking).getByTestId('ai-thinking-summary')).toHaveTextContent('思考过程');
    expect(getConversationTimeline).toHaveBeenCalledWith(7, { after: 0, limit: 200 });
    expect(openRunStream).not.toHaveBeenCalled();
    expect(attachRunStream).not.toHaveBeenCalled();
  });

  it('streamsRunStartedThenDeltasThenDoneAndHandsTheBubbleToHistoryTest', async () => {
    let release!: () => void;
    const held = new Promise<void>((resolve) => {
      release = resolve;
    });
    vi.mocked(openRunStream).mockImplementation(async (_cid, _request, handlers) => {
      handlers.onEvent({
        type: 'run_started',
        runId: 41,
        conversationId: 7,
        title: '打个招呼',
        turn: 1,
      });
      handlers.onEvent({ type: 'text_delta', content: '你好，' });
      handlers.onEvent({ type: 'text_delta', content: '世界' });
      await held;
      handlers.onEvent({ type: 'run_finished', runId: 41, status: 'COMPLETED', durationMs: 12 });
    });
    renderRouted('/ai/c/7');
    const input = await typeAndWaitForReady('打个招呼');

    fireEvent.keyDown(input, { key: 'Enter' });

    await waitFor(() => expect(openRunStream).toHaveBeenCalledTimes(1));
    expect(openRunStream).toHaveBeenCalledWith(
      7,
      expect.objectContaining({ message: '打个招呼', engine: 'claude-code', mode: 'chat' }),
      expect.anything(),
      expect.anything(),
    );
    // The coalesced live blocks paint, and the single button slot morphs to stop.
    expect(await screen.findByText('你好，世界')).toBeInTheDocument();
    expect(screen.getByTestId('ai-send-stop-button')).toHaveAttribute('data-state', 'stop');

    // The run finishes: the refetched persisted rows replace the live bubble in one paint.
    vi.mocked(getConversationTimeline).mockResolvedValue(
      timelinePage([
        item(1, { type: 'user', text: '打个招呼' }),
        item(2, { type: 'text', text: '你好，世界' }),
        item(3, { type: 'run_status', status: 'COMPLETED' }),
      ]),
    );
    await act(async () => {
      release();
    });

    await waitFor(() => expect(screen.getAllByText('你好，世界')).toHaveLength(1));
    expect(screen.getByTestId('ai-send-stop-button')).toHaveAttribute('data-state', 'send');
  });

  it('doesNotCountPersistedCopiesOfVisibleLiveMessagesAsUnreadTest', async () => {
    const existing = [
      { ...item(1, { type: 'user', text: 'earlier question' }, 40), turn: 1 },
      { ...item(2, { type: 'text', text: 'earlier answer' }, 40), turn: 1 },
      { ...item(3, { type: 'run_status', status: 'COMPLETED' }, 40), turn: 1 },
    ];
    vi.mocked(getConversationTimeline).mockResolvedValue(timelinePage(existing));
    let finishRun!: () => void;
    const active = new Promise<void>((resolve) => {
      finishRun = resolve;
    });
    vi.mocked(openRunStream).mockImplementation(async (_cid, _request, handlers) => {
      handlers.onEvent({
        type: 'run_started',
        runId: 41,
        conversationId: 7,
        title: 'current question',
        turn: 2,
      });
      handlers.onEvent({ type: 'text_delta', content: 'current answer' });
      await active;
      handlers.onEvent({ type: 'run_finished', runId: 41, status: 'COMPLETED', durationMs: 12 });
    });
    renderRouted('/ai/c/7');
    expect(await screen.findByText('earlier answer')).toBeInTheDocument();
    const input = await typeAndWaitForReady('current question');
    fireEvent.keyDown(input, { key: 'Enter' });
    expect(await screen.findByText('current answer')).toBeInTheDocument();
    expect(screen.getByText('current question')).toBeInTheDocument();

    // Read earlier history after both live messages have already been seen.
    const scroller = screen.getByTestId('ai-thread-scroll');
    Object.defineProperties(scroller, {
      scrollHeight: { configurable: true, value: 1000 },
      clientHeight: { configurable: true, value: 200 },
      scrollTop: { configurable: true, writable: true, value: 200 },
    });
    fireEvent.scroll(scroller);
    expect(screen.getByTestId('ai-thread-jump-to-latest')).toBeInTheDocument();
    expect(screen.queryByTestId('ai-thread-unread')).not.toBeInTheDocument();

    let finishHistory!: (page: AiTimelineVO) => void;
    vi.mocked(getConversationTimeline).mockReturnValueOnce(
      new Promise((resolve) => {
        finishHistory = resolve;
      }),
    );
    await act(async () => finishRun());
    await waitFor(() => expect(getConversationTimeline).toHaveBeenCalledTimes(2));
    expect(screen.queryByTestId('ai-thread-unread')).not.toBeInTheDocument();
    await act(async () =>
      finishHistory(
        timelinePage([
          ...existing,
          { ...item(4, { type: 'user', text: 'current question' }), turn: 2 },
          { ...item(5, { type: 'text', text: 'current answer' }), turn: 2 },
          { ...item(6, { type: 'run_status', status: 'COMPLETED' }), turn: 2 },
        ]),
      ),
    );
    await waitFor(() => expect(screen.getAllByText('current answer')).toHaveLength(1));
    expect(screen.getAllByText('current question')).toHaveLength(1);
    expect(screen.getByTestId('ai-send-stop-button')).toHaveAttribute('data-state', 'send');
    expect(screen.queryByTestId('ai-thread-unread')).not.toBeInTheDocument();
  });

  it('attachesToTheStillRunningRunAfterNavigatingAwayAndBackTest', async () => {
    const user = userEvent.setup();
    vi.mocked(openRunStream).mockImplementation(
      (_cid, _request, handlers, signal) =>
        new Promise<void>((resolve) => {
          handlers.onEvent({
            type: 'run_started',
            runId: 41,
            conversationId: 7,
            title: 'long question',
            turn: 1,
          });
          handlers.onEvent({ type: 'text_delta', content: 'streaming answer' });
          if (signal) signal.addEventListener('abort', () => resolve());
          else resolve();
        }),
    );
    vi.mocked(attachRunStream).mockResolvedValue(undefined);
    renderRouted('/ai/c/7');
    const input = await typeAndWaitForReady('long question');

    fireEvent.keyDown(input, { key: 'Enter' });
    await waitFor(() =>
      expect(screen.getByTestId('ai-send-stop-button')).toHaveAttribute('data-state', 'stop'),
    );

    // Leaving aborts OUR reader only; the run keeps generating server-side.
    await user.click(screen.getByRole('button', { name: 'probe-bare' }));
    await waitFor(() => expect(readProbeLocation().pathname).toBe('/ai'));
    expect(screen.getByTestId('ai-send-stop-button')).toHaveAttribute('data-state', 'send');

    // Coming back, the timeline reports the active run and the page re-attaches with the replay
    // cursor of what is already persisted (seq 2), so nothing renders twice.
    vi.mocked(getConversationTimeline).mockResolvedValue(
      timelinePage(
        [item(1, { type: 'user', text: 'long question' }), item(2, { type: 'text', text: '…' })],
        { id: 41, status: 'RUNNING' },
      ),
    );
    await user.click(screen.getByRole('button', { name: 'probe-conversation' }));

    await waitFor(() => expect(attachRunStream).toHaveBeenCalledTimes(1));
    expect(attachRunStream).toHaveBeenCalledWith(41, 2, expect.anything(), expect.anything());
    // The attach stream resolving while the run is STILL active must not loop.
    await flushFrame();
    await waitFor(() =>
      expect(getConversationTimeline).toHaveBeenCalledWith(7, {
        after: 0,
        limit: 200,
      }),
    );
    expect(attachRunStream).toHaveBeenCalledTimes(1);
  });

  it.each(['unchanged', 'typed', 'cleared', 'template'])(
    'preservesNewerDraftAfterConversationCreationFailsTest: %s',
    async (edit) => {
      let rejectCreation!: (error: Error) => void;
      vi.mocked(createConversation).mockReturnValueOnce(
        new Promise<AiConversationVO>((_resolve, reject) => {
          rejectCreation = reject;
        }),
      );
      const user = userEvent.setup({ pointerEventsCheck: 0 });
      renderPage();
      const input = await typeAndWaitForReady('original question');
      await user.click(screen.getByTestId('ai-send-stop-button'));
      await waitFor(() => expect(createConversation).toHaveBeenCalledTimes(1));
      expect(input).toHaveValue('');

      let expected = 'original question';
      if (edit === 'typed' || edit === 'cleared') {
        await user.type(input, 'new unsent draft');
        expected = 'new unsent draft';
        if (edit === 'cleared') {
          await user.clear(input);
          expected = '';
        }
      } else if (edit === 'template') {
        await user.click(screen.getByRole('button', { name: '模板' }));
        const dialog = await screen.findByRole('dialog', { name: 'Prompt 模板' });
        await user.click(within(dialog).getAllByRole('button', { name: /使\s*用/ })[0]);
        expected = (input as HTMLTextAreaElement).value;
        expect(expected).toContain('请诊断当前 RocketMQ 实例中的消费延迟问题');
      }

      await act(async () => rejectCreation(new Error('conversation creation failed')));
      expect(await screen.findByText('conversation creation failed')).toBeInTheDocument();
      expect(input).toHaveValue(expected);
      expect(sessionStorage.getItem(COMPOSER_DRAFT_STORAGE_KEY)).toBe(expected || null);
      expect(readProbeLocation().pathname).toBe('/ai');
      expect(openRunStream).not.toHaveBeenCalled();
    },
  );

  it('surfacesTheServerRejectionOfADoubleSendTest', async () => {
    vi.mocked(openRunStream).mockRejectedValue(
      Object.assign(new Error('该会话已有正在进行的回答'), {
        name: 'AiStreamError',
        code: 'ai.run.in_flight',
        status: 409,
      }),
    );
    renderRouted('/ai/c/7');
    const input = await typeAndWaitForReady('第二次发送');

    fireEvent.keyDown(input, { key: 'Enter' });

    expect(await screen.findByTestId('ai-run-error')).toHaveTextContent('该会话已有正在进行的回答');
    // The button slot is back to send: a failed send is not a run in flight.
    await waitFor(() =>
      expect(screen.getByTestId('ai-send-stop-button')).toHaveAttribute('data-state', 'send'),
    );
  });

  it('doesNotAdmitASecondSendWhileOneIsInFlightTest', async () => {
    vi.mocked(openRunStream).mockReturnValue(new Promise(() => {}));
    renderRouted('/ai/c/7');
    const input = await typeAndWaitForReady('检查集群状态');

    await act(async () => {
      input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
      input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    });

    expect(openRunStream).toHaveBeenCalledTimes(1);
    expect(screen.getByTestId('ai-send-stop-button')).toHaveAttribute('data-state', 'stop');
  });

  it('rendersTheNeutralNoticeWhenRmqctlIsUnavailableTest', async () => {
    vi.mocked(getAgentCapabilities).mockResolvedValue({
      rmqctlAvailable: false,
      claudeAvailable: true,
      qoderAvailable: false,
      mcpEnabled: true,
      l3ToolsAllowed: false,
    });

    renderPage();

    const banner = await screen.findByTestId('ai-rmqctl-unavailable-banner');
    expect(banner).toHaveTextContent('Agent 工具通道不可用');
    // A missing capability is a persistent statement about the runtime, not a semantic warning:
    // the neutral InfoBanner treatment, never a coloured antd Alert.
    expect(banner.closest('.ant-alert')).toBeNull();
    expect(document.querySelector('.ant-alert-warning')).toBeNull();
  });

  it('homeModelRemainsSelectableAfterCatalogLoadTest', async () => {
    vi.mocked(getLlmConfig).mockResolvedValue({
      provider: 'tongyi',
      engine: 'http',
      apiBase: 'https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1',
      model: 'qwen-plus',
      maxTokens: 1024,
      temperature: 0.2,
      enabled: true,
      ready: true,
    });
    let resolveModels!: (models: Awaited<ReturnType<typeof getLlmModels>>) => void;
    // Home fetches its catalog too: answer the first call so the home list renders,
    // then hold the AI page's call open until the handoff model must survive it.
    vi.mocked(getLlmModels)
      .mockResolvedValueOnce({ status: 0, source: 'provider', data: [{ id: 'qwen4-max' }] })
      .mockReturnValue(
        new Promise((resolve) => {
          resolveModels = resolve;
        }),
      );
    vi.mocked(openRunStream).mockResolvedValue(undefined);
    useEngineStore.setState({ engine: 'http' });
    const user = userEvent.setup();
    render(
      <App>
        <LangProvider>
          <MemoryRouter initialEntries={['/']}>
            <LocationProbe />
            <Routes>
              <Route path="/" element={<HomePage />} />
              <Route path="/ai" element={<AiPage />} />
              <Route path="/ai/c/:conversationId" element={<AiPage />} />
            </Routes>
          </MemoryRouter>
        </LangProvider>
      </App>,
    );

    await screen.findByText('qwen4-max');
    const homeSelector = screen.getByRole('combobox', { name: '模型名称' });
    await user.click(homeSelector);
    // Home appends the configured model after its fixed list; use the real
    // selector's upward navigation from the selected first option to reach it.
    fireEvent.keyDown(homeSelector, { key: 'ArrowUp', code: 'ArrowUp', keyCode: 38, which: 38 });
    await user.click(
      await screen.findByText('qwen-plus', { selector: '.ant-select-item-option-content span' }),
    );
    await waitFor(() => expect(homeSelector.closest('.ant-select')).toHaveTextContent('qwen-plus'));
    await user.type(
      screen.getByPlaceholderText('向 RocketMQ Bot 提问，全程加密、安全、可信'),
      '查看集群状态{Enter}',
    );
    await waitFor(() => expect(readProbeLocation().pathname).toBe('/ai/c/7'));
    await waitFor(() => expect(getLlmModels).toHaveBeenCalled());

    // The saved-provider service test permits qwen-plus, while its actual Tongyi
    // catalog contains these twelve IDs rather than the configured model.
    await act(async () =>
      resolveModels({
        status: 0,
        source: 'builtin',
        data: [
          'qwen3.8-max',
          'qwen3.7-max',
          'qwen3.7-plus',
          'gpt-5',
          'gpt-5.1',
          'claude-fable-5',
          'claude-opus-5',
          'claude-sonnet-5',
          'deepseek-v4-pro',
          'deepseek-v4-flash',
          'MiniMax-M2.5',
          'glm-5.2',
        ].map((id) => ({ id })),
      }),
    );
    await waitFor(() => expect(openRunStream).toHaveBeenCalledTimes(1));
    expect(openRunStream).toHaveBeenCalledWith(
      7,
      expect.objectContaining({ model: 'qwen-plus' }),
      expect.anything(),
      expect.anything(),
    );
    const selector = screen.getByRole('combobox', { name: '模型名称' });
    await user.click(selector);
    await user.click(
      await screen.findByText('qwen3.8-max', { selector: '.ant-select-item-option-content span' }),
    );
    await user.click(selector);
    await user.click(
      await screen.findByText('qwen-plus', { selector: '.ant-select-item-option-content span' }),
    );
    expect(selector.closest('.ant-select')).toHaveTextContent('qwen-plus');
    expect(openRunStream).toHaveBeenCalledTimes(1);
  });

  it('handsOffTheHomePageDraftIntoANewConversationAndAutoSendsItExactlyOnceTest', async () => {
    vi.mocked(openRunStream).mockResolvedValue(undefined);

    renderPage({
      prompt: '检查集群状态',
      mode: 'diagnose',
      enhance: true,
      engine: 'qoder',
      model: 'qwen3.8-max',
      instanceId: 'rmq-instance-1',
    });

    // The conversation is created server-side, pinned to the instance and mode of the draft.
    await waitFor(() => expect(createConversation).toHaveBeenCalledTimes(1));
    expect(createConversation).toHaveBeenCalledWith({
      instanceId: 'rmq-instance-1',
      mode: 'diagnose',
    });

    // The route moved to the deep link and the draft auto-sent — once, on the resolved id.
    await waitFor(() => expect(openRunStream).toHaveBeenCalledTimes(1));
    expect(openRunStream).toHaveBeenCalledWith(
      7,
      expect.objectContaining({
        message: '检查集群状态',
        mode: 'diagnose',
        enhance: true,
        engine: 'qoder',
        model: 'qwen3.8-max',
      }),
      expect.anything(),
      expect.anything(),
    );
    expect(useEngineStore.getState().engine).toBe('qoder');

    // The replace-navigation dance ends with the draft stripped from the history entry, so a
    // reload of /ai/c/7 cannot replay (and re-send) the prompt.
    await waitFor(() => {
      const probe = readProbeLocation();
      expect(probe.pathname).toBe('/ai/c/7');
      expect(probe.state).toBeNull();
    });
    expect(openRunStream).toHaveBeenCalledTimes(1);
  });

  it('opensTheHistoryDrawerOnceForTheHistoryRouteIntentTest', async () => {
    renderPage({ historyIntent: 'open' });

    const drawer = await screen.findByRole('dialog', { name: 'AI 对话历史' });
    expect(within(drawer).getByText('暂无会话')).toBeInTheDocument();
    await waitFor(() => expect(readProbeLocation().state).toBeNull());
    expect(openRunStream).not.toHaveBeenCalled();
  });

  it('navigatesToTheDeepLinkWhenAConversationIsPickedFromHistoryTest', async () => {
    const user = userEvent.setup();
    vi.mocked(listConversations).mockResolvedValue({
      items: [
        {
          id: 9,
          title: '历史会话',
          engine: 'claude-code',
          model: 'gpt-4o',
          mode: 'chat',
          updatedAt: '2026-09-20T02:12:00',
          createdAt: '2026-09-20T02:12:00',
        },
      ],
      total: 1,
      page: 1,
      size: 20,
    });
    renderPage();

    await user.click(await screen.findByRole('button', { name: 'AI 对话历史' }));
    const drawer = await screen.findByRole('dialog', { name: 'AI 对话历史' });
    await user.click(within(drawer).getByTestId('ai-conversation-link-9'));

    await waitFor(() => expect(readProbeLocation().pathname).toBe('/ai/c/9'));
    await waitFor(() =>
      expect(getConversationTimeline).toHaveBeenCalledWith(9, { after: 0, limit: 200 }),
    );
    expect(openRunStream).not.toHaveBeenCalled();
  });

  it('preservesTheNewEnginePreferenceWhenAnUnmountedRuntimeLoadCompletesTest', async () => {
    let resolveConfig!: (value: LlmConfig) => void;
    vi.mocked(getLlmConfig).mockReturnValueOnce(
      new Promise<LlmConfig>((resolve) => {
        resolveConfig = resolve;
      }),
    );
    const user = userEvent.setup();
    renderPage();
    expect(getLlmConfig).toHaveBeenCalledTimes(1);

    await user.click(screen.getByRole('button', { name: 'probe-home' }));
    expect(readProbeLocation().pathname).toBe('/');
    await user.click(screen.getByRole('button', { name: 'choose-qoder' }));

    await act(async () => {
      resolveConfig({
        provider: 'openai',
        engine: 'http',
        apiBase: 'https://example.invalid',
        model: 'gpt-test',
        maxTokens: 1024,
        temperature: 0,
        enabled: true,
        ready: true,
      });
    });

    expect(useEngineStore.getState().engine).toBe('qoder');
    expect(JSON.parse(localStorage.getItem('rocketmq-studio-agent-engine')!)).toMatchObject({
      state: { engine: 'qoder' },
    });
    expect(getLlmModels).not.toHaveBeenCalled();
  });

  it.each([
    { fromHome: false, lang: 'zh', title: 'AI 对话历史' },
    { fromHome: true, lang: 'zh', title: 'AI 对话历史' },
    { fromHome: false, lang: 'en', title: 'AI conversation history' },
    { fromHome: true, lang: 'en', title: 'AI conversation history' },
  ])(
    'doesNotLoadRealConversationHistoryInMockModeTest ($lang, route intent: $fromHome)',
    async ({ fromHome, lang, title }) => {
      dataModeMocks.useMock = true;
      localStorage.setItem(LANGUAGE_STORAGE_KEY, lang);
      vi.mocked(listConversations).mockResolvedValue({
        items: [CONVERSATION_7],
        total: 1,
        page: 1,
        size: 20,
      });
      renderPage(fromHome ? { historyIntent: 'open' } : undefined);
      if (!fromHome) {
        await userEvent.setup().click(screen.getByRole('button', { name: title }));
      }
      const dialog = await screen.findByRole('dialog', { name: title });
      await act(async () => {});

      expect(listConversations).not.toHaveBeenCalled();
      expect(within(dialog).queryByTestId('ai-conversation-link-7')).not.toBeInTheDocument();
      expect(within(dialog).queryByTestId('ai-conversation-page-delete')).not.toBeInTheDocument();
      expect(within(dialog).getByTestId('ai-mock-history-disabled')).toHaveTextContent(
        lang === 'zh'
          ? 'Mock 模式不加载或修改已保存的 AI 会话，请切换到真实数据模式后使用。'
          : 'Saved AI conversations are not loaded or changed in mock mode; switch to real data mode to use them.',
      );
    },
  );

  it('doesNotReadOrAttachARealConversationDeepLinkInMockModeTest', async () => {
    dataModeMocks.useMock = true;
    vi.mocked(getConversationTimeline).mockResolvedValue(
      timelinePage([item(1, { type: 'text', text: 'real conversation content' })], {
        id: 41,
        status: 'RUNNING',
      }),
    );
    vi.mocked(attachRunStream).mockReturnValue(new Promise(() => {}));
    renderRouted('/ai/c/7');
    await screen.findByTestId('ai-mock-disabled');
    await act(async () => {});

    expect.soft(getConversationTimeline).not.toHaveBeenCalled();
    expect.soft(attachRunStream).not.toHaveBeenCalled();
    expect(screen.queryByText('real conversation content')).not.toBeInTheDocument();
    expect(screen.getByTestId('ai-send-stop-button')).toHaveAttribute('data-state', 'send');
    expect(stopRun).not.toHaveBeenCalled();
  });

  it.each(['/ai', '/ai/c/7'])(
    'keepsTheHomeDraftWithoutCreatingARealConversationInMockModeTest (%s)',
    async (path) => {
      dataModeMocks.useMock = true;
      renderRouted(path, { prompt: 'Keep this mock draft', mode: 'diagnose', enhance: true });
      await waitFor(() => expect(readProbeLocation().state).toBeNull());

      expect.soft(createConversation).not.toHaveBeenCalled();
      expect.soft(listInstances).not.toHaveBeenCalled();
      expect.soft(openRunStream).not.toHaveBeenCalled();
      expect.soft(readProbeLocation().pathname).toBe(path);
      expect(screen.getByPlaceholderText(PLACEHOLDER)).toHaveValue('Keep this mock draft');
      expect(sessionStorage.getItem(COMPOSER_DRAFT_STORAGE_KEY)).toBe('Keep this mock draft');
    },
  );

  it('onlySendsTheRetainedMockDraftAfterManualSubmitInRealModeTest', async () => {
    dataModeMocks.useMock = true;
    const view = renderPage({ prompt: 'Submit this after switching to real mode' });
    await waitFor(() => expect(readProbeLocation().state).toBeNull());
    expect(createConversation).not.toHaveBeenCalled();
    view.unmount();

    // MainLayout changes modes with a full reload. The draft survives it locally, but its
    // consumed route state must not silently turn that reload into a live backend operation.
    dataModeMocks.useMock = false;
    vi.mocked(openRunStream).mockReturnValue(new Promise(() => {}));
    renderPage();
    await waitFor(() => expect(getLlmModels).toHaveBeenCalled());
    const input = screen.getByPlaceholderText(PLACEHOLDER);
    expect(input).toHaveValue('Submit this after switching to real mode');
    expect(createConversation).not.toHaveBeenCalled();
    expect(openRunStream).not.toHaveBeenCalled();

    fireEvent.keyDown(input, { key: 'Enter' });
    await waitFor(() => expect(openRunStream).toHaveBeenCalledTimes(1));
    expect(createConversation).toHaveBeenCalledTimes(1);
    expect(vi.mocked(openRunStream).mock.calls[0][1].message).toBe(
      'Submit this after switching to real mode',
    );
  });

  it('doesNotLoadTheLlmRuntimeInMockModeAndDisablesTheComposerTest', async () => {
    dataModeMocks.useMock = true;
    const user = userEvent.setup();
    renderPage();

    expect(await screen.findByTestId('ai-mock-disabled')).toHaveTextContent(
      'Mock 模式已禁用 AI Provider 调用',
    );
    expect(getLlmConfig).not.toHaveBeenCalled();
    expect(getLlmModels).not.toHaveBeenCalled();
    expect(getAgentCapabilities).not.toHaveBeenCalled();
    expect(screen.getByTestId('ai-send-stop-button')).toBeDisabled();

    await user.click(screen.getByRole('button', { name: '工具' }));
    await waitFor(() => expect(listClusters).not.toHaveBeenCalled());
    expect(listInstances).not.toHaveBeenCalled();
    expect(listTools).not.toHaveBeenCalled();
  });

  it('degradesForReaderAccountsWithoutLoadingModelConfigurationTest', async () => {
    useAuthStore.setState({ user: 'reader', userId: 9, admin: false });
    renderPage();

    await waitFor(() => {
      expect(getLlmConfig).not.toHaveBeenCalled();
      expect(getLlmModels).not.toHaveBeenCalled();
    });
    // Nothing ready → no send; the composer says so instead of pretending.
    expect(screen.getByTestId('ai-send-stop-button')).toBeDisabled();
  });

  it.each([new Error('runtime unavailable'), {}])(
    'offers recovery for a failed LLM runtime load: %s',
    async (failure) => {
      vi.mocked(getLlmConfig).mockRejectedValueOnce(failure);
      renderPage();

      const alert = await screen.findByRole('alert');
      expect(alert).toHaveTextContent('AI 配置加载失败');
      // The runtime never loaded, so nothing can be sent. The failure used to be a transient toast
      // only, which left the composer looking like a page whose provider was never configured —
      // a dead send button with nothing on the page to act on.
      expect(screen.getByTestId('ai-send-stop-button')).toBeDisabled();

      await userEvent.setup().click(within(alert).getByRole('button', { name: /重\s*试/ }));

      await waitFor(() => expect(screen.queryByRole('alert')).not.toBeInTheDocument());
      expect(getLlmConfig).toHaveBeenCalledTimes(2);
      expect(getLlmModels).toHaveBeenCalledTimes(1);
    },
  );

  it('appliesABuiltinPromptTemplateWithItsModeAndEnhancementSettingTest', async () => {
    vi.mocked(openRunStream).mockResolvedValue(undefined);
    const user = userEvent.setup();
    renderPage();
    const input = await typeAndWaitForReady('');

    await user.click(screen.getByRole('button', { name: '模板' }));
    const dialog = await screen.findByRole('dialog', { name: 'Prompt 模板' });
    expect(within(dialog).getByText('消费延迟诊断')).toBeInTheDocument();
    // antd 对纯两字中文按钮自动插空格（「使 用」），用正则容错
    await user.click(within(dialog).getAllByRole('button', { name: /使\s*用/ })[0]);

    expect((input as HTMLTextAreaElement).value).toContain(
      '请诊断当前 RocketMQ 实例中的消费延迟问题',
    );
    expect(screen.getAllByTitle('对话模式')[0]).toHaveTextContent('诊断');
    // The enhance toggle uses the home page's active style (soft purple fill, not a border).
    expect(screen.getByTitle('发送前增强 Prompt')).toHaveStyle({ background: '#f9f0ff' });

    // Sending from the bare route creates the conversation first and auto-sends on the new id.
    fireEvent.keyDown(input, { key: 'Enter' });
    await waitFor(() => expect(createConversation).toHaveBeenCalledTimes(1));
    await waitFor(() =>
      expect(openRunStream).toHaveBeenCalledWith(
        7,
        expect.objectContaining({
          message: expect.stringContaining('请诊断当前 RocketMQ 实例中的消费延迟问题'),
          mode: 'diagnose',
          enhance: true,
        }),
        expect.anything(),
        expect.anything(),
      ),
    );
  });

  it('opensTheToolPlaygroundLoadsTheCatalogAndExecutesAToolTest', async () => {
    const user = userEvent.setup();
    vi.mocked(listClusters).mockResolvedValue([
      { id: 'physical-cluster-a', name: 'Physical Cluster A' } as ClusterInfo,
    ]);
    vi.mocked(listInstances).mockResolvedValue([
      {
        id: 17,
        name: 'studio-instance-a',
        endpoint: 'nameserver-a:9876',
      } as Instance,
    ]);
    vi.mocked(listTools).mockResolvedValue([
      {
        name: 'rmq.instance.capabilities',
        description: 'Describe instance capabilities.',
        parameters: {
          type: 'object',
          required: ['instanceId'],
          properties: { instanceId: { type: 'string' } },
        },
        riskLevel: 'L1',
        permission: 'cluster:read',
      },
    ]);
    vi.mocked(executeTool).mockResolvedValue({
      instanceId: 'studio-instance-a',
      capabilities: ['GRPC'],
    });
    renderPage();
    await waitFor(() => expect(getLlmModels).toHaveBeenCalled());

    await user.click(screen.getByRole('button', { name: '工具' }));
    const dialog = await screen.findByRole('dialog', { name: 'AI 工具' });
    await waitFor(() => expect(listInstances).toHaveBeenCalledTimes(1));
    expect(listClusters).not.toHaveBeenCalled();
    await waitFor(() => expect(listTools).toHaveBeenCalledWith('studio-instance-a'));
    expect(within(dialog).getByText('rmq.instance.capabilities')).toBeInTheDocument();
    expect(within(dialog).getByText('L1')).toBeInTheDocument();

    const toolInput = within(dialog).getByRole('textbox', { name: '工具参数 JSON' });
    expect(toolInput).toHaveValue('{\n  "instanceId": "studio-instance-a"\n}');
    await user.click(within(dialog).getByRole('button', { name: /执\s*行/ }));

    await waitFor(() =>
      expect(executeTool).toHaveBeenCalledWith(
        'rmq.instance.capabilities',
        { instanceId: 'studio-instance-a' },
        'studio-instance-a',
      ),
    );
    expect(await within(dialog).findByTestId('tool-result')).toHaveTextContent('"GRPC"');
  });

  it('rejectsToolInputThatIsNotAJsonObjectTest', async () => {
    const user = userEvent.setup();
    vi.mocked(listClusters).mockResolvedValue([
      { id: 'physical-cluster-a', name: 'Physical Cluster A' } as ClusterInfo,
    ]);
    vi.mocked(listInstances).mockResolvedValue([
      {
        id: 17,
        name: 'studio-instance-a',
        endpoint: 'nameserver-a:9876',
      } as Instance,
    ]);
    vi.mocked(listTools).mockResolvedValue([
      { name: 'rmq.topic.list', description: 'List topics.', parameters: {} },
    ]);
    renderPage();
    await waitFor(() => expect(getLlmModels).toHaveBeenCalled());

    await user.click(screen.getByRole('button', { name: '工具' }));
    const dialog = await screen.findByRole('dialog', { name: 'AI 工具' });
    const toolInput = await within(dialog).findByRole('textbox', { name: '工具参数 JSON' });
    fireEvent.change(toolInput, { target: { value: '[]' } });
    await user.click(within(dialog).getByRole('button', { name: /执\s*行/ }));

    expect(await screen.findByText('工具参数必须是有效的 JSON 对象')).toBeInTheDocument();
    expect(executeTool).not.toHaveBeenCalled();
  });

  it('doesNotSendWhileAnInputMethodCompositionIsBeingConfirmedTest', async () => {
    renderRouted('/ai/c/7');
    const input = await typeAndWaitForReady('检查集群状态');

    fireEvent.keyDown(input, { key: 'Enter', isComposing: true });

    expect(openRunStream).not.toHaveBeenCalled();
    expect((input as HTMLTextAreaElement).value).toBe('检查集群状态');
  });
});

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
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { App } from 'antd';
import { LangProvider } from '../../../i18n/LangContext';
import { LANGUAGE_STORAGE_KEY } from '../../../i18n/languagePreference';
import HomePage from '../index';

const navigateMock = vi.hoisted(() => vi.fn());
const llmApiMocks = vi.hoisted(() => ({
  getLlmConfig: vi.fn(),
  getLlmModels: vi.fn(),
}));

vi.mock('react-router-dom', () => ({
  useNavigate: () => navigateMock,
}));

vi.mock('../../../api/llm', () => llmApiMocks);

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

const FETCHED_MODELS = [
  'qwen4-max',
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
];

beforeEach(() => {
  vi.clearAllMocks();
  llmApiMocks.getLlmConfig.mockResolvedValue({
    provider: 'tongyi',
    apiBase: 'https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1',
    model: 'qwen4-max',
    maxTokens: 4096,
    temperature: 0.7,
    enabled: true,
    ready: true,
  });
  llmApiMocks.getLlmModels.mockResolvedValue({
    status: 0,
    source: 'provider',
    data: FETCHED_MODELS.map((id) => ({ id })),
  });
});

const renderHome = () =>
  render(
    <App>
      <LangProvider>
        <HomePage />
      </LangProvider>
    </App>,
  );

describe('HomePage LLM models', () => {
  const openModelSelector = async (
    container: HTMLElement,
    user: ReturnType<typeof userEvent.setup>,
  ) => {
    const selector = container.querySelector('.model-selector .ant-select-selector');
    expect(selector).not.toBeNull();
    await user.click(selector as Element);
  };

  const optionTexts = () =>
    Array.from(document.querySelectorAll('.ant-select-item-option')).map(
      (el) => el.textContent ?? '',
    );

  it('shows the fetched model list with qwen4-max selected', async () => {
    renderHome();

    expect(await screen.findByText('qwen4-max')).toBeInTheDocument();
    expect(llmApiMocks.getLlmModels).toHaveBeenCalled();
  });

  it('prefers the fetched catalog over the built-in home list', async () => {
    llmApiMocks.getLlmModels.mockResolvedValue({
      status: 0,
      source: 'provider',
      data: [{ id: 'qwen4-max' }, { id: 'gateway-only-model' }],
    });
    const user = userEvent.setup();
    const { container } = renderHome();
    await screen.findByText('qwen4-max');

    await openModelSelector(container, user);

    await waitFor(() =>
      expect(optionTexts().some((text) => text.includes('gateway-only-model'))).toBe(true),
    );
    expect(optionTexts().some((text) => text.includes('glm-5.2'))).toBe(false);
  });

  it('falls back to the home list when the model fetch fails', async () => {
    llmApiMocks.getLlmModels.mockRejectedValue(new Error('gateway down'));
    const user = userEvent.setup();
    const { container } = renderHome();
    await screen.findByText('qwen4-max');

    await openModelSelector(container, user);

    await waitFor(() => expect(optionTexts().some((text) => text.includes('glm-5.2'))).toBe(true));
  });

  it('selects the configured model when the recommended one is absent from the catalog', async () => {
    llmApiMocks.getLlmConfig.mockResolvedValue({
      provider: 'deepseek',
      apiBase: 'https://api.deepseek.com/v1',
      model: 'deepseek-v4-flash',
      maxTokens: 4096,
      temperature: 0.7,
      enabled: true,
      ready: true,
    });
    llmApiMocks.getLlmModels.mockResolvedValue({
      status: 0,
      source: 'provider',
      data: [{ id: 'deepseek-v4-pro' }, { id: 'deepseek-v4-flash' }],
    });
    const user = userEvent.setup();
    renderHome();
    await screen.findByText('deepseek-v4-flash');

    await user.type(
      screen.getByPlaceholderText('向 RocketMQ Bot 提问，全程加密、安全、可信'),
      '查看集群状态{enter}',
    );

    await waitFor(() => {
      expect(navigateMock).toHaveBeenCalledWith('/ai', {
        state: expect.objectContaining({ model: 'deepseek-v4-flash' }),
      });
    });
  });

  it('defaults to the recommended model even when another model is saved', async () => {
    llmApiMocks.getLlmConfig.mockResolvedValue({
      provider: 'deepseek',
      apiBase: 'https://api.deepseek.com/v1',
      model: 'deepseek-v4-flash',
      maxTokens: 4096,
      temperature: 0.7,
      enabled: true,
      ready: true,
    });
    const user = userEvent.setup();
    renderHome();
    await screen.findByText('qwen4-max');

    await user.type(
      screen.getByPlaceholderText('向 RocketMQ Bot 提问，全程加密、安全、可信'),
      '查看集群状态{enter}',
    );

    await waitFor(() => {
      expect(navigateMock).toHaveBeenCalledWith('/ai', {
        state: expect.objectContaining({ model: 'qwen4-max' }),
      });
    });
  });

  it('keeps the recommended badge on qwen4-max when another model is saved', async () => {
    llmApiMocks.getLlmConfig.mockResolvedValue({
      provider: 'tongyi',
      apiBase: 'https://dashscope.aliyuncs.com/compatible-mode/v1',
      model: 'qwen3.7-max',
      maxTokens: 4096,
      temperature: 0.7,
      enabled: true,
      ready: true,
    });
    const user = userEvent.setup();
    const { container } = renderHome();
    await screen.findByText('qwen4-max');

    const selector = container.querySelector('.model-selector .ant-select-selector');
    expect(selector).not.toBeNull();
    await user.click(selector as Element);

    const optionText = (model: string) =>
      Array.from(document.querySelectorAll('.ant-select-item-option'))
        .map((el) => el.textContent ?? '')
        .find((text) => text.includes(model));

    await waitFor(() => expect(optionText('qwen3.7-max')).toBeDefined());
    expect(optionText('qwen4-max')).toContain('推荐');
    expect(optionText('qwen3.7-max')).not.toContain('推荐');
  });

  it('does not fetch LLM config in Mock mode', async () => {
    const { useDataModeStore } = await import('../../../stores/dataModeStore');
    useDataModeStore.getState().toggle();

    renderHome();

    expect(llmApiMocks.getLlmConfig).not.toHaveBeenCalled();
    expect(llmApiMocks.getLlmModels).not.toHaveBeenCalled();
    expect(await screen.findByText('qwen4-max')).toBeInTheDocument();

    useDataModeStore.getState().toggle();
  });

  it('submits the selected model and engine to the AI page', async () => {
    const user = userEvent.setup();
    renderHome();
    await screen.findByText('qwen4-max');

    await user.type(
      screen.getByPlaceholderText('向 RocketMQ Bot 提问，全程加密、安全、可信'),
      '查看集群状态{enter}',
    );

    await waitFor(() => {
      expect(navigateMock).toHaveBeenCalledWith('/ai', {
        state: {
          prompt: '查看集群状态',
          model: 'qwen4-max',
          engine: 'claude-code',
          mode: 'chat',
        },
      });
    });
  });

  it('does not submit while an input method composition is being confirmed', async () => {
    renderHome();
    await screen.findByText('qwen4-max');
    const input = screen.getByPlaceholderText('向 RocketMQ Bot 提问，全程加密、安全、可信');

    fireEvent.change(input, { target: { value: '查看集群状态' } });
    fireEvent.keyDown(input, { key: 'Enter', isComposing: true });

    expect(navigateMock).not.toHaveBeenCalled();
  });

  it('opens the AI page with history intent from the accessible history action', async () => {
    const user = userEvent.setup();
    renderHome();
    await screen.findByText('qwen4-max');

    const historyButton = screen.getByRole('button', { name: 'AI 对话历史' });
    expect(historyButton).toHaveAttribute('type', 'button');
    expect(historyButton).toHaveAttribute('title', 'AI 对话历史');

    await user.click(historyButton);

    expect(navigateMock).toHaveBeenCalledWith('/ai', {
      state: { historyIntent: 'open' },
    });
  });

  it('supports keyboard activation for the history action', async () => {
    const user = userEvent.setup();
    renderHome();
    await screen.findByText('qwen4-max');

    screen.getByRole('button', { name: 'AI 对话历史' }).focus();
    await user.keyboard('{Enter}');

    expect(navigateMock).toHaveBeenCalledWith('/ai', {
      state: { historyIntent: 'open' },
    });
  });

  it('says the assistant configuration could not be loaded instead of leaving the input dead', async () => {
    llmApiMocks.getLlmConfig.mockRejectedValueOnce(new Error('offline'));
    const user = userEvent.setup();
    renderHome();

    // The composer only explains a missing configuration when it has one, so a failed load
    // would otherwise leave the box disabled with no reason and no way to retry.
    expect(await screen.findByText('加载AI配置失败')).toBeInTheDocument();
    const input = screen.getByPlaceholderText('向 RocketMQ Bot 提问，全程加密、安全、可信');
    await user.type(input, '查看集群状态{enter}');
    expect(navigateMock).not.toHaveBeenCalled();

    await user.click(screen.getByRole('button', { name: /重\s*试/ }));

    await waitFor(() => expect(llmApiMocks.getLlmConfig).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(screen.queryByText('加载AI配置失败')).not.toBeInTheDocument());
    expect(await screen.findByTestId('ai-provider-status')).toBeInTheDocument();

    await user.clear(input);
    await user.type(input, '查看集群状态{enter}');
    await waitFor(() => {
      expect(navigateMock).toHaveBeenCalledWith('/ai', {
        state: expect.objectContaining({ prompt: '查看集群状态' }),
      });
    });
  });
});

describe('HomePage footer', () => {
  it('renders the build version in the selected language', async () => {
    localStorage.setItem(LANGUAGE_STORAGE_KEY, 'en');
    try {
      renderHome();
      await screen.findByText('qwen3.8-max');

      const versionLine = screen.getByText(/Version \d{4}-\d{2}-\d{2} \d{2}:\d{2} build\(/u);
      expect(versionLine.textContent ?? '').not.toMatch(/[\u4e00-\u9fff]/u);
    } finally {
      localStorage.removeItem(LANGUAGE_STORAGE_KEY);
    }
  });

  it('links to RocketMQ documentation and community pages', () => {
    renderHome();

    const docsLink = screen.getByRole('link', { name: '文档中心' });
    expect(docsLink).toHaveAttribute('href', 'https://rocketmq.apache.org/docs/');
    expect(docsLink).toHaveAttribute('target', '_blank');
    expect(docsLink).toHaveAttribute('rel', 'noopener noreferrer');

    const communityLink = screen.getByRole('link', { name: 'RocketMQ 社区' });
    expect(communityLink).toHaveAttribute('href', 'https://rocketmq.apache.org/');
    expect(communityLink).toHaveAttribute('target', '_blank');
    expect(communityLink).toHaveAttribute('rel', 'noopener noreferrer');
  });
});

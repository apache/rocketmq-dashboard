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

import axios from 'axios';
import { message } from 'antd';
import { clearAuthSession, currentSessionEpoch } from '../stores/authStorage';
import { API_BASE_URL } from '../config';

const SUCCESS_BUSINESS_CODES = new Set([0, 200]);
const PUBLIC_AUTH_PATHS = new Set(['/auth/login', '/auth/status']);

interface BusinessResponse {
  code?: unknown;
  message?: unknown;
}

function isBusinessResponse(data: unknown): data is BusinessResponse {
  return typeof data === 'object' && data !== null;
}

/**
 * A `responseType: 'blob'` request hands its error body back as a Blob, so the envelope is opaque
 * to {@link getBusinessError}. The export endpoints answer their refusals with the same JSON
 * envelope as everything else (e.g. "Audit log export exceeds the maximum of 10000 records"), and
 * without this the caller surfaces axios's transport text instead.
 */
async function getBusinessErrorFromBlob(data: unknown): Promise<string | null> {
  if (typeof Blob === 'undefined' || !(data instanceof Blob)) {
    return null;
  }
  try {
    return getBusinessError(JSON.parse(await data.text()));
  } catch {
    return null;
  }
}

function getBusinessError(data: unknown): string | null {
  if (!isBusinessResponse(data) || data.code === undefined) {
    return null;
  }
  if (typeof data.code === 'number' && SUCCESS_BUSINESS_CODES.has(data.code)) {
    return null;
  }
  if (typeof data.code !== 'number' && !('message' in data) && !('data' in data)) {
    return null;
  }
  return typeof data.message === 'string' && data.message.trim() ? data.message : '请求失败';
}

const CORS_REJECTION_HINT =
  '请求被服务端 CORS 策略拒绝（Invalid CORS request）：当前访问地址不在后端白名单，请检查部署的 STUDIO_CORS_ALLOWED_ORIGINS 配置';

/**
 * Spring CORS rejects non-whitelisted origins with 403 and a plain-text body (often
 * unreadable in the browser), while every application-level 403 carries the JSON
 * business envelope — a 403 without that envelope is a CORS rejection.
 */
function isCorsRejection(error: unknown): boolean {
  if (!axios.isAxiosError(error) || error.response?.status !== 403) {
    return false;
  }
  const data = error.response.data;
  if (data === undefined || data === null || data === '') {
    return true;
  }
  return typeof data === 'string' && /cors/i.test(data);
}

function isPublicAuthRequest(url?: string): boolean {
  if (!url) return false;
  try {
    const requestPath = new URL(url, window.location.origin).pathname;
    const apiBasePath = new URL(API_BASE_URL, window.location.origin).pathname;
    const relativePath = requestPath.startsWith(`${apiBasePath}/`)
      ? requestPath.slice(apiBasePath.length)
      : requestPath;
    return PUBLIC_AUTH_PATHS.has(relativePath);
  } catch {
    return false;
  }
}

export function handleSessionUnauthorized(requestEpoch?: number): void {
  if (requestEpoch !== undefined && requestEpoch !== currentSessionEpoch()) {
    // The 401 belongs to a login that has since been replaced; leave the current
    // session and its redirect alone.
    return;
  }
  clearAuthSession();
  // Carry the page the operator was on so the login flow can return to it after
  // re-authenticating; an expired session while already on /login must not self-reference.
  const current = `${window.location.pathname}${window.location.search}`;
  const target =
    current && current !== '/login' ? `/login?redirect=${encodeURIComponent(current)}` : '/login';
  window.location.href = target;
}

const client = axios.create({
  baseURL: API_BASE_URL,
  timeout: 30000,
  withCredentials: true,
});

// Record the login each request belongs to so the response interceptor can tell a
// late 401 from an earlier login apart from the current session expiring.
client.interceptors.request.use((config) => {
  Object.assign(config, { sessionEpoch: currentSessionEpoch() });
  return config;
});

// Response interceptor: check business code and handle 401
client.interceptors.response.use(
  (response) => {
    const errorMessage = getBusinessError(response.data);
    if (errorMessage) {
      message.error(errorMessage);
      const notified = new Error(errorMessage) as Error & { notified?: boolean };
      notified.notified = true;
      return Promise.reject(notified);
    }
    return response;
  },
  async (error) => {
    if (error.response?.status === 401 && !isPublicAuthRequest(error.config?.url)) {
      const requestEpoch = (error.config as { sessionEpoch?: number } | undefined)?.sessionEpoch;
      handleSessionUnauthorized(requestEpoch);
      return Promise.reject(error);
    }
    if (isCorsRejection(error)) {
      message.error(CORS_REJECTION_HINT);
      if (error instanceof Error) {
        error.message = CORS_REJECTION_HINT;
      }
      return Promise.reject(error);
    }
    const errorMessage =
      getBusinessError(error.response?.data) ??
      (await getBusinessErrorFromBlob(error.response?.data));
    if (errorMessage) {
      message.error(errorMessage);
      if (error instanceof Error) {
        error.message = errorMessage;
      }
    }
    return Promise.reject(error);
  },
);

export default client;

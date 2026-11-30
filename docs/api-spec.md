<!--
请更新 docs/api-spec.md 接口文档，基于以下数据源：
1. 读取 web/src/mock/ 下所有 .ts 文件，提取每个文件的 interface/type 定义和 mock 数据的字段、类型、示例值
2. 读取 web/src/pages/ 下所有页面组件，提取：
   - Table columns 定义（title、dataIndex、render 函数）
   - 表单字段（Form.Item 的 name、label、component、validation）
   - 过滤/搜索参数
   - CRUD 操作（按钮、modal、调用逻辑）
   - 分页配置（pageSize、showSizeChanger）
3. 读取 web/src/api/ 下所有 API 客户端文件，提取已有的 endpoint URL 和参数
4. 读取 web/src/constants/ 下的枚举映射（如 TOPIC_TYPE_MAP、STATUS_MAP）
5. 将以上信息整合为 GET+POST 风格 API 文档，每个接口包含：
   - HTTP Method + Path
   - Query Parameters / Path Parameters / Request Body（字段、类型、必填、说明）
   - Response data 字段定义（字段、类型、说明、示例值）
   - 枚举值在附录 A 统一列出
6. 保持接口速查表与实际接口数量一致
7. 如果前端新增了页面或 mock 数据，在对应模块章节下新增接口
8. 如果前端删除了页面或字段，同步移除对应接口或字段
-->

# RocketMQ Studio API 接口规范

> 本文档基于前端页面所需展示的全部数据和格式编写，用于指导后端 Java 代码开发。
>
> Base URL: `/api`
> Content-Type: `application/json`
> 浏览器认证方式: `HttpOnly` 会话 Cookie。自动化 API 客户端可在登录时显式请求 bearer token，后续使用 `Authorization: Bearer <token>`。

## 接口设计风格

本项目采用 **GET + POST** 风格（非完整 RESTful），具体规则如下：

- **GET** 用于所有查询/读取操作
- **POST** 用于所有写入/操作类接口（创建、更新、删除、重启等）
- URL 路径使用动词标识操作类型：`/create`、`/update`、`/delete`、`/toggle`、`/restart`、`/cleanup` 等
- POST 操作如需定位特定资源，在 **Request Body** 中传递 `id` 或 `name`（不放在 URL 路径中）
- GET 操作仍使用 Path Params 标识资源（如 `GET /api/topics/:name/routes`）
- **唯一例外**：`PATCH /api/ai/conversations/:id`（AI 会话重命名 / 归档）是全仓第一个也是唯一一个 `PATCH`，刻意偏离本文档的 GET + POST 风格，理由与等价的 POST 改法见 §15.4。`DELETE` **不算**偏离——仓库已有 `DELETE /api/proxies/addresses` 与 `DELETE /api/alert-silences/:id` 两处先例。

## 接口速查

| # | Method | Path | 说明 |
|---|--------|------|------|
| 1 | POST | `/api/auth/login` | 登录 |
| 2 | POST | `/api/auth/logout` | 登出 |
| 3 | GET | `/api/dashboard` | 面板数据（统计 + 集群概览） |
| 4 | GET | `/api/instances` | 实例列表 |
| 5 | POST | `/api/instances/create` | 创建实例 |
| 6 | POST | `/api/instances/update` | 更新实例 |
| 7 | POST | `/api/instances/delete` | 删除实例 |
| 8 | GET | `/api/clusters` | 集群列表 |
| 9 | GET | `/api/clusters/:id` | 集群详情 |
| 10 | POST | `/api/clusters/config/update` | 更新集群配置 |
| 11 | POST | `/api/clusters/:clusterId/brokers/:name/restart` | 重启 Broker |
| 12 | POST | `/api/nameservers/create` | 创建 NameServer |
| 13 | POST | `/api/nameservers/update` | 更新 NameServer |
| 14 | POST | `/api/nameservers/restart` | 重启 NameServer |
| 15 | POST | `/api/nameservers/upgrade` | 升级 NameServer |
| 16 | POST | `/api/nameservers/delete` | 删除 NameServer |
| 17 | POST | `/api/proxies/restart` | 重启 Proxy |
| 18 | GET | `/api/k8s-certs` | K8s 证书列表 |
| 19 | POST | `/api/k8s-certs/create` | 添加证书 |
| 20 | POST | `/api/k8s-certs/update` | 更新证书 |
| 21 | POST | `/api/k8s-certs/delete` | 删除证书 |
| 22 | GET | `/api/topics` | Topic 列表 |
| 23 | POST | `/api/topics/create` | 创建 Topic |
| 24 | POST | `/api/topics/update` | 更新 Topic |
| 25 | POST | `/api/topics/delete` | 删除 Topic |
| 26 | GET | `/api/topics/:name/routes` | Topic 路由 |
| 27 | GET | `/api/topics/:name/consumers` | Topic 消费者 |
| 28 | POST | `/api/topics/send` | 发送消息到 Topic |
| 29 | GET | `/api/groups` | 消费组列表 |
| 30 | GET | `/api/groups/:name` | 消费组详情 |
| 31 | GET | `/api/groups/:name/progress` | 消费进度 |
| 32 | GET | `/api/groups/:name/subscriptions` | 订阅详情 |
| 33 | POST | `/api/groups/create` | 创建消费组 |
| 34 | POST | `/api/groups/delete` | 删除消费组 |
| 35 | POST | `/api/groups/reset-offset` | 重置位点 |
| 36 | POST | `/api/groups/import` | 导入配置 |
| 37 | GET | `/api/groups/export` | 导出配置 |
| 38 | GET | `/api/acl/rules` | ACL 规则列表 |
| 39 | POST | `/api/acl/rules/create` | 创建 ACL 规则 |
| 40 | POST | `/api/acl/rules/delete` | 删除 ACL 规则 |
| 41 | GET | `/api/acl/users` | ACL 用户列表 |
| 42 | POST | `/api/acl/users/create` | 创建 ACL 用户 |
| 43 | POST | `/api/acl/users/delete` | 删除 ACL 用户 |
| 44 | GET | `/api/messages` | 消息查询 |
| 45 | GET | `/api/messages/page` | 分页消息查询 |
| 46 | GET | `/api/messages/:msgId/trace` | 按消息 ID 查询轨迹 |
| 47 | GET | `/api/messages/trace-by-key` | 按业务 Key 查询轨迹 |
| 48 | GET | `/api/messages/queues` | Topic 队列位点范围 |
| 49 | GET | `/api/messages/queue-message` | 按队列位点读取消息 |
| 50 | POST | `/api/messages/direct-consume` | 指定客户端直接消费消息 |
| 51 | GET | `/api/dlq` | 死信队列列表 |
| 52 | POST | `/api/dlq/resend` | 重发死信 |
| 53 | GET | `/api/clients` | 客户端连接列表 |
| 54 | GET | `/api/producer/groups` | Producer Group 候选列表 |
| 55 | GET | `/api/producer/connection` | Producer 连接详情 |
| 56 | GET | `/api/alert-rules` | 告警规则列表 |
| 57 | POST | `/api/alert-rules/create` | 创建告警规则 |
| 58 | POST | `/api/alert-rules/update` | 更新告警规则 |
| 59 | POST | `/api/alert-rules/toggle` | 切换启用状态 |
| 60 | POST | `/api/alert-rules/delete` | 删除告警规则 |
| 61 | GET | `/api/system-alerts` | 系统告警列表 |
| 62 | POST | `/api/system-alerts/acknowledge` | 确认告警 |
| 63 | POST | `/api/system-alerts/clear-acknowledged` | 清除已确认告警 |
| 64 | GET | `/api/audit-logs` | 审计日志列表 |
| 65 | GET | `/api/audit-logs/filter-options` | 审计日志筛选项 |
| 66 | GET | `/api/audit-logs/export` | 导出审计日志 |
| 67 | POST | `/api/audit-logs/cleanup` | 清理审计日志 |
| 68 | GET | `/api/settings/general` | 获取通用设置 |
| 69 | POST | `/api/settings/general/save` | 保存通用设置 |
| 70 | GET | `/api/settings/datasources` | 数据源选择器列表（未分页） |
| 71 | GET | `/api/settings/datasources/page` | 分页数据源列表 |
| 72 | POST | `/api/settings/datasources/create` | 创建数据源 |
| 73 | POST | `/api/settings/datasources/update` | 更新数据源 |
| 74 | POST | `/api/settings/datasources/delete` | 删除数据源 |
| 75 | POST | `/api/settings/datasources/test` | 测试数据源连接 |
| 76 | POST | `/api/ai/conversations` | 创建 AI 会话 |
| 77 | GET | `/api/ai/conversations` | AI 会话列表（分页） |
| 78 | GET | `/api/ai/conversations/:id` | AI 会话详情 |
| 79 | PATCH | `/api/ai/conversations/:id` | 重命名 / 归档 AI 会话 |
| 80 | DELETE | `/api/ai/conversations/:id` | 删除 AI 会话 |
| 81 | GET | `/api/ai/conversations/:id/events` | AI 会话时间线（游标分页） |
| 82 | POST | `/api/ai/conversations/:id/messages` | 发送消息并流式返回（SSE） |
| 83 | GET | `/api/ai/runs/:runId/stream` | 重连进行中的 AI 任务（SSE） |
| 84 | POST | `/api/ai/runs/:runId/stop` | 停止 AI 任务 |
| 85 | GET | `/api/ai/agent-capabilities` | Agent 运行时能力探测 |
| 86 | GET | `/api/ai/conversations/:id/rmqctl-config` | 外部 Agent 的 rmqctl MCP 配置片段 |
| 87 | GET | `/api/ai/tools` | 可用工具列表 |
| 88 | POST | `/api/ai/tools/:name/execute` | 执行只读 AI 工具 |
| 89 | POST | `/api/metrics/query` | 查询监控指标数据 |
| 90 | GET | `/api/acl/cluster-config` | 集群 ACL 配置概要（存储级） |
| 91 | POST | `/api/acl/plain-access-config` | 创建/更新 Plain Access 账号 |
| 92 | GET | `/api/acl/users/:id/credentials` | 查看单个用户明文凭证 |
| 93 | GET | `/api/metrics/grafana/dashboards` | Grafana 看板列表 |
| 94 | GET | `/api/metrics/grafana/dashboards/:uid` | Grafana 看板 JSON 模型 |
| 95 | GET | `/api/metrics/grafana/dashboards/:uid/export` | 导出单个 Grafana 看板 JSON |
| 96 | GET | `/api/metrics/grafana/dashboards/export` | 打包导出全部 Grafana 看板 |
| 97 | GET | `/api/instances/:instanceId/capabilities` | 实例能力契约 |
| 98 | GET | `/api/topics/page` | Topic 分页列表 |
| 99 | GET | `/api/dlq/:groupName/messages` | 死信消息明细分页 |
| 100 | POST | `/api/dlq/resend-selected` | 重发选中的死信消息 |
| 101 | GET | `/api/dlq/export` | 导出死信消息（JSON） |
| 102 | GET | `/api/dlq/export-excel` | 导出死信消息（Excel） |
| 103 | GET | `/api/proxies` | Proxy 列表（集群登记视图） |
| 104 | GET | `/api/proxies/topology` | Proxy 拓扑与实时探活 |
| 105 | POST | `/api/proxies/addresses` | 添加 Proxy 地址 |
| 106 | DELETE | `/api/proxies/addresses` | 删除 Proxy 地址 |
| 107 | POST | `/api/proxies/config/reload` | 热更新 Proxy 配置 |
| 108 | GET | `/api/groups/page` | 消费组分页列表 |
| 109 | GET | `/api/groups/:name/settings` | 消费组运行时设置 |
| 110 | POST | `/api/groups/settings` | 更新消费组运行时设置 |
| 111 | GET | `/api/groups/:name/refresh` | 刷新单个消费组 |
| 112 | GET | `/api/groups/:name/instances/:clientId/stack` | 消费者线程栈 |
| 113 | POST | `/api/groups/reset-offset/preview` | 预览重置消费位点 |
| 114 | GET | `/api/liteTopic/list` | LiteTopic 会话列表 |
| 115 | GET | `/api/liteTopic/session/:sessionId` | LiteTopic 会话详情 |
| 116 | POST | `/api/liteTopic/extendTTL` | 调整 LiteTopic TTL |
| 117 | GET | `/api/liteTopic/quota` | LiteTopic 配额 |
| 118 | GET | `/api/liteTopic/capability` | LiteTopic 能力检查 |
| 119 | GET | `/api/auth/status` | 登录策略与当前用户 |
| 120 | POST | `/api/auth/password` | 修改当前用户密码 |
| 121 | POST | `/api/ai/conversations/:id/followups` | AI 追问建议（一次小补全；无内容或失败返回空数组） |
| 122 | POST | `/api/studio-users/sessions/revoke-all` | 注销其他账号的全部有效会话 |
| 123 | DELETE | `/api/studio-users/sessions/:sessionId` | 注销单条会话 |
| 124 | POST | `/api/studio-users/:userId/role` | 修改账号的管理员角色 |
| 125 | DELETE | `/api/studio-users/:userId` | 删除账号及其全部会话 |
| 126 | GET | `/api/studio-users/login-lockouts` | 登录锁定快照 |
| 127 | GET | `/api/clusters/registry` | 主机注册表集群列表 |
| 128 | POST | `/api/clusters/test-connection` | 测试集群连接 |
| 129 | POST | `/api/clusters/config/preview` | 预览集群配置变更 |
| 130 | GET | `/api/clusters/:id/broker-config-diff` | 检查 Broker 配置漂移 |
| 131 | GET | `/api/nameservers` | NameServer 注册表列表 |
| 132 | POST | `/api/nameservers/registry/create` | 创建 NameServer 注册项 |
| 133 | POST | `/api/nameservers/registry/update` | 更新 NameServer 注册项 |
| 134 | POST | `/api/nameservers/registry/delete` | 删除 NameServer 注册项 |
| 135 | GET | `/api/query-history/messages` | 消息查询历史 |
| 136 | GET | `/api/query-history/traces` | 轨迹查询历史 |
| 137 | GET | `/api/query-history/summary` | 查询历史汇总 |
| 138 | GET | `/api/query-history/messages/:id/results` | 回放消息查询结果 |
| 139 | GET | `/api/alert-rules/page` | 分页获取告警规则 |
| 140 | GET | `/api/alert-rules/runtime` | 告警规则运行时状态 |
| 141 | GET | `/api/alert-rules/export` | 导出告警规则（YAML） |
| 142 | GET | `/api/alert-rules/transfer` | 导出告警规则（传输格式） |
| 143 | POST | `/api/alert-rules/test` | 测试告警规则 |
| 144 | POST | `/api/alert-rules/bulk-toggle` | 批量切换告警规则启用状态 |
| 145 | POST | `/api/alert-rules/bulk-delete` | 批量删除告警规则 |
| 146 | POST | `/api/alert-rules/import` | 导入告警规则 |
| 147 | GET | `/api/system-alerts/page` | 分页获取系统告警 |
| 148 | GET | `/api/system-alerts/:id/related` | 获取关联告警 |
| 149 | GET | `/api/system-alerts/:id/deliveries` | 获取告警的通知投递记录 |
| 150 | GET | `/api/system-alerts/deliveries/page` | 分页获取通知投递记录 |
| 151 | POST | `/api/system-alerts/deliveries/:deliveryId/retry` | 重试单条失败投递 |
| 152 | POST | `/api/system-alerts/deliveries/retry` | 批量重试失败投递 |
| 153 | GET | `/api/native-alert-metrics` | 原生告警指标目录 |
| 154 | GET | `/api/alert-collector-status` | 指标采集器状态 |
| 155 | GET | `/api/alert-silences` | 静默窗口列表 |
| 156 | GET | `/api/alert-silences/page` | 分页获取静默窗口列表 |
| 157 | POST | `/api/alert-silences` | 创建静默窗口 |
| 158 | DELETE | `/api/alert-silences/:id` | 删除静默窗口 |
| 159 | GET | `/api/alert-rules/assets` | 告警规则资产清单 |
| 160 | GET | `/api/alert-rules/assets/:name` | 告警规则资产 YAML |
| 161 | GET | `/api/alert-rules/assets/:name/export` | 导出告警规则资产 |
| 162 | POST | `/api/ai/runs/:runId/speed` | 上报生成速度 |
| 163 | GET | `/api/metrics/profiles` | 指标画像列表 |
| 164 | POST | `/api/metrics/query/datasource` | 按数据源查询指标数据 |
| 165 | GET | `/api/studio-users` | 分页获取账号列表 |
| 166 | POST | `/api/studio-users` | 创建账号 |
| 167 | POST | `/api/studio-users/:userId/status` | 启用/禁用账号 |
| 168 | POST | `/api/studio-users/:userId/password` | 重置账号密码 |
| 169 | GET | `/api/studio-users/sessions/overview` | 会话概览 |
| 170 | GET | `/api/studio-users/:userId/sessions` | 获取账号的活跃会话 |
| 171 | GET | `/api/cloud-credentials` | 分页获取云凭证列表 |
| 172 | GET | `/api/cloud-credentials/export` | 导出云凭证列表（CSV） |
| 173 | POST | `/api/cloud-credentials/create` | 创建云凭证 |
| 174 | POST | `/api/cloud-credentials/update` | 更新云凭证 |
| 175 | POST | `/api/cloud-credentials/delete` | 删除云凭证 |
| 176 | GET | `/api/cloud-credentials/:id/credentials` | 查看云凭证密钥 |
| 177 | GET | `/api/llm/config` | 获取 LLM 配置 |
| 178 | POST | `/api/llm/config` | 保存 LLM 配置 |
| 179 | POST | `/api/llm/config/test` | 测试 LLM 配置 |
| 180 | GET | `/api/llm/models` | 获取可用模型列表 |
| 181 | GET | `/api/ops/homePage` | 获取运维配置概览 |
| 182 | POST | `/api/ops/updateNameSvrAddr` | 更新当前 NameServer |
| 183 | POST | `/api/ops/addNameSvrAddr` | 新增 NameServer 地址 |
| 184 | POST | `/api/ops/deleteNameSvrAddr` | 删除 NameServer 地址 |
| 185 | POST | `/api/ops/updateIsVIPChannel` | 更新 VIP 通道设置 |
| 186 | POST | `/api/ops/updateUseTLS` | 更新 TLS 设置 |
| 187 | GET | `/api/cloud/aliyun/regions` | 获取阿里云区域列表 |
| 188 | GET | `/api/cloud/aliyun/instances` | 获取阿里云实例选项 |
| 189 | GET | `/api/cloud/tencent/regions` | 获取腾讯云区域列表 |
| 190 | GET | `/api/cloud/tencent/instances` | 获取腾讯云实例选项 |

## 通用响应格式

所有接口统一返回以下 JSON 结构：

```json
{
  "code": 200,
  "message": "success",
  "data": {}
}
```

兼容接口 `GET /api/producer/connection` 直接返回 `ProducerConnectionResult`，
不使用上述 `Result.data` 包装；详见 10.3。

| 字段 | 类型 | 说明 |
|------|------|------|
| `code` | `int` | 200 表示成功，与 HTTP 状态码对齐 |
| `message` | `string` | 提示信息 |
| `data` | `any` | 响应数据 |

**错误码规范：**

| 错误码 | 含义 | 场景 |
|--------|------|------|
| `200` | 成功 | 正常响应 |
| `400` | 参数错误 | 请求参数缺失或格式错误 |
| `401` | 未认证 | Token 过期或缺失 |
| `403` | 无权限 | 无权访问该资源 |
| `404` | 不存在 | 资源未找到 |
| `409` | 冲突 | 与资源当前状态冲突，如会话已有进行中的 Run、停止的不是当前 Run（见 15.7 / 15.9） |
| `500` | 服务器异常 | 未预期的内部错误 |

---

## 1. 认证 Auth

### 1.1 登录

```
POST /api/auth/login
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `username` | `string` | 是 | 用户名 |
| `password` | `string` | 是 | 密码 |

**可选 Request Header：**

| Header | 值 | 说明 |
|--------|----|------|
| `X-RocketMQ-Studio-Session-Delivery` | `bearer` | 仅供非浏览器 API 客户端使用。响应 `data.token` 返回 bearer token，且不设置 Cookie。省略时使用 `HttpOnly` 会话 Cookie，响应不包含 token。 |

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `token` | `string` | 仅当请求 `X-RocketMQ-Studio-Session-Delivery: bearer` 时返回的会话 token |
| `expiresIn` | `number` | 过期时间（秒） |
| `user` | `object` | 用户信息 |
| `user.userId` | `number` | 用户 ID（数据库主键）。配置引导用户（未落库）登录时为空 |
| `user.username` | `string` | 用户名 |
| `user.admin` | `boolean` | 是否管理员 |

启用 `studio.auth.login-required` 后，非管理员会话为只读角色。GET、HEAD
和只读查询接口可访问；创建、更新、删除、重启、发送消息等写操作要求
`user.admin=true`，否则返回 HTTP 403。登录、登出、CORS 预检及明确的只读
POST 查询不受管理员限制。

### 1.2 登出

```
POST /api/auth/logout
```

**Response `data`:** `null`

### 1.3 获取登录策略与当前用户

```
GET /api/auth/status
```

无需认证即可调用：未登录时 `authenticated` 为 `false`、`user` 为 `null`，调用方据此决定是否显示登录页。

**Response `data`:** `AuthStatus`

| 字段 | 类型 | 说明 |
|------|------|------|
| `loginRequired` | `boolean` | 是否要求登录：`studio.auth.login-required` 或通用设置中的开关任一开启即为 `true` |
| `authenticated` | `boolean` | 当前会话是否已认证 |
| `user` | `object \| null` | 已认证时的用户信息，否则为 `null` |
| `user.userId` | `number` | 用户 ID（数据库主键）；配置引导用户（未落库）为空 |
| `user.username` | `string` | 用户名 |
| `user.admin` | `boolean` | 是否管理员 |

响应带 `Cache-Control: no-store`。

### 1.4 修改当前用户密码

```
POST /api/auth/password
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `currentPassword` | `string` | 是 | 当前密码 |
| `newPassword` | `string` | 是 | 新密码，长度 8–256 |

**Response `data`:** `null`

需要已认证会话（否则返回 `401`）；用户管理未初始化时返回 `503`。修改成功后该用户的全部会话都会被
吊销（包括发起请求的会话），后续请求返回 `401`，需要重新登录。

---

## 2. 监控面板 Dashboard

### 2.1 获取面板数据（统计 + 集群概览）

```
GET /api/dashboard
```

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `stats` | `DashboardStats` | 面板统计数据 |
| `clusters` | `ClusterOverview[]` | 集群概览列表 |

**DashboardStats 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `totalClusters` | `number` | 集群总数 |
| `healthyClusters` | `number` | 健康集群数 |
| `totalBrokers` | `number` | Broker 总数（≥ 0） |
| `totalProxies` | `number` | Proxy 总数（≥ 0） |
| `totalNameServers` | `number` | NameServer 总数（≥ 0） |
| `totalTopics` | `number` | Topic 总数 |
| `totalConsumerGroups` | `number` | 消费组总数 |
| `totalMessagesToday` | `number` | 今日消息总量 |
| `messagesPerSecond` | `number` | 每秒消息数 |
| `tpsIn` | `number` | 入站 TPS |
| `tpsOut` | `number` | 出站 TPS |

**ClusterOverview 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `string` | 集群 ID |
| `name` | `string` | 集群名称 |
| `type` | `string` | 集群类型，枚举: `V4_DIRECT` / `V5_PROXY_LOCAL` / `V5_PROXY_CLUSTER` |
| `status` | `string` | 状态: `healthy` / `warning` / `error` / `offline` |
| `brokers` | `number` | Broker 数量（≥ 0） |
| `proxies` | `number` | Proxy 数量（≥ 0，不会为负数） |
| `topics` | `number` | Topic 数量 |
| `groups` | `number` | 消费组数量 |
| `tpsIn` | `number` | 入站 TPS |
| `tpsOut` | `number` | 出站 TPS |
| `version` | `string` | RocketMQ 版本号 |
| `throughput` | `number[]` | TPS 趋势数据（12 个采样点） |

**示例：**

```json
{
  "stats": {
    "totalClusters": 2,
    "healthyClusters": 2,
    "totalBrokers": 12,
    "totalProxies": 5,
    "totalNameServers": 5,
    "totalTopics": 304,
    "totalConsumerGroups": 152,
    "totalMessagesToday": 18420000,
    "messagesPerSecond": 85800,
    "tpsIn": 85800,
    "tpsOut": 222400
  },
  "clusters": [
    {
      "id": "cluster-prod",
      "name": "rocketmq-prod",
      "type": "V5_PROXY_CLUSTER",
      "status": "healthy",
      "brokers": 8,
      "proxies": 3,
      "topics": 256,
      "groups": 128,
      "tpsIn": 78000,
      "tpsOut": 203600,
      "version": "5.2.0",
      "throughput": [62000, 68000, 74000, 71000, 78000, 82000, 79000, 85000, 81000, 78000, 76000, 80000]
    }
  ]
}
```

---

## 3. 实例管理 Instances

### 3.1 获取实例列表

```
GET /api/instances?type={type}&search={keyword}&withCounts={withCounts}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `type` | `string` | 否 | 按类型过滤: `CLOUD` / `PROXY_LOCAL` / `PROXY_CLUSTER` / `DIRECT` |
| `search` | `string` | 否 | 按名称或地址搜索 |
| `withCounts` | `boolean` | 否 | 默认 `false`。为 `true` 时逐实例解析 Topic / 消费组数量；云厂商走远程 OpenAPI（每实例两次调用），十几实例量级耗时秒级，只需要实例名的调用方（如实例选择器）不要开启 |

**Response `data`:** `Instance[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `number` | 实例 ID |
| `name` | `string` | 实例名称 |
| `remark` | `string` | 备注 |
| `type` | `string` | 接入类型: `CLOUD` / `PROXY_LOCAL` / `PROXY_CLUSTER` / `DIRECT` |
| `endpoint` | `string` | 接入地址 |
| `topicCount` | `number` | Topic 数量；未请求 `withCounts` 或解析失败时为 `0` |
| `consumerGroupCount` | `number` | 消费组数量；未请求 `withCounts` 或解析失败时为 `0` |
| `resourceCountsAvailable` | `boolean` | 上面两个计数是否可信；`false` 表示未请求或解析失败，此时不应把 `0` 当成真实数量 |
| `gmtCreate` | `string` | 创建时间 |
| `gmtModified` | `string` | 更新时间 |

### 3.2 创建实例

```
POST /api/instances/create
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `name` | `string` | 是 | 实例名称 |
| `type` | `string` | 是 | Apache 实例使用 `PROXY_LOCAL` / `PROXY_CLUSTER` / `DIRECT`；`CLOUD` 仅用于云厂商代管的实例，手工创建会被拒绝 |
| `endpoint` | `string` | 是 | 接入地址 |

**Response `data`:** `Instance`

### 3.3 更新实例

```
POST /api/instances/update
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `string` | 是 | 实例 ID |
| `name` | `string` | 是 | 实例名称 |
| `type` | `string` | 是 | `PROXY_LOCAL` / `PROXY_CLUSTER` / `DIRECT`；`CLOUD` 仅用于云厂商代管的实例 |
| `endpoint` | `string` | 是 | 接入地址 |

**Response `data`:** `Instance`

### 3.4 删除实例

```
POST /api/instances/delete
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `string` | 是 | 实例 ID |

**Response `data`:** `null`

### 3.5 获取实例能力契约

```
GET /api/instances/{instanceId}/capabilities
```

**Path Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 实例 ID（全局唯一字符串） |

**Response `data`:** `InstanceCapabilities`

| 字段 | 类型 | 说明 |
|------|------|------|
| `instanceId` | `string` | 实例 ID |
| `vendor` | `string` | 厂商: `APACHE` / `ALIYUN` / `TENCENT` |
| `accessType` | `string` | 接入类型: `PROXY_LOCAL` / `PROXY_CLUSTER` / `DIRECT` 等 |
| `capabilities` | `string[]` | 能力列表: `TOPIC_MANAGEMENT` / `CONSUMER_GROUP_MANAGEMENT` / `MESSAGE_QUERY` / `MESSAGE_TRACE` / `ACL_MANAGEMENT` / `DLQ_MANAGEMENT` |

### 3.6 批量删除实例

```
POST /api/instances/delete-batch
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `ids` | `string[]` | 是 | 要删除的实例标识；服务端会去除空白项并对重复标识去重 |

**Response `data`:** `BatchDeleteResult`

| 字段 | 类型 | 说明 |
|------|------|------|
| `deleted` | `number` | 成功删除的实例数量 |
| `failed` | `string[]` | 未删除条目的标识及失败原因；单个失败不会阻止其他条目继续处理 |

### 3.7 导入云实例

```
POST /api/instances/import-cloud
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `vendor` | `string` | 是 | 云厂商：`ALIYUN` 或 `TENCENT` |
| `credentialId` | `number` | 是 | 已保存的对应厂商云凭证 ID |

**Response `data`:** `CloudImportResult`

| 字段 | 类型 | 说明 |
|------|------|------|
| `discovered` | `number` | 云目录中发现的实例数 |
| `imported` | `number` | 成功创建的实例数 |
| `skipped` | `number` | 已存在而跳过的实例数 |
| `failed` | `string[]` | 失败详情；只保留有界数量的明细 |
| `failedCount` | `number` | 失败总数，可能大于 `failed.length` |
| `failureDetailsTruncated` | `boolean` | 是否因明细上限省略了部分失败信息 |

云目录、区域或单个实例失败会汇总到响应中，不会回滚已经成功导入的实例。

---

## 4. 集群管理 Cluster / NameServer / Proxy

> 前端在同一个页面展示，因此 API 合并在此章节。

### 4.1 获取集群列表

```
GET /api/clusters
```

**Response `data`:** `ClusterInfo[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `string` | 集群 ID |
| `name` | `string` | 集群名称 |
| `nsClusterName` | `string` | NameServer 集群名 |
| `type` | `string` | 集群类型，枚举: `V5_PROXY_CLUSTER` |
| `endpoint` | `string` | NameServer 地址，如 `10.101.2.1:9876` |
| `status` | `string` | 状态: `healthy` / `warning` / `error` / `offline` |
| `version` | `string` | 版本号 |
| `brokers` | `BrokerInfo[]` | Broker 节点列表 |
| `proxies` | `ProxyInfo[]` | Proxy 节点列表 |
| `nameServers` | `NameServerInfo[]` | NameServer 节点列表 |
| `config` | `ClusterConfig` | 集群配置 |
| `tpsHistory` | `number[]` | TPS 历史数据 |

#### BrokerInfo

| 字段 | 类型 | 说明 |
|------|------|------|
| `name` | `string` | Broker 名称 |
| `addr` | `string` | 地址，如 `10.101.2.11:10911` |
| `version` | `string` | 版本号 |
| `status` | `string` | 状态: `running` / `readonly` / `maintenance` |
| `diskUsage` | `number` | 磁盘使用率（0-100） |
| `tpsIn` | `number` | 入站 TPS |
| `tpsOut` | `number` | 出站 TPS |

#### ProxyInfo

| 字段 | 类型 | 说明 |
|------|------|------|
| `addr` | `string` | 地址 |
| `status` | `string` | 状态: `healthy` / `warning` / `error` / `offline` |
| `connections` | `number` | 当前连接数 |
| `grpcPort` | `number` | gRPC 端口 |
| `remotingPort` | `number` | Remoting 端口 |

#### NameServerInfo

| 字段 | 类型 | 说明 |
|------|------|------|
| `addr` | `string` | 地址，如 `10.101.2.1:9876` |
| `status` | `string` | 状态: `healthy` / `warning` / `error` / `offline` |

#### ClusterConfig

| 字段 | 类型 | 说明 |
|------|------|------|
| `writeQueueNums` | `number` | 写队列数 |
| `readQueueNums` | `number` | 读队列数 |
| `maxMessageSize` | `number` | 最大消息大小（字节） |
| `msgTraceTopicName` | `string` | 消息轨迹 Topic 名 |
| `autoCreateTopicEnable` | `boolean` | 是否自动创建 Topic |
| `autoCreateSubscriptionGroup` | `boolean` | 是否自动创建订阅组 |
| `deleteWhen` | `string` | 删除时间，如 `"04"` |
| `fileReservedTime` | `number` | 文件保留时间（小时） |
| `flushDiskType` | `string` | 刷盘方式: `ASYNC_FLUSH` / `SYNC_FLUSH` |
| `brokerPermission` | `number` | Broker 权限值（6 = 读写） |

### 4.2 获取集群详情

```
GET /api/clusters/:id
```

**Response `data`:** `ClusterInfo`（同 4.1 的单条记录）

### 4.3 更新集群配置

```
POST /api/clusters/config/update
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `string` | 是 | 集群 ID |
| `flushDiskType` | `string` | 否 | `ASYNC_FLUSH` / `SYNC_FLUSH` |
| `autoCreateTopicEnable` | `boolean` | 否 | 自动创建 Topic |
| `autoCreateSubscriptionGroup` | `boolean` | 否 | 自动创建订阅组 |
| `maxMessageSize` | `number` | 否 | 最大消息大小（字节，1,048,576-134,217,728） |
| `fileReservedTime` | `number` | 否 | 文件保留时间（小时，1-720） |
| `writeQueueNums` | `number` | 否 | 写队列数（1-256） |
| `readQueueNums` | `number` | 否 | 读队列数（1-256） |
| `brokerPermission` | `number` | 否 | Broker 权限（0-7） |

未提供的可选字段保持原配置不变。

**Response `data`:** `ClusterInfo`（同 4.1 的单条记录）

### 4.4 重启 Broker

```
POST /api/clusters/:clusterId/brokers/:name/restart
```

**Path Parameters:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `clusterId` | `string` | 集群 ID |
| `name` | `string` | Broker 名称 |

**Response `data`:** `{ message: string }`

接口先校验集群存在、且该集群下登记了这个 Broker，再把动作交给集群 Provider。当前 Provider 尚未实现 Broker 重启，校验通过后固定抛出 `501`，因此上面的成功分支不可达，调用方不应依赖任何 `success` 字段。

**错误响应：**

| HTTP 状态 | 场景 |
|-----------|------|
| `404` | 集群不存在，或该集群下没有这个 Broker |
| `501` | 当前集群 Provider 未实现 Broker 重启 |

### 4.5 创建 NameServer

```
POST /api/nameservers/create
```

> **未实现**：与 §4.11 的重启 Proxy 相同，本接口在完成集群与地址校验后固定抛出 `501`，因此下表中的成功响应不会出现。NameServer 注册表的查询与增删改由 `GET /api/nameservers` 与 `POST /api/nameservers/registry/{create,update,delete}` 提供，本 spec 尚未收录。

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `clusterId` | `string` | 是 | 所属集群 ID |
| `addr` | `string` | 是 | NameServer 地址，如 `10.0.1.1:9876` |

**Response `data`:** `NameServerInfo`

### 4.6 更新 NameServer

```
POST /api/nameservers/update
```

> **未实现**：与 §4.11 的重启 Proxy 相同，本接口在完成集群与地址校验后固定抛出 `501`，因此下表中的成功响应不会出现。NameServer 注册表的查询与增删改由 `GET /api/nameservers` 与 `POST /api/nameservers/registry/{create,update,delete}` 提供，本 spec 尚未收录。

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `clusterId` | `string` | 是 | 所属集群 ID |
| `addr` | `string` | 是 | 原地址 |
| `version` | `string` | 否 | NameServer 版本（不传则不修改） |

**Response `data`:** `NameServerInfo`

### 4.7 重启 NameServer

```
POST /api/nameservers/restart
```

> **未实现**：与 §4.11 的重启 Proxy 相同，本接口在完成集群与地址校验后固定抛出 `501`，因此下表中的成功响应不会出现。NameServer 注册表的查询与增删改由 `GET /api/nameservers` 与 `POST /api/nameservers/registry/{create,update,delete}` 提供，本 spec 尚未收录。

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `addr` | `string` | 是 | NameServer 地址 |

**Response `data`:** `{ success: boolean }`

### 4.8 升级 NameServer

```
POST /api/nameservers/upgrade
```

> **未实现**：与 §4.11 的重启 Proxy 相同，本接口在完成集群与地址校验后固定抛出 `501`，因此下表中的成功响应不会出现。NameServer 注册表的查询与增删改由 `GET /api/nameservers` 与 `POST /api/nameservers/registry/{create,update,delete}` 提供，本 spec 尚未收录。

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `addr` | `string` | 是 | NameServer 地址 |

**Response `data`:** `{ success: boolean }`

### 4.9 删除 NameServer

```
POST /api/nameservers/delete
```

> **未实现**：与 §4.11 的重启 Proxy 相同，本接口在完成集群与地址校验后固定抛出 `501`，因此下表中的成功响应不会出现。NameServer 注册表的查询与增删改由 `GET /api/nameservers` 与 `POST /api/nameservers/registry/{create,update,delete}` 提供，本 spec 尚未收录。

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `addr` | `string` | 是 | NameServer 地址 |

**Response `data`:** `{ success: boolean }`

### 4.10 检查 NameServer 配置漂移

```
GET /api/nameservers/config-diff?clusterId={clusterId}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `clusterId` | `string` | 是 | 要检查的集群 ID |

该接口逐个读取集群内的 NameServer 配置，只比较服务端白名单中的非敏感运行参数。完整配置、路径、密码和凭据不会返回；单个节点读取失败时仍返回其他节点的结果，并将 `complete` 标记为 `false`。

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `cluster` | `string` | 集群 ID |
| `complete` | `boolean` | 是否成功读取全部 NameServer 节点 |
| `driftDetected` | `boolean` | 可达节点间是否存在配置差异 |
| `nodeCount` | `number` | NameServer 节点总数 |
| `reachableNodeCount` | `number` | 成功读取的节点数 |
| `comparedKeys` | `string[]` | 本次比较的安全配置项 |
| `nodes` | `NodeStatus[]` | 节点地址和可达状态 |
| `differences` | `ConfigDifference[]` | 配置不一致的键及各节点值 |

`differences[].values[].configured` 用于区分未配置和已配置为空值；`value` 仅包含白名单配置项的值。

### 4.11 重启 Proxy

```
POST /api/proxies/restart
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `clusterId` | `string` | 是 | Proxy 所属集群 ID |
| `addr` | `string` | 是 | Proxy 地址，如 `127.0.0.1:8081` |

**Response `data`:** `null`

接口先校验集群存在、且该地址在集群登记的 Proxy 列表中，再把动作交给集群 Provider。当前 Provider 尚未实现 Proxy 重启，校验通过后固定抛出 `501`，因此成功分支的 `data` 恒为 `null`，调用方不应依赖任何 `success` 字段。

**错误响应：**

| HTTP 状态 | 场景 |
|-----------|------|
| `400` | `clusterId` 或 `addr` 缺失、为空白 |
| `404` | 集群不存在，或该地址不在集群登记的 Proxy 列表中 |
| `501` | 当前集群 Provider 未实现 Proxy 重启 |

### 4.12 获取 Proxy 列表

```
GET /api/proxies?clusterId={clusterId}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `clusterId` | `string` | 是 | 集群 ID |

**Response `data`:** `ProxyVO[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `addr` | `string` | Proxy 地址（`host:grpcPort`） |
| `status` | `string` | 集群登记状态：`healthy` / `warning` / `error` / `offline` |
| `connections` | `number` | 连接数 |
| `grpcPort` | `number` | gRPC 接入端口 |
| `remotingPort` | `number` | Remoting 接入端口 |

返回的是集群登记信息中的 Proxy 列表（`ClusterVO.proxies`），**不做实时探活**；集群未登记任何 Proxy 时返回空数组。需要实时可达性请使用 §4.13。

**错误响应：**

| HTTP 状态 | 场景 |
|-----------|------|
| `400` | `clusterId` 缺失或为空白 |
| `404` | 集群既无法从 Provider 刷新，也不在本地登记中 |

### 4.13 Proxy 拓扑与实时探活

```
GET /api/proxies/topology
```

无请求参数。

**Response `data`:** `ProxyTopologyVO[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `proxyAddr` | `string` | 已登记的 Proxy 地址（`host:grpcPort`） |
| `status` | `string` | `UP` / `PARTIAL` / `DOWN` |
| `grpcPort` | `number` | 从地址解析出的 gRPC 端口 |
| `remotingPort` | `number` | 推导出的 Remoting 端口，无法推导时为 `null` |
| `grpcReachable` | `boolean` | gRPC 端口的 TCP 连接是否成功 |
| `remotingReachable` | `boolean` | Remoting 端口的 TCP 连接是否成功；`remotingPort` 为 `null` 时恒为 `false` |
| `latencyMs` | `number` | gRPC 探测的往返耗时（毫秒），不可达时为 `-1` |

探测对象是 **Studio 自身登记的 Proxy 地址列表**（由 §4.14 / §4.15 维护，默认只含 `127.0.0.1:8081`），与 `clusterId` 无关，也不读取集群登记信息。行为约定：

- `status`：gRPC 可达为 `UP`；gRPC 不可达但 Remoting 可达为 `PARTIAL`；两者都不可达为 `DOWN`。
- Remoting 端口按 RocketMQ 5.0 默认布局推导（`8081 → 8080`、`8080 → 8081`）。其它端口无法假定配对关系，返回 `null`，此时只探测 gRPC 侧。
- 单个端口探测超时 2 秒，整个接口预算 10 秒。探测并发执行，超出预算仍未完成的按不可达上报，因此少数节点宕机既不会拖垮接口，也不会让它返回 5xx。
- 不匹配 `host:port` / `[ipv6]:port` 的登记地址会被跳过，只记录服务端日志，不出现在结果中。

### 4.14 添加 Proxy 地址

```
POST /api/proxies/addresses
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `addr` | `string` | 是 | Proxy 地址，`host:port` 或 `[ipv6]:port` |

**Response `data`:** `ProxyHomeVO`

| 字段 | 类型 | 说明 |
|------|------|------|
| `proxyAddrList` | `string[]` | 变更后的完整地址列表（按添加顺序） |
| `currentProxyAddr` | `string` | 当前生效地址 |

地址必须匹配 `host:port` 或 `[ipv6]:port`，端口取值 1-65535，IPv6 字面量还要通过格式校验，否则返回 `400`。重复添加同一地址是幂等的：列表不变，也不重复记审计。当前地址为空时，新地址会成为 `currentProxyAddr`。成功时记录一条 `ADD_PROXY_ADDRESS` 审计。

> 地址列表保存在 Studio 进程内存中，不落库：进程重启后回到默认的 `127.0.0.1:8081`。

### 4.15 删除 Proxy 地址

```
DELETE /api/proxies/addresses?addr={addr}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `addr` | `string` | 是 | 要删除的 Proxy 地址 |

**Response `data`:** `ProxyHomeVO`（结构同 §4.14）

删除的正是 `currentProxyAddr` 时，当前地址自动切换到剩余列表的第一项；列表被清空时为空字符串。成功记录 `REMOVE_PROXY_ADDRESS` 审计；地址不在列表中时记录一条失败审计并返回 `404`。

**错误响应：**

| HTTP 状态 | 场景 |
|-----------|------|
| `400` | 地址格式非法或端口越界 |
| `404` | 地址不在已登记列表中 |

### 4.16 热更新 Proxy 配置

```
POST /api/proxies/config/reload
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `clusterId` | `string` | 是 | Proxy 所属集群 ID |
| `addr` | `string` | 是 | Proxy 地址，`host:port` |

**Response `data`:** `{ success: boolean }`

校验地址格式、并确认该地址属于 `clusterId` 登记的 Proxy 列表后，Studio 向 `http://{addr}/admin/reloadConfig` 发起 POST，触发 Proxy 侧配置热更新。成功返回 `{"success": true}`；失败一律以异常返回，不会出现 `success: false`。成功与失败都会记录 `RELOAD_PROXY_CONFIG` 审计。

**错误响应：**

| HTTP 状态 | 场景 |
|-----------|------|
| `400` | `clusterId` / `addr` 缺失，或地址格式非法 |
| `404` | 集群不存在，或该地址不在集群登记的 Proxy 列表中 |
| `502` | Proxy 返回非 2xx，或连接不上 Proxy |
| `500` | 其它未预期的调用失败 |

### 4.17 获取 K8s 证书列表

K8s 证书接口仅管理 Studio 本地配置记录，不会连接 Kubernetes API，也不会创建、修改或删除集群中的 Secret 或证书资源。

```
GET /api/k8s-certs
```

**Response `data`:** `K8sCertInfo[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `string` | 证书 ID |
| `name` | `string` | 证书名称 |
| `namespace` | `string` | K8s 命名空间 |
| `cluster` | `string` | 所属集群名称 |
| `type` | `string` | 证书类型: `TLS` / `mTLS` / `ServiceAccount` |
| `issuer` | `string` | 签发者 |
| `notBefore` | `string` | 生效时间 (ISO 8601) |
| `notAfter` | `string` | 过期时间 (ISO 8601) |
| `status` | `string` | 状态: `valid` / `expiring` / `expired` |
| `daysRemaining` | `number` | 剩余天数 |
| `san` | `string[]` | Subject Alternative Name 列表 |

### 4.18 添加 K8s 证书

```
POST /api/k8s-certs/create
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `name` | `string` | 是 | 证书名称 |
| `namespace` | `string` | 是 | K8s 命名空间 |
| `cluster` | `string` | 是 | 所属集群 |
| `type` | `string` | 是 | 证书类型: `TLS` / `mTLS` / `ServiceAccount` |
| `issuer` | `string` | 否 | 签发者 |

**Response `data`:** `K8sCertInfo`

### 4.19 更新 K8s 证书

```
POST /api/k8s-certs/update
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `string` | 是 | 证书 ID |
| `name` | `string` | 否 | 证书名称 |
| `namespace` | `string` | 否 | K8s 命名空间 |
| `cluster` | `string` | 否 | 所属集群 |
| `type` | `string` | 否 | 证书类型 |
| `issuer` | `string` | 否 | 签发者 |

**Response `data`:** `K8sCertInfo`

### 4.20 删除 K8s 证书

```
POST /api/k8s-certs/delete
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `string` | 是 | 证书 ID |

**Response `data`:** `null`

### 4.21 获取主机注册表集群列表

```
GET /api/clusters/registry
```

不接受查询参数。逐个探测 NameServer 注册表（见 4.25）中 `namesrvAddr` 非空的条目，在每个地址上
发现集群并汇总返回；注册表为空或没有可探测条目时返回空数组。

**Response `data`:** `ClusterInfo[]`（同 4.1 的单条记录）

### 4.22 测试集群连接

```
POST /api/clusters/test-connection
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `namesrvAddr` | `string` | 是 | NameServer 地址；缺失或空白返回 400（`namesrvAddr is required`） |

**Response `data`:** `ClusterProbeResult`

| 字段 | 类型 | 说明 |
|------|------|------|
| `connected` | `boolean` | 是否连接成功 |
| `namesrvAddr` | `string` | 探测的地址 |
| `clusterName` | `string` | 集群名称 |
| `brokerCount` | `number` | Broker 数量 |
| `brokerNames` | `string[]` | Broker 名称列表 |
| `elapsedMillis` | `number` | 探测耗时（毫秒） |
| `message` | `string` | 补充信息 |

探测失败不抛错，`connected` 为 `false`、原因写在 `message` 里。

### 4.23 预览集群配置变更

```
POST /api/clusters/config/preview
```

**Request Body:** 同 4.3 的更新请求；请求体缺失返回 400
（`Cluster config update request is required`）。只计算差异，不写回 Broker。

**Response `data`:** `ClusterConfigPreview`

| 字段 | 类型 | 说明 |
|------|------|------|
| `cluster` | `ClusterInfo` | 目标集群 |
| `currentConfig` | `ClusterConfig` | 当前配置 |
| `proposedConfig` | `ClusterConfig` | 拟变更配置 |
| `targetBrokers` | `object[]` | 目标 Broker：`{ name, address }` |
| `brokerProperties` | `Record<string, string>` | 字段到 Broker property 的映射 |
| `changes` | `object[]` | 变更明细：`{ field, currentValue, proposedValue, brokerProperty }` |
| `changed` | `boolean` | 是否存在实际变更 |

### 4.24 检查 Broker 配置漂移

```
GET /api/clusters/:id/broker-config-diff?instanceId={instanceId}
```

**Path Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `string` | 是 | 集群 ID |

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 否 | 实例 ID |

**Response `data`:** `BrokerConfigDiff`

| 字段 | 类型 | 说明 |
|------|------|------|
| `cluster` | `string` | 集群 ID |
| `complete` | `boolean` | 是否成功读取全部 Broker |
| `driftDetected` | `boolean` | 可达 Broker 间是否存在差异 |
| `brokerCount` | `number` | Broker 总数 |
| `reachableBrokerCount` | `number` | 成功读取的 Broker 数 |
| `comparedFields` | `string[]` | 本次比较的字段 |
| `brokers` | `object[]` | Broker：`{ name, address, reachable, message }` |
| `differences` | `object[]` | 差异：`{ field, brokerProperty, values: [{ brokerName, address, configured, value }] }` |

### 4.25 获取 NameServer 注册表列表

```
GET /api/nameservers
```

不接受查询参数。返回 Studio 自己维护的 NameServer 注册表（`rmq_nameserver`），与 4.1 的集群发现
视图相互独立。

**Response `data`:** `NameserverRegistry[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `number` | 注册项 ID |
| `name` | `string` | 名称 |
| `namesrvAddr` | `string` | NameServer 地址（多个以 `,` 分隔） |
| `k8sNamespace` | `string` | K8s 命名空间 |
| `k8sId` | `string` | K8s 标识 |
| `status` | `string` | 状态 |
| `description` | `string` | 描述 |
| `gmtCreate` | `string` | 创建时间 (ISO 8601) |
| `gmtModified` | `string` | 更新时间 (ISO 8601) |

### 4.26 创建 NameServer 注册项

```
POST /api/nameservers/registry/create
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `name` | `string` | 是 | 名称，最长 128 字符；空白返回 400（`name must not be blank`） |
| `namesrvAddr` | `string` | 是 | NameServer 地址，最长 512 字符；每段必须是 `host:port` |
| `k8sNamespace` | `string` | 否 | K8s 命名空间，最长 128 字符 |
| `k8sId` | `string` | 否 | K8s 标识，最长 128 字符 |
| `description` | `string` | 否 | 描述 |

`name` 与 `namesrvAddr` 的必填校验在服务层（不是 Bean Validation），因此空白值同样返回 **400**。
`namesrvAddr` 会被逐段规范化（去空格、IPv6 字面量小写、保留命名 zone），任一段缺 `host:port`
或为空段返回 **400**。`name` 重复返回 **409**（`NameServer registry name already exists`）。

**Response `data`:** `NameserverRegistry`

### 4.27 更新 NameServer 注册项

```
POST /api/nameservers/registry/update
```

**Request Body:** 同 4.26，另加必填 `id`（`number`，缺失返回 400 `id is required`）。

注册项不存在返回 **404**；改名撞到其他条目返回 **409**。整条记录按请求体覆盖，未传的可选字段
会被清空。

**Response `data`:** `NameserverRegistry`

### 4.28 删除 NameServer 注册项

```
POST /api/nameservers/registry/delete
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `number` | 是 | 注册项 ID；缺失返回 400（`id is required`） |

**Response `data`:** `null`

---

## 5. Topic 管理

### 5.1 获取 Topic 列表

```
GET /api/topics?clusterId={clusterId}&type={type}&search={keyword}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `clusterId` | `string` | 否 | 按集群过滤 |
| `type` | `string` | 否 | 按类型过滤: `NORMAL` / `FIFO` / `DELAY` / `TRANSACTION` / `LITE` |
| `search` | `string` | 否 | 按名称搜索 |

**Response `data`:** `Topic[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `name` | `string` | Topic 名称 |
| `namespace` | `string` | 命名空间 |
| `type` | `string` | 类型: `NORMAL` / `FIFO` / `DELAY` / `TRANSACTION` / `LITE` |
| `clusterId` | `string` | 所属集群 ID |
| `writeQueues` | `number` | 写队列数 |
| `readQueues` | `number` | 读队列数 |
| `perm` | `string` | 权限: `RW` / `RO` / `WO` |
| `messageCount` | `number` | 消息总量 |
| `tps` | `number` | 当前 TPS |
| `consumerGroupCount` | `number` | 订阅消费组数 |
| `remark` | `string` | 备注 |
| `liteTtlMinutes` | `number` | Lite 父主题 TTL（分钟）。**仅出现在创建请求与创建响应中**：列表 / 分页 / 详情等读响应不返回该键（服务端从不回填，不把未读取的值当作已知值呈现）。已创建父主题的 TTL 用 5.9 `GET /api/liteTopic/list` 的 `averageTTL`（毫秒）读取，从未写入过 TTL 的父主题该值为 `null` |
| `createdAt` | `string` | 创建时间 (ISO 8601) |
| `updatedAt` | `string` | 更新时间 (ISO 8601) |

### 5.2 分页获取 Topic 列表

```
GET /api/topics/page?instanceId={instanceId}&clusterId={clusterId}&type={type}&search={keyword}&page={page}&pageSize={pageSize}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 否 | 实例 ID（全局唯一字符串） |
| `clusterId` | `string` | 否 | 按集群过滤 |
| `type` | `string` | 否 | 按类型过滤 |
| `search` | `string` | 否 | 按名称搜索 |
| `page` | `number` | 否 | 页码，默认 `1` |
| `pageSize` | `number` | 否 | 每页条数，默认 `20`，最大 `100` |

**Response `data`:** `PageResult<Topic>`

| 字段 | 类型 | 说明 |
|------|------|------|
| `items` | `Topic[]` | 当前页数据，结构同 5.1 |
| `total` | `number` | 总条数；云厂商实例返回 provider 原生分页的匹配总数，不会被单次列表上限截断 |
| `page` | `number` | 当前页码 |
| `size` | `number` | 每页条数（回显请求中的 `pageSize`） |

### 5.3 创建 Topic

```
POST /api/topics/create
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 所属实例 ID，缺失返回 `400 instanceId is required` |
| `name` | `string` | 是 | Topic 名称 |
| `namespace` | `string` | 否 | 命名空间 |
| `type` | `string` | 是 | 类型 |
| `clusterId` | `string` | 否 | 所属集群；Apache 写路径按实例与所有权记录解析目标集群，不读取该字段 |
| `writeQueues` | `number` | 否 | 写队列数，须 ≥ 0；缺省或非正数时取 8 |
| `readQueues` | `number` | 否 | 读队列数，须 ≥ 0；缺省或非正数时取 8 |
| `perm` | `string` | 否 | 权限，默认 `RW` |
| `remark` | `string` | 否 | 备注 |
| `liteTtlMinutes` | `number` | 否 | Lite 父主题 TTL，**单位分钟**，仅 `type=LITE` 时接受，取值 1-43200（30 天）；缺省时服务端取 `1440`（1 天），与控制台弹窗预填值一致。与 `type` 一并作为创建时属性写入 broker（`+message.type=LITE` 与 `+lite.topic.expiration=<分钟>`），创建后既不能由本接口也不能由 5.4 修改 |

**`type=LITE` 的额外校验**（全部在任何写入发生之前失败，不产生 broker 写入与审计记录）：

| 场景 | `code` | `message` |
|------|--------|-----------|
| 非 `LITE` 类型携带 `liteTtlMinutes` | `400` | `liteTtlMinutes is only accepted when type is LITE` |
| `liteTtlMinutes` 越界（< 1 或 > 43200） | `400` | `liteTtlMinutes must be between 1 and 43200` |
| 父主题名含 `$`（保留给 `%LMQ%$parent$liteTopic` 子主题） | `400` | `Lite parent topic name must not contain '$': '$' separates the parent topic from its lite topics` |
| 目标实例不是 Apache 厂商（云厂商 OpenAPI 没有 `lite.topic.expiration` 等价物，建出的父主题会停在 broker 的 `-1` 永不过期默认值上） | `501` | `Cloud resources are not registered for global ownership yet; resource writes are not allowed` |
| 集群不支持 LiteTopic（能力探测与 5.13 同源，走 Studio 配置的默认接入点，非目标实例接入点） | `501` | `LiteTopic is not supported by this provider` |

**单位口径**：本接口的 `liteTtlMinutes` 用**分钟**（broker 属性 `lite.topic.expiration` 的原生单位，写入无损）；同一资源上 5.11 `POST /api/liteTopic/extendTTL` 的 `newTTL` 用**毫秒**，换算边界为 `分钟 = clamp(round(毫秒 / 60000), 1, 43200)`（亚分钟精度四舍五入到分钟，并夹在 1 分钟与 30 天之间）。

**Response `data`:** `Topic`

### 5.4 更新 Topic

```
POST /api/topics/update
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 所属实例 ID，缺失返回 `400 instanceId is required` |
| `name` | `string` | 是 | Topic 名称（不可修改） |
| `namespace` | `string` | 否 | 命名空间 |
| `type` | `string` | 是 | 类型 |
| `clusterId` | `string` | 否 | 所属集群；Apache 写路径按实例与所有权记录解析目标集群，不读取该字段 |
| `writeQueues` | `number` | 否 | 写队列数，须 ≥ 0；缺省或非正数时保留现值 |
| `readQueues` | `number` | 否 | 读队列数，须 ≥ 0；缺省或非正数时保留现值 |
| `perm` | `string` | 否 | 权限。Apache：显式传值即更新权限；省略时各既有 Broker 保留自身运行时的权限掩码（含 Studio 不可编辑的位）、库内存值不变；新增 Broker 用库内存值兜底，取不到时用 `RW` |
| `remark` | `string` | 否 | 备注 |
| `liteTtlMinutes` | `number` | 否 | **恒定拒绝**：该字段是创建专用字段，更新请求携带它一律返回 `400`（见下）。DTO 仍然绑定它，为的是给出明确错误而不是把未知属性静默丢弃 |

`liteTtlMinutes` 是创建专用字段：更新请求携带该字段返回 `400 liteTtlMinutes is create-only; use the LiteTopic TTL extension to change it`；更新路径也从不把 `lite.topic.expiration` 放进 broker 写增量（增量里只有 `+message.type`），已存在的 TTL 因此不被改写。调整 TTL 走 5.11，注意那边 `newTTL` 的单位是**毫秒**，与本接口创建时的**分钟**不同。

**Response `data`:** `Topic`

### 5.5 删除 Topic

```
POST /api/topics/delete
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `name` | `string` | 是 | Topic 名称 |
| `instanceId` | `string` | 是 | 实例 ID（`DeleteTopicDTO` 校验非空） |

**Response `data`:** `null`

### 5.6 获取 Topic 路由信息

```
GET /api/topics/:name/routes
```

**Response `data`:** `BrokerRoute[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `brokerName` | `string` | Broker 名称 |
| `brokerAddr` | `string` | Broker 地址 |
| `masterAddr` | `string` | Master 地址，缺少 Master 时为空 |
| `brokerAddrs` | `object` | Broker ID 到地址的映射，ID `0` 表示 Master |
| `brokerIds` | `number[]` | 返回的 Broker ID |
| `writeQueues` | `number` | 写队列数 |
| `readQueues` | `number` | 读队列数 |
| `perm` | `string` | 权限 |

### 5.7 获取 Topic 消费者列表

```
GET /api/topics/:name/consumers
```

**Response `data`:** `TopicConsumerInfo[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `group` | `string` | 消费组名称 |
| `consumeType` | `string` | 消费类型: `CLUSTERING` / `BROADCASTING` |
| `messageModel` | `string` | 消费模式描述 |
| `consumeTps` | `number` | 消费 TPS |
| `diffTotal` | `number` | 堆积消息数 |

### 5.8 发送消息到 Topic

```
POST /api/topics/send
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 实例 ID（消息写入该实例） |
| `topic` | `string` | 是 | Topic 名称 |
| `tag` | `string` | 否 | 消息 Tag |
| `key` | `string` | 否 | 消息 Key（用于消息查询） |
| `body` | `string` | 是 | 非空消息体；缺失、`null` 或空字符串返回 `400`，消息体按原文发送（包括空白字符） |
| `properties` | `Record<string, string>` | 否 | 消息自定义属性键值对 |

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `msgId` | `string` | 消息 ID |
| `sendTime` | `number` | 发送时间（Unix 毫秒时间戳） |
| `offsetMsgId` | `string` | 含偏移量的消息 ID |

**示例：**

```json
// Request
{
  "topic": "order-create",
  "tag": "order",
  "key": "ORDER-20260708-001",
  "body": "{\"orderId\":\"20260708001\",\"amount\":299.00,\"status\":\"CREATED\"}",
  "properties": {
    "source": "rocketmq-studio",
    "env": "test"
  }
}

// Response
{
  "msgId": "7F000001234567890000",
  "sendTime": 1783506645123,
  "offsetMsgId": "7F000001234567890000-0:0:0:0"
}
```

---

### 5.9 获取 LiteTopic 会话列表

```
GET /api/liteTopic/list?pattern={pattern}&namespace={namespace}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `pattern` | `string` | 否 | 按 Topic 模式过滤 |
| `namespace` | `string` | 否 | 按命名空间过滤 |

**Response `data`:** `LiteTopicItem[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `topicPattern` | `string` | LiteTopic 模式 |
| `namespace` | `string` | 命名空间 |
| `topicCount` | `number` | 会话内 Topic 数 |
| `consumerCount` | `number` | 消费者数 |
| `totalBacklog` | `number` | 总堆积消息数 |
| `averageTTL` | `number` | 平均 TTL（毫秒） |
| `ttlStatus` | `string` | TTL 状态 |
| `lastActiveTime` | `number` | 最后活跃时间（Unix 毫秒时间戳） |
| `sessionIds` | `string[]` | 会话 ID 列表 |

### 5.10 获取 LiteTopic 会话详情

```
GET /api/liteTopic/session/:sessionId
```

**Response `data`:** `LiteTopicSession`

| 字段 | 类型 | 说明 |
|------|------|------|
| `sessionId` | `string` | 会话 ID |
| `clientId` | `string` | 客户端 ID |
| `clientAddress` | `string` | 客户端地址 |
| `parentTopic` | `string` | 父 Topic |
| `consumerGroup` | `string` | 消费组 |
| `createTime` | `number` | 创建时间（Unix 毫秒时间戳） |
| `lastActiveTime` | `number` | 最后活跃时间（Unix 毫秒时间戳） |
| `ttl` | `number` | TTL（毫秒） |
| `ttlRemaining` | `number` | 剩余 TTL（毫秒） |
| `status` | `string` | 会话状态 |
| `totalMessages` | `number` | 消息总数 |
| `consumedMessages` | `number` | 已消费消息数 |
| `consumedScanTruncated` | `boolean` | 已消费消息数是否为下限：`true` 时消费位点扫描在 lite topic 上限处截断，`consumedMessages` 只是下界 |
| `pendingMessages` | `number` | 待消费消息数 |
| `liteTopicCreationCount` | `number` | 会话内创建的 Topic 数 |
| `liteTopics` | `object[]` | 会话内 Topic：`topicName` / `status` / `ttlRemaining` |

### 5.11 调整 LiteTopic TTL

```
POST /api/liteTopic/extendTTL
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 所属实例 ID |
| `topicPattern` | `string` | 是 | LiteTopic 模式 |
| `newTTL` | `number` | 是 | 新的 TTL（毫秒），必须为正数 |

**单位口径**：`newTTL` 用**毫秒**，与 5.3 创建 Lite 父主题时的 `liteTtlMinutes`（**分钟**）不同——两者操作的是同一个 broker 属性 `lite.topic.expiration`。换算边界为 `分钟 = clamp(round(毫秒 / 60000), 1, 43200)`：亚分钟精度四舍五入到分钟，结果夹在 1 分钟与 30 天之间，因此 `newTTL` 小于 30000 毫秒一律落成 1 分钟、大于 2592000000 毫秒一律落成 43200 分钟。

**实例门禁**：父主题只能属于 Apache 厂商实例（与 5.3 的 `type=LITE` 创建一致）；非 Apache 厂商返回 `501`，父主题未在 Studio 注册返回 `409`，父主题在目标集群上不存在返回 `404`。多 master 部分写入失败返回 `502`，`message` 中列出已改写的 master、失败的 master 与未尝试的 master；延长操作幂等，重跑即可收敛。

**Response `data`:** `null`

### 5.12 获取 LiteTopic 配额

```
GET /api/liteTopic/quota?namespace={namespace}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `namespace` | `string` | 否 | 按命名空间过滤 |

**Response `data`:** `LiteTopicQuota`

| 字段 | 类型 | 说明 |
|------|------|------|
| `currentTopicCount` | `number` | 当前 Topic 数 |
| `maxTopicCount` | `number` | Topic 数上限 |
| `currentSessionCount` | `number` | 当前会话数 |
| `maxSessionCount` | `number` | 会话数上限 |
| `currentCreationRate` | `number` | 当前创建速率 |
| `maxCreationRate` | `number` | 创建速率上限 |
| `usageRate` | `number` | Topic 配额使用率 |
| `sessionUsageRate` | `number` | 会话配额使用率 |
| `defaultTTL` | `number` | 默认 TTL（毫秒） |
| `maxTTL` | `number` | TTL 上限（毫秒） |
| `remainingQuota` | `number` | 剩余配额 |
| `consumerDensity` | `number` | 消费者密度 |

### 5.13 检查 LiteTopic 能力

```
GET /api/liteTopic/capability
```

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `supported` | `boolean` | 当前集群是否支持 LiteTopic |


## 6. 消费组管理 Consumer Group

### 6.1 获取消费组列表

```
GET /api/groups?clusterId={clusterId}&search={keyword}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `clusterId` | `string` | 否 | 按集群过滤 |
| `search` | `string` | 否 | 按名称搜索 |

**Response `data`:** `ConsumerGroup[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `name` | `string` | 消费组名称 |
| `namespace` | `string` | 命名空间 |
| `clusterId` | `string` | 所属集群 ID |
| `subscriptionMode` | `string` | 订阅模式: `Push` / `Pop` |
| `consumeType` | `string` | 消费类型: `CLUSTERING` / `BROADCASTING` |
| `onlineInstances` | `number` | 在线实例数；`-1` 表示连接信息不可用 |
| `totalLag` | `number` | 总堆积消息数 |
| `subscribedTopics` | `string[]` | 订阅的 Topic 列表 |
| `subscriptionDataType` | `string` | 订阅数据类型: `NORMAL` / `FIFO` / `DELAY` / `TRANSACTION` |
| `deliveryOrderType` | `string?` | 顺序类型（FIFO 时）: `PARTITON_ORDER` / `MESSAGES_ORDER` |
| `retryMaxTimes` | `number` | 最大重试次数 |
| `delaySeconds` | `number` | 延迟秒数 |
| `createdAt` | `string` | 创建时间 |
| `updatedAt` | `string` | 更新时间 |

### 6.2 获取消费组详情

```
GET /api/groups/:name
```

**Response `data`:** `ConsumerGroup`（含 `instances` 字段）

| 字段 | 类型 | 说明 |
|------|------|------|
| `instances` | `ConsumerInstance[]` | 消费者实例列表 |

#### ConsumerInstance

| 字段 | 类型 | 说明 |
|------|------|------|
| `clientId` | `string` | 客户端 ID |
| `protocol` | `string` | 协议: `gRPC` / `Remoting` |
| `address` | `string` | 客户端地址 |
| `subscribedTopics` | `string[]` | 订阅的 Topic |
| `lastHeartbeat` | `string` | 最后心跳时间 |
| `topicLag` | `Record<string, number>` | 各 Topic 堆积数 `{ "topic-name": lag_count }` |

### 6.3 获取消费进度

```
GET /api/groups/:name/progress
```

**Response `data`:** `QueueProgress[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `broker` | `string` | Broker 名称 |
| `queueId` | `number` | 队列 ID |
| `brokerOffset` | `number` | Broker 端 offset |
| `consumerOffset` | `number` | 消费端 offset |
| `diffTotal` | `number` | 堆积差值 |

### 6.4 获取订阅详情

```
GET /api/groups/:name/subscriptions
```

**Response `data`:** `SubscriptionEntry[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `topic` | `string` | Topic 名称 |
| `expression` | `string` | 过滤表达式 |
| `type` | `string` | 订阅过滤表达式类型: `TAG` / `SQL92` / `CLASS_FILTER`（各 provider 均原样透传 broker/OpenAPI 的表达式类型） |
| `filterMode` | `string` | 过滤模式（由表达式类型归一化）: `TAG` / `SQL` / `CLASS_FILTER` |
| `consistency` | `string` | 订阅一致性。Apache 实例为 `consistent`，无在线客户端等无法判定时为 `null`；云厂商实例为厂商返回值的字符串形式（如 Aliyun 的 `true` / `false`） |

### 6.5 创建消费组

```
POST /api/groups/create
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 所属实例 ID，缺失返回 `400 instanceId is required` |
| `name` | `string` | 是 | 消费组名称 |
| `namespace` | `string` | 否 | 命名空间 |
| `clusterId` | `string` | 是 | 所属集群 |
| `subscriptionMode` | `string` | 是 | `Push` / `Pop` |
| `consumeType` | `string` | 是 | `CLUSTERING` / `BROADCASTING` |
| `subscriptionDataType` | `string` | 否 | 订阅数据类型: `NORMAL` / `FIFO` / `DELAY` / `TRANSACTION` |
| `deliveryOrderType` | `string` | 否 | 顺序类型（FIFO 时）: `PARTITON_ORDER` / `MESSAGES_ORDER` |
| `retryMaxTimes` | `number` | 否 | 最大重试次数，须 ≥ 0 |
| `delaySeconds` | `number` | 否 | 延迟秒数，须 ≥ 0 |

**Response `data`:** `ConsumerGroup`

### 6.6 删除消费组

```
POST /api/groups/delete
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `name` | `string` | 是 | 消费组名称 |
| `instanceId` | `string` | 是 | 实例 ID（`DeleteConsumerGroupDTO` 校验非空） |

**Response `data`:** `null`

### 6.7 重置消费位点

```
POST /api/groups/reset-offset
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `name` | `string` | 是 | 消费组名称 |
| `instanceId` | `string` | 是 | 实例 ID |
| `timestamp` | `number` | 是 | 重置到的时间（Unix 毫秒时间戳，必须为正数） |
| `topic` | `string` | 是 | 要重置的 Topic；本接口没有「全部重置」分支，必须显式指定 |

**Response `data`:** `null`

### 6.8 导入消费组配置

```
POST /api/groups/import
```

**Request Body:** `application/json`

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 目标实例 ID |
| `groups` | `CreateConsumerGroupDTO[]` | 是 | 待导入的消费组，单次最多 100 条 |

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `imported` | `number` | 成功导入数量 |
| `failed` | `number` | 失败数量 |
| `groups` | `ConsumerGroupVO[]` | 成功导入的消费组 |
| `failures` | `{ index, name, message }[]` | 每条失败的原始下标、消费组名称与原因 |

### 6.9 导出消费组配置

```
GET /api/groups/export?names={name1,name2}
```

**Response:** `Content-Type: application/json`, `Content-Disposition: attachment`

---

### 6.10 分页获取消费组列表

```
GET /api/groups/page?instanceId={instanceId}&clusterId={clusterId}&search={search}&subscriptionMode={subscriptionMode}&page={page}&pageSize={pageSize}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 否 | 所属实例 ID，不传时按默认平台集群查询 |
| `clusterId` | `string` | 否 | 按集群过滤 |
| `search` | `string` | 否 | 按名称模糊搜索 |
| `subscriptionMode` | `string` | 否 | 按订阅模式过滤：`Push` / `Pop`（大小写不敏感）。`Pop` 为等值匹配；`Push` 与列表展示同口径，同时匹配 `message_model` 为空或存历史遗留值（如 `CLUSTERING`）的记录。不传或传 `ALL` 表示不过滤 |
| `page` | `number` | 否 | 页码，默认 `1` |
| `pageSize` | `number` | 否 | 每页条数，默认 `20` |

**Response `data`:** `PageResult<ConsumerGroup>`（单条定义同 6.1）

### 6.11 获取消费组运行时设置

```
GET /api/groups/:name/settings?instanceId={instanceId}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 所属实例 ID |
| `name` | `string` | 是 | 消费组名称（路径参数） |

**Response `data`:** `ConsumerGroupSettings`

| 字段 | 类型 | 说明 |
|------|------|------|
| `groupName` | `string` | 消费组名称 |
| `retryQueueNums` | `number` | 重试队列数 |
| `retryMaxTimes` | `number` | 最大重试次数 |
| `consumeEnable` | `boolean` | 是否允许消费 |
| `consumeMessageOrderly` | `boolean` | 是否顺序消费 |
| `consumeBroadcastEnable` | `boolean` | 是否允许广播消费 |

运行时设置只在 Apache 实例可用；云实例（Aliyun / Tencent）返回 `501`。

### 6.12 更新消费组运行时设置

```
POST /api/groups/settings
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 所属实例 ID |
| `name` | `string` | 是 | 消费组名称 |
| `retryQueueNums` | `number` | 是 | 重试队列数 |
| `retryMaxTimes` | `number` | 是 | 最大重试次数 |
| `consumeEnable` | `boolean` | 否 | 是否允许消费 |
| `consumeMessageOrderly` | `boolean` | 否 | 是否顺序消费 |
| `consumeBroadcastEnable` | `boolean` | 否 | 是否允许广播消费 |

**Response `data`:** `ConsumerGroupSettings`（同 6.11）

运行时设置只在 Apache 实例可用；云实例返回 `501`。

### 6.13 刷新消费组

```
GET /api/groups/:name/refresh?instanceId={instanceId}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 否 | 所属实例 ID |
| `name` | `string` | 是 | 消费组名称（路径参数） |

**Response `data`:** `ConsumerGroup`（单条定义同 6.1）。消费组已不存在时返回 `200` 且 `data` 为
`null`，调用方据此保留列表中的现有行。

### 6.14 获取消费者线程栈

```
GET /api/groups/:name/instances/:clientId/stack?instanceId={instanceId}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 否 | 所属实例 ID |
| `name` | `string` | 是 | 消费组名称（路径参数） |
| `clientId` | `string` | 是 | 客户端 ID（路径参数） |

**Response `data`:** `ConsumerStackTrace`

| 字段 | 类型 | 说明 |
|------|------|------|
| `groupName` | `string` | 消费组名称 |
| `clientId` | `string` | 客户端 ID |
| `capturedAt` | `string` | 抓取时间 (ISO 8601) |
| `threadCount` | `number` | 线程数 |
| `threads` | `object[]` | 线程明细：`threadName` / `threadId` / `state` / `blockedTime` / `waitedTime` / `stackTrace` |

### 6.15 预览重置消费位点

```
POST /api/groups/reset-offset/preview
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 所属实例 ID |
| `name` | `string` | 是 | 消费组名称 |
| `topic` | `string` | 是 | 目标 Topic |
| `timestamp` | `number` | 是 | 目标时间（Unix 毫秒时间戳） |

**Response `data`:** `ResetConsumerOffsetPreview`

| 字段 | 类型 | 说明 |
|------|------|------|
| `instanceId` | `string` | 所属实例 ID |
| `groupName` | `string` | 消费组名称 |
| `topic` | `string` | Topic 名称 |
| `timestamp` | `number` | 目标时间（Unix 毫秒时间戳） |
| `complete` | `boolean` | 是否完整读取全部队列 |
| `allowReset` | `boolean` | 是否允许重置 |
| `queueCount` | `number` | 队列总数 |
| `warningCount` | `number` | 有警告的队列数 |
| `rewindQueueCount` | `number` | 会回退的队列数 |
| `fastForwardQueueCount` | `number` | 会前跳的队列数 |
| `currentTotalLag` | `number` | 当前总堆积 |
| `projectedTotalLag` | `number` | 重置后的预计总堆积 |
| `totalOffsetDelta` | `number` | 位点变动总量 |
| `warnings` | `string[]` | 预览过程中的警告 |
| `queues` | `object[]` | 队列明细：`topic` / `broker` / `queueId` / `minOffset` / `maxOffset` / `brokerOffset` / `consumerOffset` / `targetOffset` / `currentLag` / `projectedLag` / `offsetDelta` |


## 7. ACL 管理

### 7.1 获取 ACL 规则列表

```
GET /api/acl/rules?principal={principal}&resource={resource}&scope={scope}&decision={decision}&aclVersion={aclVersion}&instanceId={instanceId}&page={page}&pageSize={pageSize}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `principal` | `string` | 否 | 按主体过滤 |
| `resource` | `string` | 否 | 按资源过滤 |
| `scope` | `string` | 否 | 按作用域过滤 |
| `decision` | `string` | 否 | 按决策过滤 |
| `aclVersion` | `string` | 否 | 按 ACL 版本过滤（`1.0` / `2.0`），省略时返回全部版本 |
| `instanceId` | `string` | 否 | 按所属实例过滤 |
| `page` | `number` | 否 | 页码，默认 `1` |
| `pageSize` | `number` | 否 | 每页条数，默认 `20` |

**Response `data`:** `PageResult<AclRule>`

| 字段 | 类型 | 说明 |
|------|------|------|
| `items` | `AclRule[]` | 当前页规则 |
| `total` | `number` | 总条数 |
| `page` | `number` | 当前页码 |
| `size` | `number` | 当前页大小 |

#### AclRule

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `number` | 规则 ID |
| `principal` | `string` | 主体用户名 |
| `resource` | `string` | 资源名称/模式 |
| `resourceType` | `string` | 资源类型: `Topic` / `Group` / `Cluster` |
| `resourcePattern` | `string` | 匹配模式: `LITERAL` / `PREFIX` |
| `actions` | `string[]` | 操作列表: `PUB` / `SUB` / `ALL` |
| `decision` | `string` | 决策: `ALLOW` / `DENY` |
| `scope` | `string` | 作用域: `cluster` / `namespace` |
| `aclVersion` | `string` | ACL 版本: `1.0` / `2.0` |
| `gmtCreate` | `string` | 创建时间 (ISO 8601) |

### 7.2 创建 ACL 规则

```
POST /api/acl/rules/create
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `principal` | `string` | 是 | 主体 |
| `resource` | `string` | 是 | 资源 |
| `resourceType` | `string` | 是 | 资源类型 |
| `resourcePattern` | `string` | 是 | 匹配模式 |
| `actions` | `string[]` | 是 | 操作列表 |
| `decision` | `string` | 是 | ALLOW / DENY |
| `scope` | `string` | 否 | 作用域 |

**Response `data`:** `AclRule`

### 7.3 删除 ACL 规则

```
POST /api/acl/rules/delete
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `string` | 是 | 规则 ID；Apache 实例下为数字字符串，腾讯云实例下为规则主体（principal）名称 |
| `instanceId` | `string` | 否 | 实例 ID（全局唯一字符串）；腾讯云实例下用于路由到对应的 ACL 后端 |

**Response `data`:** `null`

### 7.4 获取 ACL 用户列表

```
GET /api/acl/users
```

**Response `data`:** `AclUser[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `number` | 用户 ID |
| `username` | `string` | 用户名 |
| `accessKey` | `string` | AccessKey（脱敏显示） |
| `secretKey` | `string` | SecretKey（脱敏显示） |
| `admin` | `boolean` | 是否管理员 |
| `clusters` | `string[]` | 授权集群列表 |
| `gmtCreate` | `string` | 创建时间 |

完整的 AccessKey 和 SecretKey 仅在创建用户的响应中返回一次，后续列表查询和更新响应只返回脱敏值。

### 7.5 创建 ACL 用户

```
POST /api/acl/users/create
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `username` | `string` | 是 | 用户名 |
| `admin` | `boolean` | 否 | 是否管理员，默认 false |
| `clusters` | `string[]` | 否 | 授权集群 |

**Response `data`:** `AclUser`（含生成的 accessKey/secretKey）

### 7.6 更新 ACL 用户

```
POST /api/acl/users/update
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `string` | 是 | 用户 ID |
| `username` | `string` | 否 | 用户名 |
| `admin` | `boolean` | 是 | 是否管理员 |
| `clusters` | `string[]` | 否 | 授权集群 |

更新请求不得包含 `accessKey` 或 `secretKey`；服务端会读取原用户并保留已存储凭证。若用户 ID 不存在，返回业务错误 `ACL user not found: {id}`。

**Response `data`:** `AclUser`（accessKey/secretKey 为脱敏值）

### 7.7 删除 ACL 用户

```
POST /api/acl/users/delete
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `string` | 是 | 用户 ID |

**Response `data`:** `null`

### 7.8 获取集群 ACL 配置概要

```
GET /api/acl/cluster-config?clusterId={clusterId}
```

**该接口返回 Dashboard 存储（`rmq_acl_user` / `rmq_acl_rule`）的存储级概要，不是对 Broker 运行时状态的实时查询。** `clusterId` 用于圈定概要范围：账号的集群绑定为空视为全局生效，否则仅当其集群列表包含 `clusterId` 时纳入。因此：

- `aclVersion` 表示存储所管理的账号模型（当前固定为 `ACL 2.0`），不反映 Broker 实际开启的 ACL 版本；
- `aclEnabled` 表示该集群是否存在已配置的账号，不等于 Broker 端鉴权开关；
- `globalWhiteRemoteAddresses` 当前存储未建模，固定返回空数组；
- `accounts` 中每个账号的 `secretKey` 均为脱敏值，明文仅通过 7.10 的显式凭证接口获取。

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `clusterId` | `string` | 是 | 集群 ID，用于圈定账号范围 |

**Response `data`:** `AclClusterConfig`

| 字段 | 类型 | 说明 |
|------|------|------|
| `clusterId` | `string` | 请求的集群 ID（回显） |
| `aclEnabled` | `boolean` | 存储中该集群是否存在已配置账号 |
| `aclVersion` | `string` | 存储管理的账号模型版本 |
| `globalWhiteRemoteAddresses` | `string[]` | 全局 IP 白名单（当前固定为空） |
| `accounts` | `PlainAccessConfig[]` | 账号列表，`secretKey` 为脱敏值 |
| `accountCount` | `number` | 账号数量 |

### 7.9 创建/更新 Plain Access 账号

```
POST /api/acl/plain-access-config
```

以 `accessKey` 为账号标识执行 upsert：账号身份写入 `rmq_acl_user`，资源权限以先删后插方式整体替换写入 `rmq_acl_rule`（每条资源权限生成唯一规则 ID `plain-{accessKey}-t-{index}` / `plain-{accessKey}-g-{index}`），两步在同一事务内完成，中途失败会整体回滚。

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `accessKey` | `string` | 是 | 账号 AccessKey（更新时不可变更） |
| `secretKey` | `string` | 条件 | 新建账号必填；更新时留空表示保留原密钥 |
| `whiteRemoteAddress` | `string` | 否 | IP 白名单，持久化存储，空表示不限制 |
| `admin` | `boolean` | 否 | 是否管理员；**省略 = 保留存量值**（新建账号默认 `false`），显式传值才覆盖 |
| `defaultTopicPerm` | `string` | 否 | 默认 Topic 权限 |
| `defaultGroupPerm` | `string` | 否 | 默认 Group 权限 |
| `topicPerms` | `string[]` | 否 | 逐 Topic 权限，格式 `resource=action` |
| `groupPerms` | `string[]` | 否 | 逐 Group 权限，格式 `resource=action` |

**Response `data`:** `PlainAccessConfig`。`secretKey` 仅在本次显式提交时回显，保留原密钥时返回 `null`；
`admin` 回显**生效值**（省略写入时为保留后的存量值）。

### 7.10 查看单个用户明文凭证

```
GET /api/acl/users/:id/credentials
```

返回单个用户的明文 AccessKey / SecretKey（存储为 base64，读取时解码）。明文凭证只通过该显式端点提供；用户列表与集群 ACL 概要均只返回脱敏值。

**Response `data`:** `AclUser`（`accessKey` / `secretKey` 为明文）

---

## 8. 消息查询 Message

### 8.1 查询消息列表

```
GET /api/messages
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 实例 ID（全局唯一字符串） |
| `topic` | `string` | 条件必填 | Topic 名称；按 `msgId` 或 `key` 查询时也必须提供 |
| `msgId` | `string` | 否 | 消息 ID（精确查询） |
| `tag` | `string` | 否 | 消息 Tag |
| `key` | `string` | 否 | 业务 Key |
| `startTime` | `number` | 否 | 开始时间（Unix 毫秒时间戳） |
| `endTime` | `number` | 否 | 结束时间（Unix 毫秒时间戳） |

`topic` 与 `msgId` 至少提供一个，否则返回 400（`topic or msgId is required`）；指定 `msgId` 时 `topic` 也必填，否则返回 400（`topic is required when msgId is specified`）。未指定 `msgId` 或 `key` 的 Topic 扫描默认查询最近 1 小时，时间范围最大 7 天。

**Response `data`:** `MessageRecord[]`

#### MessageRecord

| 字段 | 类型 | 说明 |
|------|------|------|
| `msgId` | `string` | 消息 ID |
| `topic` | `string` | Topic 名称 |
| `tag` | `string` | 消息 Tag |
| `key` | `string` | 消息 Key |
| `brokerName` | `string` | 所属 Broker 名称 |
| `queueId` | `number` | 队列 ID |
| `queueOffset` | `number` | 队列位点 |
| `body` | `string` | UTF-8 文本或 Base64 编码后的消息体 |
| `bodyEncoding` | `string` | 消息体编码，如 `UTF-8` / `BASE64` |
| `bodyTruncated` | `boolean` | 消息体是否被截断 |
| `storeTime` | `number` | Broker 存储时间（Unix 毫秒时间戳） |
| `bornHost` | `string` | 发送方地址 |
| `storeHost` | `string` | 存储 Broker 地址 |
| `properties` | `Record<string, string>` | 消息属性键值对 |
| `propertiesTruncated` | `boolean` | 消息属性是否被截断 |
| `size` | `number` | 消息大小（字节）；`-1` 表示云厂商 API 未返回大小（未知，不是 0 字节），前端渲染为 `-` |

### 8.2 分页查询消息

```
GET /api/messages/page
```

除 8.1 的查询参数外，还支持：

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `page` | `number` | 否 | 页码，默认 `1` |
| `pageSize` | `number` | 否 | 每页条数，默认 `50`，范围 `1..200` |

**Response `data`:** `MessageQueryPage`

| 字段 | 类型 | 说明 |
|------|------|------|
| `items` | `MessageRecord[]` | 当前页消息 |
| `total` | `number` | 当前 Broker 查询结果集大小；可能受 Provider 上限约束 |
| `page` | `number` | 当前页码 |
| `size` | `number` | 当前页大小 |
| `resultMayBeTruncated` | `boolean` | `true` 表示 Provider 结果可能已达到扫描上限，不能视为完整总量 |

### 8.3 按消息 ID 获取轨迹

```
GET /api/messages/:msgId/trace
```

**Path Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `msgId` | `string` | 是 | 消息 ID |

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 实例 ID |
| `topic` | `string` | 否 | 原始 Topic；Tencent Provider 要求非空 |
| `traceTopic` | `string` | 否 | 自定义轨迹 Topic；空值使用 `RMQ_SYS_TRACE_TOPIC` |

**Response `data`:** `TraceRecord`

```json
{
  "nodes": [
    {
      "title": "produce",
      "timestamp": 1782901425100,
      "status": "finish",
      "costTime": 3,
      "description": "producer=order-service, storeHost=10.0.2.3:10911"
    }
  ],
  "consumerStatus": [
    {
      "group": "cg-order-processor",
      "deliveryStatus": "success",
      "consumeTime": 1782901425230,
      "retryCount": 0
    }
  ]
}
```

#### TraceNode

| 字段 | 类型 | 说明 |
|------|------|------|
| `title` | `string` | 节点类型，取值随厂商而异。Apache：`produce` / `consume` / `endTransaction` / `recall`；腾讯云：`produce` / `persist` / `consume`；阿里云：展示文案而非枚举，形如 `Producer` / `Broker <operateType>` / `Consumer <group>` |
| `timestamp` | `number` | 事件时间（Unix 毫秒时间戳）。字段为原始 `long`，厂商未赋值时为 `0`（如阿里云 Consumer 节点在无消费记录的分支只返回 `title` 与 `status`） |
| `status` | `string` | 状态。生产节点为 `finish` / `failed`；消费节点另含 `process` / `error`（腾讯云按 `toConsumeTraceStatus` 映射为 `finish` / `process` / `error`）；阿里云 Consumer 节点原样透传云侧 `consumeStatus`，Broker 节点不返回状态故为 `null` |
| `costTime` | `number` | 耗时（毫秒） |
| `description` | `string` | 详细描述 |

#### ConsumerStatus

| 字段 | 类型 | 说明 |
|------|------|------|
| `group` | `string` | 消费组名称 |
| `deliveryStatus` | `string` | 投递状态: `success` / `failed` / `pending` |
| `consumeTime` | `number` | 消费时间（Unix 毫秒时间戳；无时间时为 `0`） |
| `retryCount` | `number` | 重试次数 |

### 8.4 按业务 Key 获取轨迹

```
GET /api/messages/trace-by-key
```

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 实例 ID |
| `key` | `string` | 是 | 业务 Key |
| `topic` | `string` | 否 | 原始 Topic |
| `traceTopic` | `string` | 否 | 自定义轨迹 Topic；空值使用默认轨迹 Topic |

**Response `data`:** `TraceRecord`，字段见 8.3。

### 8.5 获取 Topic 队列位点范围

```
GET /api/messages/queues
```

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 实例 ID |
| `topic` | `string` | 是 | Topic 名称 |

**Response `data`:** `QueueOffset[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `brokerName` | `string` | Broker 名称 |
| `queueId` | `number` | 队列 ID |
| `minOffset` | `number` | 当前最小可读位点 |
| `maxOffset` | `number` | 当前最大位点 |

### 8.6 按队列位点读取消息

```
GET /api/messages/queue-message
```

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 实例 ID |
| `topic` | `string` | 是 | Topic 名称 |
| `brokerName` | `string` | 是 | Broker 名称 |
| `queueId` | `number` | 是 | 队列 ID，必须非负 |
| `offset` | `number` | 是 | 精确队列位点，必须非负 |

**Response `data`:** `MessageRecord | null`

### 8.7 指定客户端直接消费消息

```
POST /api/messages/direct-consume
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 实例 ID |
| `topic` | `string` | 是 | Topic 名称 |
| `msgId` | `string` | 是 | 消息 ID |
| `consumerGroup` | `string` | 是 | 消费组名称 |
| `clientId` | `string` | 是 | 在线消费客户端 ID |

**Response `data`:** `DirectConsumeMessageResult`

| 字段 | 类型 | 说明 |
|------|------|------|
| `consumeResult` | `string` | 直消费结果；Apache 路径为 Broker 的 `ConsumeMessageDirectlyResult` 名（`CR_SUCCESS` 等），Aliyun 为 `CR_SUCCESS`/`CR_FAILED`，Tencent 因 OpenAPI 不回传消费结果固定为 `REQUEST_ACCEPTED`，实际语义见 `remark` |
| `remark` | `string` | 结果说明；Apache 路径取自 Broker，云厂商路径取自云 OpenAPI 应答（含 `requestId`） |
| `spentTimeMillis` | `number` | 执行耗时（毫秒）；云厂商路径为 Studio 侧测得的 OpenAPI 调用耗时 |
| `order` | `boolean` | 是否为顺序消费（云厂商路径固定 `false`） |
| `autoCommit` | `boolean` | 客户端是否启用自动提交（云厂商路径固定 `false`） |

### 8.8 查询历史

消息与轨迹查询的持久化历史：最近执行的查询及其结果快照被保存下来，供回放与审计。列表接口
`pageSize` 上限 100；时间字段 `queriedAt` 为 ISO 8601。

#### 8.8.1 获取消息查询历史

```
GET /api/query-history/messages?clusterId={clusterId}&queryType={queryType}&search={search}&page={page}&pageSize={pageSize}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `clusterId` | `string` | 否 | 按集群过滤 |
| `queryType` | `string` | 否 | 按查询类型过滤（创建查询时的类型，如 `msgId` / `uniqueKey` / `key` / `topic`） |
| `search` | `string` | 否 | 模糊搜索 |
| `page` | `number` | 否 | 页码，默认 1（小于 1 返回 400 `page must be at least 1`） |
| `pageSize` | `number` | 否 | 每页条数，默认 20（1-100，越界返回 400） |

三个过滤参数都会先 `trim`，空白等价于不传。

**Response `data`:** `PageResult<MessageQueryHistory>`

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `number` | 历史记录 ID |
| `queryType` | `string` | 查询类型 |
| `topic` | `string` | 查询的 Topic |
| `msgId` | `string` | 查询的消息 ID（msgId 路径时） |
| `tag` | `string` | 查询的 Tag |
| `messageKey` | `string` | 查询的业务 Key |
| `startTime` | `number` | 查询窗口开始（Unix 毫秒时间戳） |
| `endTime` | `number` | 查询窗口结束（Unix 毫秒时间戳） |
| `resultCount` | `number` | 结果条数 |
| `clusterId` | `string` | 集群 ID |
| `queriedBy` | `string` | 执行查询的用户 |
| `queriedAt` | `string` | 查询时间 (ISO 8601) |

#### 8.8.2 获取轨迹查询历史

```
GET /api/query-history/traces?clusterId={clusterId}&search={search}&page={page}&pageSize={pageSize}
```

**Query Parameters:** 同 8.8.1（无 `queryType`）。

**Response `data`:** `PageResult<TraceQueryHistory>`

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `number` | 历史记录 ID |
| `msgId` | `string` | 查询的消息 ID |
| `topic` | `string` | 原始 Topic |
| `traceTopic` | `string` | 轨迹 Topic |
| `nodeCount` | `number` | 轨迹节点数 |
| `consumerCount` | `number` | 消费组数 |
| `clusterId` | `string` | 集群 ID |
| `queriedBy` | `string` | 执行查询的用户 |
| `queriedAt` | `string` | 查询时间 (ISO 8601) |

#### 8.8.3 获取查询历史汇总

```
GET /api/query-history/summary?clusterId={clusterId}
```

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `messageQueries` | `number` | 消息查询总数 |
| `traceQueries` | `number` | 轨迹查询总数 |
| `latestQueryAt` | `string` | 最近一次查询时间 (ISO 8601) |

#### 8.8.4 回放消息查询结果

```
GET /api/query-history/messages/:id/results
```

**Path Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `number` | 是 | 消息查询历史 ID |

**Response `data`:** `MessageRecord[]`（同 8.1 的 `MessageRecord` 定义），内容取保存查询时的结果
快照。

历史记录按 `queried_by` 归属当前登录用户：**记录不存在、或属于别人，都返回 404**
（`Query history record not found`）——不做归属泄露。只有记录存在但快照为空、或快照反序列化失败
时，才返回 **空数组**（后者会记一条 warn 日志）。

---

## 9. 死信队列 Dead Letter Queue

DLQ 消息列表、JSON 导出和 Excel 导出在扫描时共享每次请求 **10 MiB 原始消息体**的累积上限。
超过上限会返回 `413` 和提示 `DLQ read exceeds the 10 MiB message body limit; narrow the time range`，
不会返回截断的消息体或部分成功的下载。请缩小时间窗口，或在 JSON 导出中减小 `maxCount`。
Excel 的 `msgIds` 过滤在扫描后执行，因此扫描本身仍受此上限约束。原有条数上限和重发行为不变。
此限制不包含消息属性、客户端已解码的单个拉取批次或并发请求；它不是整个 JVM 的内存上限。

### 9.1 获取 DLQ 列表

```
GET /api/dlq?instanceId={instanceId}&search={keyword}&page={page}&pageSize={pageSize}
```

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 实例 ID（全局唯一字符串） |
| `search` | `string` | 否 | 按 Group 名称或 DLQ Topic 搜索，大小写不敏感 |
| `page` | `number` | 否 | 页码，默认 `1` |
| `pageSize` | `number` | 否 | 每页条数，默认 `20`，最大 `100` |

**Response `data`:** `PageResult<DLQGroup>`

| 字段 | 类型 | 说明 |
|------|------|------|
| `items` | `DLQGroup[]` | 当前页数据 |
| `total` | `number` | 匹配总数 |
| `page` | `number` | 当前页码 |
| `size` | `number` | 当前页大小 |

| 字段 | 类型 | 说明 |
|------|------|------|
| `groupName` | `string` | 消费组名称 |
| `dlqTopic` | `string` | 死信 Topic 名称（格式: `%DLQ%{groupName}`） |
| `messageCount` | `number` | 死信消息数量 |
| `lastEnqueueTime` | `string` | 最后入队时间 (ISO 8601) |
| `retryCount` | `number` | 已重试次数 |
| `status` | `string` | 状态: `ACTIVE` / `EMPTY` / `UNAVAILABLE` |
| `statsAvailable` | `boolean` | 是否成功读取 DLQ Topic 统计信息 |

### 9.2 重发死信消息

```
POST /api/dlq/resend
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 实例 ID（全局唯一字符串） |
| `groupName` | `string` | 是 | 消费组名称 |
| `startTime` | `number` | 否 | 重投时间范围起始（Unix 毫秒时间戳） |
| `endTime` | `number` | 否 | 重投时间范围结束（Unix 毫秒时间戳） |
| `targetTopic` | `string` | 否 | 目标 Topic，不传则重投回原 Topic |

**Response `data`:** `DLQResendResult`

| 字段 | 类型 | 说明 |
|------|------|------|
| `matched` | `number` | 命中的死信消息数 |
| `resent` | `number` | 成功重投条数 |
| `failed` | `number` | 重投失败条数 |
| `outcome` | `string` | 结果: `SUCCESS` / `PARTIAL` / `FAILED` / `NO_MESSAGES` |
| `scanIncomplete` | `boolean` | 是否有部分队列扫描失败 |
| `failedQueueCount` | `number` | 扫描失败的队列数 |
| `failures` | `DLQResendFailure[]` | 逐条失败明细，最多 100 条；无失败时为空数组 |
| `failuresTruncated` | `boolean` | 失败明细是否被截断：失败条数超过 100 时为 `true`，此时 `failed` 仍是真实的失败总数 |

`DLQResendFailure` 的字段：`msgId`（`string`，重投失败的死信消息 ID）、`targetTopic`（`string`，解析出的目标
Topic，未指定 `targetTopic` 时即原 Topic）、`reason`（`string`，归一化后的简短失败原因，最长 256 个 UTF-16 单元；超长时在完整字符边界截断并以 `...` 结尾）。
§9.4「重发选中的死信消息」返回同一结构，两条重投路径共用该 VO。

> **跨集群拒绝（`409`）**：显式传入 `targetTopic` 时，若它解析出的集群不是死信 Topic（`%DLQ%{groupName}`）
> 所属集群的子集，返回 `409 targetTopic resolves to a different cluster than %DLQ%{groupName}; resend rejected: {targetTopic}`
> （`RocketMQDLQProvider.requireSameClusterAsDlqTopic`）。**省略 `targetTopic` 时同样校验**：服务端先按每条死信
> 推断目的地（即其原 Topic），对推断出的每一个目的地跑同一次校验，任一跨集群即整批 `409` 拒绝，
> 不会出现「重投了一半」。§9.4 的按 `msgIds` 重投走同一套校验。

AI / CLI 的 `rmq.message.redelivery_dlq` 工具在执行结果中提供相同的有界 `failures` 明细和
`failuresTruncated` 标记：最多保留 100 条，`failed` 仍为失败总数；`scanIncomplete` 只描述扫描完整性。
无法解析目的 Topic 时，明细省略 `targetTopic`。新服务总是返回这两个字段（无失败时为 `[]` / `false`），
它们在工具 schema 中为可选项，以兼容仅返回聚合字段的旧服务。rmqctl 默认摘要以及 JSON / YAML 输出均保留明细，
不会自动重试。

### 9.3 分页获取死信消息明细

```
GET /api/dlq/{groupName}/messages?instanceId={instanceId}&startTime={ms}&endTime={ms}&page={page}&pageSize={pageSize}
```

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `groupName` | `string` | 是 | 路径参数，消费组名称，需 URL 编码 |
| `instanceId` | `string` | 是 | 实例 ID（全局唯一字符串） |
| `startTime` | `number` | 否 | 起始时间（Unix 毫秒时间戳） |
| `endTime` | `number` | 否 | 结束时间（Unix 毫秒时间戳） |
| `page` | `number` | 否 | 页码，默认 `1`，最小 `1` |
| `pageSize` | `number` | 否 | 每页条数，默认 `20`，范围 `1`–`100` |

**Response `data`:** `PageResult<DLQMessage>`（分页外壳同 §9.1）

#### DLQMessage

| 字段 | 类型 | 说明 |
|------|------|------|
| `msgId` | `string` | 消息 ID |
| `topic` | `string` | 死信 Topic 名称（`%DLQ%{groupName}`） |
| `queueId` | `number` | 队列 ID |
| `offset` | `number` | 队列位点 |
| `storeTime` | `number` | Broker 存储时间（Unix 毫秒时间戳） |
| `reconsumeTimes` | `number` | 已重试次数 |
| `keys` | `string` | 消息 Key，可能为 `null` |
| `body` | `string` | 严格按 UTF-8 解码的消息体；原始字节不是有效 UTF-8 或消息没有 body 时为 `null` |
| `bodyBase64` | `string` | 原始字节的 Base64，供二进制消息无损导出；消息没有 body 时为 `null` |
| `properties` | `Record<string, string>` | 用户属性。已剔除 Broker 系统属性，按 key 排序，最多 `64` 条，单值超过 `1024` 码点时截断并追加 `...` |
| `propertiesTruncated` | `boolean` | 属性条数或单值长度是否触发了上述截断 |

> **时间窗口**：`startTime` / `endTime` 必须同时提供或同时省略（`DLQService.validateTimeRange`）。消息按存储时间在闭区间 `[startTime, endTime]` 内筛选，包括与 `endTime` 同一毫秒的所有消息。省略时服务端使用 `[endTime - 1 小时, endTime]`，`endTime` 再省略则取服务端当前时间。两者都为正数且 `endTime` 必须严格大于 `startTime`，否则返回 `400`。
>
> **扫描上限**：单次扫描最多读取 `5000` 条死信消息（`RocketMQDLQProvider.RESEND_HARD_CAP`），命中该上限或部分队列扫描失败时结果不完整，导出接口通过响应头告知调用方。
>
> **仅自建集群**：DLQ 全部接口只对 `vendor=APACHE` 的实例开放，云实例（Aliyun / Tencent）返回 `501 DLQ operations are not supported for cloud instances`，与 `InstanceCapability.DLQ_MANAGEMENT` 的声明一致。

> `total` 是本次扫描命中的条数而非 DLQ Topic 的全量条数：分页在服务端对扫描结果做内存切片，翻到 `5000` 条之后不会返回更多数据。

### 9.4 重发选中的死信消息

```
POST /api/dlq/resend-selected
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 实例 ID（全局唯一字符串） |
| `groupName` | `string` | 是 | 消费组名称 |
| `msgIds` | `string[]` | 是 | 待重投的消息 ID，`1`–`100` 条，元素不可为空白 |
| `targetTopic` | `string` | 否 | 目标 Topic，不传则重投回原 Topic |

**Response `data`:** `DLQResendResult`（结构同 §9.2）

`targetTopic` 走 §9.2 相同的 `validateResendTargetTopic` 校验：必须是合法 Topic 名、不能是 RocketMQ 系统 / Retry / DLQ Topic，且必须已存在于所选实例上（`autoCreateTopicEnable` 也不会替调用者建 Topic），否则返回 `400`。请求体缺失返回 `400 DLQ resend request is required`；`msgIds` 为空或超过 `100` 条由 Bean Validation 拦截。

### 9.5 导出死信消息（JSON）

```
GET /api/dlq/export?instanceId={instanceId}&groupName={groupName}&startTime={ms}&endTime={ms}&maxCount={n}
```

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 实例 ID（全局唯一字符串） |
| `groupName` | `string` | 是 | 消费组名称 |
| `startTime` | `number` | 否 | 起始时间（Unix 毫秒时间戳） |
| `endTime` | `number` | 否 | 结束时间（Unix 毫秒时间戳） |
| `maxCount` | `number` | 否 | 导出条数上限；省略或 `<= 0` 时取 `5000`，否则取 `min(maxCount, 5000)` |

**Response:** 不走统一 `Result` 外壳，直接返回 `DLQMessage[]` 的 JSON 数组（字段见 §9.3 的 `DLQMessage`），`Content-Type: application/json`，`Content-Disposition: attachment; filename="dlq-{groupName}.json"`。序列化失败返回 `500 Failed to serialize DLQ export`。

### 9.6 导出死信消息（Excel）

```
GET /api/dlq/export-excel?instanceId={instanceId}&groupName={groupName}&startTime={ms}&endTime={ms}&msgIds={id}&msgIds={id}
```

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 实例 ID（全局唯一字符串） |
| `groupName` | `string` | 是 | 消费组名称 |
| `startTime` | `number` | 否 | 起始时间（Unix 毫秒时间戳） |
| `endTime` | `number` | 否 | 结束时间（Unix 毫秒时间戳） |
| `msgIds` | `string[]` | 否 | 只导出选中的消息，最多 `100` 条；省略则导出整个时间窗口 |

**Response:** 不走统一 `Result` 外壳，直接返回 `.xlsx` 字节流，`Content-Type: application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`，`Content-Disposition: attachment; filename="dlq-{groupName}.xlsx"`。工作表名 `DLQ`，列为 `Message ID` / `Topic` / `Queue ID` / `Offset` / `Store Time` / `Reconsume Times` / `Keys` / `Body` / `Body Base64`；原始字节不是有效 UTF-8 时 `Body` 为空，`Body Base64` 保存原始字节，其他情况下该列为空。`Store Time` 按服务端默认时区格式化为 `yyyy-MM-dd HH:mm:ss`。生成失败返回 `502 Failed to export DLQ messages as Excel`。

`msgIds` 使用重复同名参数（`msgIds=a&msgIds=b`）。省略 `msgIds` 才会导出整个时间窗口；显式传入空值（`msgIds=`）会返回 `400`。方括号或点号索引形式（如 `msgIds[]=a`、`msgIds[0]=a` 或 `msgIds.0=a`）也会返回 `400`，避免误将选中消息导出变成整个窗口导出。

> `msgIds` 是在一次上限 `5000` 条的扫描之后再做过滤，因此选中的消息若不在该窗口内不会出现在导出结果里；`X-DLQ-Export-Limit` 恒为 `5000`，不随 `msgIds` 条数变化。

**9.5 / 9.6 共用的导出响应头**

两个导出接口都通过响应头返回扫描完整性元数据（`DlqExportHeaders`），浏览器跨域读取依赖 `CorsConfig` 已把它们列入 `Access-Control-Expose-Headers`：

| 响应头 | 类型 | 说明 |
|------|------|------|
| `X-DLQ-Export-Truncated` | `boolean` | 扫描是否命中条数上限而未读完 |
| `X-DLQ-Export-FailedQueues` | `number` | 扫描失败的队列数，`> 0` 表示结果不完整 |
| `X-DLQ-Export-Limit` | `number` | 本次扫描实际生效的条数上限 |

文件名中的 `"`、反斜杠、控制字符与 `0x7F` 会被替换为 `_`；含非 ASCII 字符时按 RFC 5987 追加 `filename*` 参数，避免浏览器丢失原始字符。

---

## 10. 客户端连接 Clients

### 10.1 获取客户端连接列表

```
GET /api/clients?namesrvAddr={namesrvAddr}&clusterId={clusterId}&type={type}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `namesrvAddr` | `string` | 是 | 页面选中的 NameServer 地址 |
| `clusterId` | `string` | 否 | 按集群过滤 |
| `type` | `string` | 否 | 按类型过滤: `Producer` / `Consumer` |

**Response `data`:** `ClientConnection[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `clientId` | `string` | 客户端 ID |
| `type` | `string` | 类型: `Producer` / `Consumer` |
| `groupOrTopic` | `string` | 消费组名或 Topic 名 |
| `producerGroup` | `string` | Producer Group |
| `protocol` | `string / null` | 可确认的协议: `gRPC` / `Remoting`；未知为 `null` |
| `address` | `string` | 客户端地址 |
| `language` | `string / null` | 客户端语言: `Java` / `Go` / `Python` / `Rust` / `Cpp` / `CSharp` / `NodeJS` / `PHP` |
| `version` | `string / null` | 可确认的 SDK 版本号；未知为 `null` |
| `connectedAt` | `string` | 连接时间 |
| `partial` | `boolean` | 连接扫描不完整（部分查询失败） |
| `clusterName` | `string` | 所属集群名称（显示在第一列） |

消费者查询合并所选 NameServer、集群中的 Broker 和 Proxy 连接，并按客户端及地址去重。
Proxy 地址沿用心跳同步消费组发现机制及 Remoting 管理端口 8080，仅在本次请求内缓存。
现有 Proxy 响应不提供客户端协议，版本号也可能是兼容值；这两项返回 `null`，页面显示 `-`，语言保留实际返回的可识别值。
确认离线返回空列表；查询失败时保留已有行并设置 `partial`，没有可返回的行时返回查询错误。

### 10.2 获取 Producer Group 候选列表

```
GET /api/producer/groups
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 实例 ID |
| `topic` | `string` | 否 | 按 Topic 过滤 Producer Group |
| `query` | `string` | 否 | 按 Group 名称搜索 |
| `limit` | `number` | 否 | 返回上限，默认 `20`；小于 `1` 时按 `1`，大于 `100` 时按 `100` |

**Response `data`:** `string[]`

### 10.3 获取 Producer 连接详情

```
GET /api/producer/connection
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 实例 ID |
| `topic` | `string` | 是 | Topic 名称 |
| `producerGroup` | `string` | 否 | Producer Group；省略时返回该 Topic 的全部 Producer 连接 |

该兼容接口不使用通用 `Result.data` 包装，直接返回 `ProducerConnectionResult`：

| 字段 | 类型 | 说明 |
|------|------|------|
| `connectionSet` | `ProducerConnection[]` | 匹配的 Producer 连接 |
| `summary` | `ProducerConnectionSummary` | 连接完整性和分布摘要 |
| `complete` | `boolean` | 是否覆盖全部可发现的 Broker 与 Producer Group |
| `failedBrokers` | `string[]` | Producer Group 发现失败的 Broker 地址；完整扫描时为空 |
| `failedProducerGroups` | `string[]` | 连接查询失败的 Producer Group；完整扫描时为空 |

省略 `producerGroup` 的 Topic 聚合查询采用部分成功语义：只要至少一个 Broker 可查询，且并非
所有已发现的 Producer Group 都查询失败，就返回可用连接；覆盖缺口通过 `complete=false` 和
失败列表公开。所有 Broker 或所有已发现 Group 都无法查询时仍返回 `502`。显式
`producerGroup` 查询保持原有语义。

#### ProducerConnection

| 字段 | 类型 | 说明 |
|------|------|------|
| `clientId` | `string` | 客户端 ID |
| `clientAddr` | `string` | 客户端地址 |
| `topic` | `string` | Topic 名称 |
| `producerGroup` | `string` | Producer Group |
| `language` | `string` | 客户端语言 |
| `versionDesc` | `string` | 客户端版本 |

#### ProducerConnectionSummary

| 字段 | 类型 | 说明 |
|------|------|------|
| `totalConnections` | `number` | 连接总数 |
| `uniqueClientCount` | `number` | 唯一客户端数 |
| `uniqueAddressCount` | `number` | 唯一地址数 |
| `uniqueLanguageCount` | `number` | 客户端语言种类数 |
| `uniqueVersionCount` | `number` | 客户端版本种类数 |
| `languages` | `{ value: string, count: number }[]` | 按客户端语言统计的分布 |
| `versions` | `{ value: string, count: number }[]` | 按客户端版本统计的分布 |
| `duplicateClientIds` | `string[]` | 重复出现的客户端 ID |
| `warnings` | `string[]` | `NO_CONNECTIONS` / `DUPLICATE_CLIENT_ID` / `MIXED_CLIENT_VERSION` / `INCOMPLETE_CLIENT_METADATA` / `INCOMPLETE_SCAN` |
| `readiness` | `string` | `READY` / `WARNING` / `UNAVAILABLE` |

---

## 11. 告警规则 Alert Rules

### 11.1 获取告警规则列表

```
GET /api/alert-rules
```

**Response `data`:** `AlertRule[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `number` | 规则 ID |
| `domain` | `string` | 告警域: `BUSINESS` / `CLUSTER` |
| `name` | `string` | 规则名称 |
| `metric` | `string` | 监控指标，Prometheus 指标名或语义键（如 `rocketmq_consumer_lag_messages`），可用指标见 native alert metrics 目录 |
| `operator` | `string` | 比较运算符: `>` / `>=` / `<` / `<=` / `==` / `!=` / `UNAVAILABLE` |
| `threshold` | `number` | 阈值 |
| `thresholdUnit` | `string` | 单位文本 |
| `duration` | `string` | 持续时间，Prometheus 时长格式（如 `30s` / `5m` / `1h`） |
| `aggregation` | `string` | 聚合方式: `LAST` / `MAX` / `MIN` / `AVG` / `SUM` |
| `windowSeconds` | `number` | 聚合窗口（秒） |
| `channels` | `string[]` | 通知渠道: `dingtalk` / `sms` / `email` |
| `enabled` | `boolean` | 是否启用 |
| `severity` | `string` | 严重级别: `critical` / `warning` / `info` |
| `brokerName` | `string` | 限定 Broker 名称 |
| `clusterName` | `string` | 限定集群名称 |
| `instanceId` | `string` | 限定实例 ID |
| `consumerGroup` | `string` | 限定消费组 |
| `topic` | `string` | 限定 Topic |
| `consecutiveSamples` | `number` | 触发所需的连续命中样本数 |
| `reminderInterval` | `string` | 提醒间隔，Prometheus 时长格式，默认 `30m` |
| `notificationTemplate` | `string` | 自定义通知模板（≤4000 字符） |
| `lastTriggered` | `string \| null` | 最后触发时间，null 表示未触发 |
| `description` | `string` | 规则描述 |

### 11.2 创建告警规则

```
POST /api/alert-rules/create
```

**Request Body:**

除 `name` 外的字段均可选；`operator` / `duration` / `aggregation` / `severity` / `channels` 等取值
范围与 11.1 的 `AlertRule` 一致，非法值返回 400。

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `name` | `string` | 是 | 规则名称 |
| `metric` | `string` | 否 | 监控指标（服务端按指标目录校验） |
| `operator` | `string` | 否 | 比较运算符 |
| `threshold` | `number` | 否 | 阈值 |
| `duration` | `string` | 否 | 持续时间（Prometheus 时长格式） |
| `channels` | `string[]` | 否 | 通知渠道 |
| `description` | `string` | 否 | 描述 |

**Response `data`:** `AlertRule`

### 11.3 更新告警规则

```
POST /api/alert-rules/update
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `number` | 是 | 规则 ID |
| `name` | `string` | 是 | 规则名称 |

其余字段同 11.2；`id` 缺失或 `name` 为空返回 400。

**Response `data`:** `AlertRule`

### 11.4 切换告警规则启用状态

```
POST /api/alert-rules/toggle
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `number` | 是 | 规则 ID |
| `enabled` | `boolean` | 是 | 启用/禁用 |

**Response `data`:** `AlertRule`

### 11.5 删除告警规则

```
POST /api/alert-rules/delete
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `number` | 是 | 规则 ID |

**Response `data`:** `null`

> `AlertRuleController` 同时挂在 **`/api/alert-rules`** 与 **`/api/business-alert-rules`** 两个前缀
> 上，11.1~11.13 的每个路径都有这份别名。两个前缀只在列表与分页上有差别：`/api/alert-rules` 返回
> **全部告警域**的规则，`/api/business-alert-rules` 只返回 `BUSINESS` 域；其余端点（含
> 11.7~11.13）无论走哪个前缀都固定按 `BUSINESS` 域处理。

### 11.6 分页获取告警规则

```
GET /api/alert-rules/page?search={search}&enabled={enabled}&page={page}&pageSize={pageSize}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `search` | `string` | 否 | 按名称模糊搜索 |
| `enabled` | `boolean` | 否 | 按启用状态过滤 |
| `page` | `number` | 否 | 页码，默认 1 |
| `pageSize` | `number` | 否 | 每页条数，默认 20 |

**Response `data`:** `PageResult<AlertRule>`（同 11.1 的 `AlertRule` 定义）。

### 11.7 获取告警规则运行时状态

```
GET /api/alert-rules/runtime
```

固定返回 `BUSINESS` 域的规则运行时状态。

**Response `data`:** `AlertRuleRuntime[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `ruleId` | `number` | 规则 ID |
| `fingerprint` | `string` | 运行时状态指纹 |
| `status` | `string` | 状态: `OK` / `PENDING` / `FIRING` / `RESOLVED` / `ACKED` |
| `consecutiveHits` | `number` | 连续命中次数 |
| `currentValue` | `number` | 当前指标值 |
| `lastNotifiedAt` | `string` | 最近通知时间 (ISO 8601) |
| `nextReminderAt` | `string` | 下次提醒时间 (ISO 8601) |

### 11.8 导出告警规则（YAML）

```
GET /api/alert-rules/export
```

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `rules` | `string` | 规则的 Prometheus YAML 文本 |

### 11.9 导出告警规则（传输格式）

```
GET /api/alert-rules/transfer
```

固定导出 `BUSINESS` 域。

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `version` | `number` | 传输格式版本，当前为 `1` |
| `domain` | `string` | 告警域: `BUSINESS` / `CLUSTER` |
| `rules` | `object[]` | 规则数组，元素即 11.2 的请求体（可用 11.13 的 import 端点回导） |

### 11.10 测试告警规则

```
POST /api/alert-rules/test
```

**Request Body:** 同 11.2 的创建请求（缺失返回 400 `Alert rule request is required`）。请求体先过
原生告警指标目录校验，指标键不合法直接 400。

对规则当前绑定的指标与实例执行一次采样评估，不落库、不发通知。

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `samples` | `object[]` | 采样结果：`{ labels, availability, currentValue, conditionMet, unavailableReason }` |

### 11.11 批量切换告警规则启用状态

```
POST /api/alert-rules/bulk-toggle
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `ids` | `number[]` | 是 | 规则 ID 列表，元素不得为 `null` |
| `enabled` | `boolean` | 是 | 启用/禁用 |

单条失败不中断整批：找不到的规则记入 `failures`（`Alert rule not found`），其余照常变更。

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `succeededIds` | `number[]` | 成功的规则 ID |
| `failures` | `Record<number, string>` | 失败明细：`{ 规则ID: 原因 }` |
| `updatedRules` | `AlertRule[]` | 变更后的规则记录 |

### 11.12 批量删除告警规则

```
POST /api/alert-rules/bulk-delete
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `ids` | `number[]` | 是 | 规则 ID 列表，元素不得为 `null` |

删除规则时一并清掉它的运行时状态记录，并逐条写审计（`DELETE_ALERT_RULE`）。

**Response `data`:** 同 11.11（`updatedRules` 为删除后的存量规则）。

### 11.13 导入告警规则

```
POST /api/alert-rules/import
```

**Request Body:** 11.9 的传输格式（`{ version, domain, rules[] }`），`rules` 元素不得为 `null`。
固定导入到 `BUSINESS` 域。

**Response `data`:** `AlertRule[]`（导入后的规则记录）。

---

## 12. 系统告警 System Alerts

### 12.1 获取系统告警列表

```
GET /api/system-alerts?level={level}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `level` | `string` | 否 | 按级别过滤: `error` / `warning` / `info` |

**Response `data`:** `SystemAlert[]`

> 最多返回**最新 100 条**匹配记录（与分页端点同一个上限）；`rmq_system_alert` 没有保留期清理，
> 无界读取会随表一起增长，需要完整视图走分页端点 `GET /api/system-alerts/page`。

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `number` | 告警 ID |
| `level` | `string` | 级别: `error`（严重） / `warning`（警告） / `info`（信息） |
| `title` | `string` | 告警标题 |
| `description` | `string` | 告警详情 |
| `time` | `string` | 触发时间 (ISO 8601) |
| `acknowledged` | `boolean` | 是否已确认 |
| `acknowledgedBy` | `string` | 确认人 |
| `acknowledgedAt` | `string` | 确认时间 (ISO 8601) |
| `domain` | `string` | 告警域: `BUSINESS` / `CLUSTER` |
| `ruleId` | `number` | 命中的规则 ID |
| `fingerprint` | `string` | 告警指纹 |
| `transition` | `string` | 状态迁移描述 |
| `instanceId` | `string` | 关联实例 ID |
| `currentValue` | `number` | 触发时的指标值 |
| `notificationSuppressed` | `boolean` | 通知是否被抑制 |
| `suppressionCauseAlertId` | `number` | 触发抑制的根因告警 ID |
| `suppressionReason` | `string` | 抑制原因说明 |
| `labels` | `Record<string, string>` | 附加标签 |

### 12.2 确认告警

```
POST /api/system-alerts/acknowledge
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `number` | 是 | 告警 ID |

**Response `data`:** `SystemAlert`

### 12.3 清除已确认告警

```
POST /api/system-alerts/clear-acknowledged
```

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `cleared` | `number` | 清除数量 |

### 12.4 分页获取系统告警

```
GET /api/system-alerts/page?level={level}&domain={domain}&instanceId={instanceId}&transition={transition}&labelKey={labelKey}&labelValue={labelValue}&from={from}&to={to}&notificationSuppressed={suppressed}&page={page}&pageSize={pageSize}
```

**Query Parameters:** 全部可选。

| 参数 | 类型 | 说明 |
|------|------|------|
| `level` | `string` | 按级别过滤: `error` / `warning` / `info` |
| `domain` | `string` | 按告警域过滤: `BUSINESS` / `CLUSTER` |
| `instanceId` | `string` | 按实例过滤 |
| `transition` | `string` | 按状态迁移过滤 |
| `labelKey` / `labelValue` | `string` | 按标签键值过滤 |
| `from` / `to` | `string` | 时间范围 (ISO 8601) |
| `notificationSuppressed` | `boolean` | 是否只看被抑制通知的告警 |
| `page` / `pageSize` | `number` | 分页，默认 1 / 20 |

**Response `data`:** `PageResult<SystemAlert>`（同 12.1 的 `SystemAlert` 定义）。

### 12.5 获取关联告警

```
GET /api/system-alerts/:id/related
```

**Response `data`:** `SystemAlert[]`（同 12.1 的 `SystemAlert` 定义）：另一告警域（`BUSINESS` ↔
`CLUSTER`）中可能引发或关联本告警的记录——包括抑制来源（`suppressionCauseAlertId` 指向的记录），
以及同实例在告警时间前后 30 分钟内处于 `FIRING` 的相关告警（该窗口最多取 100 条）。两路结果按
告警 ID 去重，抑制来源排在前面。告警不存在时返回 404（`System alert not found`）。

### 12.6 获取告警的通知投递记录

```
GET /api/system-alerts/:id/deliveries
```

**Response `data`:** `NotificationDelivery[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `number` | 投递记录 ID |
| `channel` | `string` | 通知渠道 |
| `status` | `string` | 状态: `PENDING` / `SENDING` / `DELIVERED` / `RETRY_WAIT` / `FAILED` |
| `attemptCount` | `number` | 已尝试次数 |
| `nextAttemptAt` | `string` | 下次尝试时间 (ISO 8601) |
| `lastError` | `string` | 最近失败原因 |
| `deliveredAt` | `string` | 成功投递时间 (ISO 8601) |

### 12.7 分页获取通知投递记录

```
GET /api/system-alerts/deliveries/page?channel={channel}&status={status}&instanceId={instanceId}&search={search}&from={from}&to={to}&page={page}&pageSize={pageSize}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `channel` | `string` | 否 | 按通知渠道过滤 |
| `status` | `string` | 否 | 按投递状态过滤（同 12.6） |
| `instanceId` | `string` | 否 | 按关联实例过滤 |
| `search` | `string` | 否 | 模糊搜索 |
| `from` | `string` | 否 | 时间范围起点 (ISO 8601) |
| `to` | `string` | 否 | 时间范围终点 (ISO 8601) |
| `page` | `number` | 否 | 页码，默认 1 |
| `pageSize` | `number` | 否 | 每页条数，默认 20 |

**Response `data`:** `PageResult<NotificationDeliveryPage>`

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `number` | 投递记录 ID |
| `alertId` | `number` | 关联告警 ID |
| `channel` | `string` | 通知渠道 |
| `status` | `string` | 状态（同 12.6） |
| `attemptCount` | `number` | 已尝试次数 |
| `nextAttemptAt` | `string` | 下次尝试时间 (ISO 8601) |
| `lastError` | `string` | 最近失败原因 |
| `deliveredAt` | `string` | 成功投递时间 (ISO 8601) |
| `createdAt` | `string` | 创建时间 (ISO 8601) |
| `messageContent` | `string` | 通知内容 |
| `alertTitle` | `string` | 告警标题 |
| `alertDomain` | `string` | 告警域: `BUSINESS` / `CLUSTER` |
| `transition` | `string` | 状态迁移描述 |
| `instanceId` | `string` | 关联实例 ID |

### 12.8 重试单条失败投递

```
POST /api/system-alerts/deliveries/:deliveryId/retry
```

**Response `data`:** `null`

### 12.9 批量重试失败投递

```
POST /api/system-alerts/deliveries/retry
```

**Request Body:** `number[]`（投递记录 ID 列表，须含 1-100 个 ID；缺失、为空或超过 100 个返回
400）。

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `succeededIds` | `number[]` | 重试成功的投递 ID |
| `failures` | `Record<number, string>` | 失败明细：`{ 投递ID: 原因 }` |

### 12.10 获取原生告警指标目录

```
GET /api/native-alert-metrics?instanceId={instanceId}&domain={domain}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 是 | 实例标识 |
| `domain` | `string` | 是 | 告警域: `BUSINESS` / `CLUSTER` |

**Response `data`:** `NativeAlertMetricInfo[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `key` | `string` | 语义指标键 |
| `label` | `string` | 显示名 |
| `thresholdUnit` | `string` | 阈值单位 |
| `supportsConsumerGroup` | `boolean` | 是否支持按消费组细分 |

### 12.11 获取指标采集器状态

```
GET /api/alert-collector-status
```

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `collectionInterval` | `string` | 采集间隔 |
| `clusterCollectorCount` | `number` | 集群域采集器数量 |
| `businessCollectorCount` | `number` | 业务域采集器数量 |

### 12.12 获取静默窗口列表

```
GET /api/alert-silences
```

**Response `data`:** `AlertSilence[]`（同 12.13 的单条定义，未分页）。

### 12.13 分页获取静默窗口列表

```
GET /api/alert-silences/page?page={page}&pageSize={pageSize}
```

**Query Parameters:** `page` 默认 1，`pageSize` 默认 20。

**Response `data`:** `PageResult<AlertSilence>`

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `number` | 静默窗口 ID |
| `domain` | `string` | 告警域: `BUSINESS` / `CLUSTER` |
| `ruleId` | `number` | 限定的规则 ID |
| `instanceId` | `string` | 限定的实例 ID |
| `labels` | `Record<string, string>` | 限定的标签集 |
| `startsAt` | `string` | 开始时间 (ISO 8601) |
| `endsAt` | `string` | 结束时间 (ISO 8601) |
| `recurrence` | `string` | 重复策略: `ONCE` / `DAILY` / `WEEKLY` |
| `timeZone` | `string` | 时区 |
| `recurrenceDays` | `number[]` | 周重复的星期（1-7） |
| `recurrenceUntil` | `string` | 重复截止时间 (ISO 8601) |
| `reason` | `string` | 静默原因 |
| `createdBy` | `string` | 创建人 |

### 12.14 创建静默窗口

```
POST /api/alert-silences
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `domain` | `string` | 否 | 告警域 |
| `ruleId` | `number` | 否 | 限定的规则 ID |
| `instanceId` | `string` | 否 | 限定的实例 ID |
| `labels` | `Record<string, string>` | 否 | 限定的标签集 |
| `startsAt` | `string` | 是 | 开始时间 (ISO 8601 含时区偏移)；缺失返回 400 `startsAt is required` |
| `endsAt` | `string` | 是 | 结束时间 (ISO 8601 含时区偏移)；缺失返回 400 `endsAt is required` |
| `recurrence` | `string` | 否 | 重复策略: `ONCE` / `DAILY` / `WEEKLY` |
| `timeZone` | `string` | 否 | 时区 |
| `recurrenceDays` | `number[]` | 否 | 周重复的星期（1-7） |
| `recurrenceUntil` | `string` | 否 | 重复截止时间 (ISO 8601) |
| `reason` | `string` | 否 | 静默原因 |

**Response `data`:** `AlertSilence`

### 12.15 删除静默窗口

```
DELETE /api/alert-silences/:id
```

**Response `data`:** `null`

### 12.16 获取告警规则资产清单

```
GET /api/alert-rules/assets
```

返回随 Studio 一起发布的每一份 RocketMQ Prometheus 告警规则 YAML 的元信息。

**Response `data`:** `AlertRuleAssetInfo[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `name` | `string` | 资产名称 |
| `group` | `string` | 资产分组 |
| `ruleCount` | `number` | 内含规则数 |
| `severities` | `string[]` | 覆盖的严重级别 |

### 12.17 获取告警规则资产 YAML

```
GET /api/alert-rules/assets/:name
```

**Response `data`:** `string`（资产 YAML 文本）。资产名不存在返回 **404**。

### 12.18 导出告警规则资产

```
GET /api/alert-rules/assets/:name/export
```

**Response:** 不走 `Result` 包装，直接返回 `application/x-yaml` 文件下载
（`Content-Disposition: attachment`，文件名 `{name}.yaml`）。资产名不存在返回 **404**。

---

## 13. 审计日志 Audit

### 13.1 获取审计日志列表

```
GET /api/audit-logs?page={page}&pageSize={pageSize}&search={search}&operator={operator}&operationType={type}&resourceType={resourceType}&target={target}&clusterId={clusterId}&clusterIdMissing={missing}&startDate={start}&endDate={end}&result={result}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `page` | `number` | 否 | 页码，默认 1 |
| `pageSize` | `number` | 否 | 每页条数，默认 20 |
| `search` | `string` | 否 | 模糊搜索（匹配 operator / target / detail） |
| `operator` | `string` | 否 | 操作人过滤，使用等值匹配而非模糊搜索；取值来自筛选项接口的 `operators` |
| `operationType` | `string` | 否 | 操作类型过滤 |
| `resourceType` | `string` | 否 | 资源类型过滤 |
| `target` | `string` | 否 | 操作对象精确过滤，使用等值匹配而非模糊搜索 |
| `clusterId` | `string` | 否 | 集群 ID 过滤 |
| `clusterIdMissing` | `boolean` | 否 | 默认 `false`；为 `true` 时只返回集群 ID 为 null 或空字符串的记录，并忽略 `clusterId` |
| `startDate` | `string` | 否 | 开始日期 (YYYY-MM-DD) |
| `endDate` | `string` | 否 | 结束日期 (YYYY-MM-DD) |
| `result` | `string` | 否 | 结果过滤，传入筛选项接口返回的原始值 |

`startDate` 或 `endDate` 格式错误，以及 `startDate` 晚于 `endDate` 时，接口返回 HTTP 400。

资源操作时间线使用 `resourceType + target + clusterId` 作为资源身份。对于没有集群范围的记录，
省略 `clusterId` 并传入 `clusterIdMissing=true`。

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `items` | `AuditRecord[]` | 记录列表 |
| `total` | `number` | 总条数 |
| `page` | `number` | 当前页码 |
| `size` | `number` | 每页条数 |

#### AuditRecord

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `string` | 记录 ID |
| `timestamp` | `string` | 操作时间（`YYYY-MM-DD HH:mm:ss`） |
| `operator` | `string` | 操作人（如 `admin`, `ops-zhang`, `system`） |
| `operationType` | `string` | 持久化的操作类型代码，如 `CREATE_TOPIC` / `RESET_OFFSET` |
| `resourceType` | `string` | 资源类型代码，如 `TOPIC` / `GROUP` / `CLUSTER` |
| `target` | `string \| null` | 操作对象，无操作对象时为 `null` |
| `clusterId` | `string \| null` | 所属集群 ID，无集群上下文时为 `null` |
| `detail` | `string` | 详细描述 |
| `result` | `string` | 持久化的结果代码，如 `SUCCESS` / `FAILED` / `PARTIAL` |
| `errorMessage` | `string` | 失败或部分成功时的错误信息 |

### 13.2 获取审计日志筛选项

```
GET /api/audit-logs/filter-options
```

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `operators` | `string[]` | 数据库中已存在的操作人原始值 |
| `operationTypes` | `string[]` | 数据库中已存在的操作类型原始值 |
| `resourceTypes` | `string[]` | 数据库中已存在的资源类型原始值 |
| `clusterIds` | `string[]` | 数据库中已存在的非空集群 ID |
| `results` | `string[]` | 数据库中已存在的结果原始值 |

筛选项保留数据库中的原始值，请将选中值原样传入列表或导出接口。

### 13.3 导出审计日志

```
GET /api/audit-logs/export?search={search}&operator={operator}&operationType={type}&resourceType={resourceType}&target={target}&clusterId={clusterId}&clusterIdMissing={missing}&startDate={start}&endDate={end}&result={result}
```

查询参数与列表接口相同，但不包含 `page` 和 `pageSize`。接口返回全部匹配记录，不受当前表格分页影响。

**Response `data`:** 带 UTF-8 BOM 的 CSV 字符串。CSV 字段使用双引号包裹，并转义逗号、双引号和换行符。以 `=`、`+`、`-`、`@`、制表符或换行符开头的字段会添加单引号前缀，避免电子表格将其作为公式执行。

`startDate` 或 `endDate` 格式错误，以及 `startDate` 晚于 `endDate` 时，接口返回 HTTP 400。

### 13.4 清理审计日志

```
POST /api/audit-logs/cleanup
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `beforeDays` | `number` | 否 | 清理多少天之前的日志，缺省 `30`，最大 `365` |

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `deleted` | `number` | 本次清理删除的记录数 |
| `truncated` | `boolean` | 为 `true` 表示本次清理达到单次上限即停、仍有更早的记录留存；重复调用直到返回 `false` 即清完 |

---

## 14. 系统设置 Settings

### 14.1 获取通用设置

```
GET /api/settings/general
```

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `theme` | `string` | 主题: `light` / `dark` / `system` |
| `compact` | `boolean` | 紧凑模式 |
| `desktopNotify` | `boolean` | 桌面通知 |
| `notifySound` | `boolean` | 通知声音 |
| `sessionTimeout` | `number` | 会话超时（分钟，5-1440） |
| `sessionIdleTimeout` | `number?` | 会话空闲超时（分钟）；`null` = 未设置，按服务端默认 **0（关闭）** 处理，`0` = 只按绝对超时判定，1~9 按 10 分钟生效，上限 1440 |
| `requireLogin` | `boolean` | 是否需要登录 |
| `llmProvider` | `string` | LLM 提供商: `openai` / `azure` / `anthropic` / `deepseek` / `tongyi` / `ollama` / `bedrock` |
| `apiKeyConfigured` | `boolean` | 是否已配置 API Key；响应不会返回密钥内容 |
| `model` | `string` | 模型名称 |
| `baseUrl` | `string` | Base URL |

### 14.2 保存通用设置

```
POST /api/settings/general/save
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `theme` | `string` | 是 | 主题: `light` / `dark` / `system` |
| `compact` | `boolean` | 是 | 紧凑模式 |
| `desktopNotify` | `boolean` | 是 | 桌面通知 |
| `notifySound` | `boolean` | 是 | 通知声音 |
| `sessionTimeout` | `number` | 是 | 会话超时（分钟，5-1440） |
| `sessionIdleTimeout` | `number` | 否 | 会话空闲超时（分钟，0-1440）；**省略 = 保留当前值**（老客户端不传也不会被重置），`0` = 关闭空闲判定 |
| `requireLogin` | `boolean` | 是 | 是否需要登录 |
| `llmProvider` | `string` | 是 | LLM 提供商 |
| `apiKey` | `string` | 否 | 新 API Key；省略或传空值时保留现有密钥 |
| `clearApiKey` | `boolean` | 否 | 传 `true` 时显式清除现有密钥，优先级高于 `apiKey` |
| `model` | `string` | 是 | 模型名称 |
| `baseUrl` | `string` | 是 | Base URL |
| `preserveLlmConfig` | `boolean` | 否 | 默认 `false`；通用设置表单传 `true`，保留服务端当前 AI 配置 |

`preserveLlmConfig=true` 时，请求中的 AI 字段（包括 API Key 及其清空标记）不会覆盖当前值；原有必填字段校验不变。省略该标记或传 `false` 时维持原完整更新契约。控制台通用表单使用该标记，AI 表单只修改 AI 配置，两条路径的读、合并和保存在单个服务进程内串行执行。这不提供跨进程的版本冲突检测；旧调用方的完整更新仍可能覆盖其他写入。标记不存入设置 JSON，也不出现在读取响应中。

**Response `data`:** `null`

### 14.3 获取数据源选择器列表（未分页）

```
GET /api/settings/datasources
```

用于选择器、下拉框等需要一次性加载全部数据源的场景；不支持 `search`、`type`、`page` 或 `pageSize`。设置页表格应使用 14.4 的分页接口。

**Response `data`:** `DataSource[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `key` | `string` | 数据源 ID |
| `name` | `string` | 名称 |
| `type` | `string` | 类型: `Prometheus` / `VictoriaMetrics` / `Thanos` / `Mimir` / `Cortex` / `ARMS` |
| `url` | `string` | 连接 URL |
| `auth` | `string` | 认证方式: `None` / `Basic Auth` / `Bearer Token` |
| `status` | `string?` | 连接状态，可能为空 |
| `instanceIds` | `string[]?` | 绑定的实例 ID 列表；为空或省略表示全局可用 |

### 14.4 分页获取数据源列表

```
GET /api/settings/datasources/page?search={keyword}&type={type}&page={page}&pageSize={pageSize}
```

用于设置页表格的搜索、类型筛选和分页加载；与 14.3 的未分页 selector endpoint 区分使用。

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `search` | `string` | 否 | 按数据源名称等库存字段搜索 |
| `type` | `string` | 否 | 按数据源类型过滤，值同 `DataSource.type` |
| `page` | `number` | 否 | 页码，默认 `1`，必须大于等于 `1` |
| `pageSize` | `number` | 否 | 每页条数，默认 `20`，范围 `1`-`100` |

**Response `data`:** `PageResult<DataSource>`

| 字段 | 类型 | 说明 |
|------|------|------|
| `items` | `DataSource[]` | 当前页数据，结构同 14.3 |
| `total` | `number` | 匹配筛选条件的数据源总数 |
| `page` | `number` | 当前页码（回显请求中的 `page`） |
| `size` | `number` | 每页条数（回显请求中的 `pageSize`） |

### 14.5 创建数据源

```
POST /api/settings/datasources/create
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `name` | `string` | 是 | 名称 |
| `type` | `string` | 是 | 类型 |
| `url` | `string` | 是 | URL |
| `auth` | `string` | 否 | 认证方式，默认 `None` |

**Response `data`:** `DataSource`

### 14.6 更新数据源

```
POST /api/settings/datasources/update
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `key` | `string` | 是 | 数据源 ID |
| `name` | `string` | 是 | 名称 |
| `type` | `string` | 是 | 类型 |
| `url` | `string` | 是 | URL |
| `auth` | `string` | 否 | 认证方式，默认 `None` |

**Response `data`:** `DataSource`

### 14.7 删除数据源

```
POST /api/settings/datasources/delete
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `key` | `string` | 是 | 数据源 ID |

**Response `data`:** `null`

### 14.8 测试数据源连接

```
POST /api/settings/datasources/test
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `url` | `string` | 是 | 连接 URL |
| `type` | `string` | 是 | 类型 |
| `auth` | `string` | 否 | 认证方式 |

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `success` | `boolean` | 是否连接成功 |
| `message` | `string?` | 错误信息 |

---

## 15. AI 交互

> **Breaking change**：本节 15.1 ~ 15.11 是新增接口，同时**删除**了旧的两个端点
> `POST /api/ai/chat`（单轮 SSE 对话）与 `POST /api/ai/execute`（执行 AI 指令）。
> **不提供兼容层，不做数据迁移。** 直接调用这两个端点的外部脚本会失败，需改用 15.7（发消息）
> 与 15.9（停止）。随端点一起废弃的还有旧 SSE 线格式：`event: message`、`event: enhance`
> 与 `data: [DONE]` 哨兵都不再产生，新客户端遇到它们会显式报错而不是静默结束（见 15.7）。
>
> 会话历史此前只存在于浏览器 `sessionStorage`（关标签页即丢失），现在持久化到
> `rmq_ai_conversation` / `rmq_ai_run` / `rmq_ai_event` 三张表，由启动时的迁移自动建表。
> 旧历史记录不迁移——它本来就按标签页存，没有可迁移的东西。

### 概念模型

三层，与接口层级一一对应：

| 概念 | 说明 | 存储表 |
|------|------|--------|
| **会话 Conversation** | 一次持续的对话容器：标题、归属人、绑定的 RocketMQ 实例、引擎/模型 | `rmq_ai_conversation` |
| **运行 Run** | 会话内的一次执行（一轮问答），有独立状态机、token 统计与停止原因 | `rmq_ai_run` |
| **事件 Event** | Run 产生的一条时间线记录：用户消息、模型推理、正文、工具调用/结果、通知、错误、终态 | `rmq_ai_event` |

**归属与鉴权**：所有接口按调用者身份做 owner 过滤，访问他人的会话或 Run 一律返回 `404`
（而不是 `403`，避免用状态码枚举 id）。写操作（创建会话、发消息、停止、改名、归档、删除）
需要 admin；读操作（列表、详情、时间线、`GET /api/ai/runs/:runId/stream`）任何已登录用户可用。
理由是托管 Agent 的工具调用用**服务端解析出的实例凭据**签名，不是调用者身份，所以能发起 Run
就等于能执行 L2 变更。

**Run 状态机**：`QUEUED` → `RUNNING` → `COMPLETED` / `STOPPED` / `FAILED`，后三者为终态。
同一会话最多只有一个非终态 Run，第二个并发请求返回 `409`。

**生成与 HTTP 连接解耦**：Run 不属于发起它的那个请求。关掉流（或关掉标签页）不会停止生成，
`GET /api/ai/runs/:runId/stream`（15.8）可以重新接上。

### 共用响应结构

**`AiConversationVO`**

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `number` | 会话 ID |
| `title` | `string` | 标题，由首条用户消息前 40 字规则生成，可用 15.4 改名 |
| `owner` | `string` | 归属用户名 |
| `engine` | `string` | 引擎：`http` / `claude-code` / `qoder` |
| `model` | `string` | 模型名 |
| `mode` | `string` | 模式：`chat` / `diagnose` / `manage` / `query` |
| `instanceId` | `string?` | 工具绑定的 RocketMQ 实例；未绑定时为 `null` |
| `runtimeSessionId` | `string?` | 上游 Agent CLI 自己的会话 ID（供 `--resume`）；首轮结束前为 `null` |
| `lastSeq` | `number` | 事件序号高水位缓存，权威值是 `MAX(rmq_ai_event.seq)`；不会为 `null`（默认 `0`） |
| `archived` | `boolean` | 是否已归档 |
| `createdAt` | `string` | 创建时间（ISO-8601，无时区偏移的 UTC） |
| `updatedAt` | `string` | 最后更新时间，格式同上 |

**`AiRunVO`**

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `number` | Run ID |
| `conversationId` | `number` | 所属会话 ID |
| `turn` | `number` | 会话内的轮次，从 1 开始，`(conversationId, turn)` 唯一 |
| `status` | `string` | `QUEUED` / `RUNNING` / `COMPLETED` / `STOPPED` / `FAILED` |
| `engine` | `string` | **准入时固化的快照**，之后改设置不会改写历史 |
| `model` | `string` | 同上 |
| `startedAt` | `string?` | 开始时间 |
| `finishedAt` | `string?` | 结束时间 |
| `durationMs` | `number?` | 耗时（毫秒） |
| `inputTokens` | `number?` | 输入 token 数 |
| `outputTokens` | `number?` | 输出 token 数 |
| `stopReason` | `string?` | 非成功终态的原因：`USER_STOP` / `SHUTDOWN` / `TIMEOUT` / `OUTPUT_LIMIT` / `PROVIDER_ERROR` / `SERVER_RESTART` / `OVERLOADED` / `ORPHANED` |
| `errorCode` | `string?` | 失败时的错误码 |
| `errorMessage` | `string?` | 失败时的错误信息 |

**`AiActiveRunRef`**：`{ "id": number, "status": "QUEUED" | "RUNNING" }`，仅暴露非终态 Run。

### 15.1 创建 AI 会话

```
POST /api/ai/conversations
```

**Request Body:**（两个字段均可选，请求体本身也可省略）

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `instanceId` | `string` | 否 | Agent 工具绑定的 RocketMQ 实例（即 `rmqctl --instance-id`），最长 128 字符 |
| `mode` | `string` | 否 | 模式，最长 16 字符；默认 `chat`，未知值报 `400` |

**Response `data`:** `AiConversationVO`

### 15.2 获取 AI 会话列表

```
GET /api/ai/conversations?page={page}&size={size}&search={keyword}&archived={archived}
```

只返回调用者自己的会话，按 `gmt_modified desc, id desc` 排序——今天续聊的会话浮到顶部。

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `page` | `number` | 否 | 页码，默认 `1`；小于 1 会被服务端夹到 1，不报 `400` |
| `size` | `number` | 否 | 每页条数，默认 `20`，范围 `1`-`100`，越界同样夹取 |
| `search` | `string` | 否 | 标题子串匹配；LIKE 通配符 `\`、`%`、`_` 会被转义，全空白视为不过滤 |
| `archived` | `boolean` | 否 | `true` 只看已归档，`false` 只看未归档，省略表示两者都要 |

**Response `data`:** `PageResult<AiConversationListItemVO>`

| 字段 | 类型 | 说明 |
|------|------|------|
| `items` | `object[]` | 当前页数据 |
| `items[].id` | `number` | 会话 ID |
| `items[].title` | `string` | 标题 |
| `items[].engine` | `string` | 引擎 |
| `items[].model` | `string` | 模型 |
| `items[].mode` | `string` | 模式 |
| `items[].instanceId` | `string?` | 绑定实例 |
| `items[].lastRunId` | `number?` | 最新一次 Run 的 ID；从未使用过的会话为 `null` |
| `items[].lastRunStatus` | `string?` | 最新一次 Run 的状态，供列表直接显示 |
| `items[].updatedAt` | `string` | 最后更新时间 |
| `items[].createdAt` | `string` | 创建时间 |
| `total` | `number` | 匹配条件的总数 |
| `page` | `number` | 当前页码 |
| `size` | `number` | 每页条数 |

### 15.3 获取 AI 会话详情

```
GET /api/ai/conversations/:id
```

比列表多带一个「仍在生成的 Run」，好让刷新后的页面重新接上流，而不是显示一份看着像已结束
的转录。

**Path Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `number` | 是 | 会话 ID |

**Response `data`:** `AiConversationVO` 的全部字段，另加：

| 字段 | 类型 | 说明 |
|------|------|------|
| `activeRun` | `AiActiveRunRef?` | 处于 `QUEUED`/`RUNNING` 的 Run；会话空闲时为 `null` |

**错误：** `404` —— id 不存在，**或**属于别人（两种情况返回同一个状态码）。

### 15.4 更新 AI 会话（重命名 / 归档）

```
PATCH /api/ai/conversations/:id
```

**Request Body:**（省略的字段保持原值）

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `title` | `string` | 否 | 新标题，最长 512 字符 |
| `archived` | `boolean` | 否 | 是否归档 |

一次什么都没改的更新**不会**推高 `gmt_modified`，否则把会话改成它已有的标题就会重排列表。

> **关于 `PATCH` 的刻意偏离**：这是全仓库第一个也是唯一一个 `PATCH`（`DELETE` **不算**偏离，仓库
> 已有 `DELETE /api/proxies/addresses`、`DELETE /api/alert-silences/:id` 两处先例），刻意偏离本文档
> 开头「GET + POST 风格」的约定。理由是局部更新语义：请求体里**省略**的字段保持原值，「只改标题」
> 与「只归档」是同一个端点的两种调用；换成 POST + 动词路径就得拆成 `/rename` 与 `/archive` 两个
> 端点，或者用 body 里的 `null` 表达「不改」，两者都更别扭。
>
> 若维护者希望全仓风格统一，改回 `POST /api/ai/conversations/update`（`id` 放 body）即可，
> **权限行为完全不变**：`AuthInterceptor.requiresAdmin` 对非 `GET`/`HEAD`/`OPTIONS` 的请求，只有
> 落在 `READER_POST_PATHS` 白名单里的 `POST` 才放行给 reader，而 `PATCH` 因为不是 `POST` 一律要求
> admin——两种写法都是 admin-only，前提是新路径不进那个白名单。

**Response `data`:** `AiConversationVO`

**错误：** `404` —— id 不存在或属于别人。

### 15.5 删除 AI 会话

```
DELETE /api/ai/conversations/:id
```

硬删除。服务端先停掉进行中的 Run，再按 events → runs → conversation 的顺序删除（本项目不声明
外键，级联由代码保证），最后清掉该会话的 Agent workspace（里面含 `claude` 的 resume 状态）。

**Response `data`:** `null`

**错误：** `404` —— id 不存在或属于别人。

### 15.6 获取会话时间线

```
GET /api/ai/conversations/:id/events?after={seq}&limit={limit}
```

按 `seq` 游标分页：`after` 是**排他**下界，响应里的 `nextAfter` 是下一页的游标，到尾时为 `null`。

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `after` | `number` | 否 | 只返回 `seq > after` 的事件，默认 `0`（即从头开始） |
| `limit` | `number` | 否 | 每页条数，默认 `200`，服务端上限 `500` |

**Response `data`:** `AiTimelineVO`

| 字段 | 类型 | 说明 |
|------|------|------|
| `items` | `object[]` | 时间线条目 |
| `items[].id` | `number` | 事件行 ID |
| `items[].turn` | `number` | 所属轮次 |
| `items[].seq` | `number` | 会话内单调递增序号，重连游标用的就是它 |
| `items[].createdAt` | `string` | 落库时间 |
| `items[].runId` | `number` | 产生该事件的 Run，**永不为 null** |
| `items[].event` | `object` | **已反序列化**的事件体，不是原始的 `type` + `payload` 两列 |
| `nextAfter` | `number?` | 下一页游标（本页最后一行的 `seq`），到尾时为 `null` |
| `activeRun` | `AiActiveRunRef?` | 仍在生成的 Run，空闲时为 `null` |

**`items[].event` 的类型判别**：`type` 字段取值如下，各类型的字段与 15.7 的同名 live 事件一致
（差异见「相对 live 事件的差异」一列）：

| `type` | 说明 | 相对 live 事件的差异 |
|--------|------|---------------------|
| `user` | 用户消息，`{ text, enhancedPrompt? }` | live 侧没有对应帧（用户消息不回流） |
| `thinking` | 模型推理或 prompt 增强改写，`{ text, source }` | 正文字段叫 `text`，live 侧叫 `content` |
| `text` | 助手正文，`{ text }` | live 侧是增量 `text_delta.content`，落库时相邻片段已合并 |
| `tool_use` | 工具调用，`{ tcId, tool, input }` | live 侧叫 `tool_start` |
| `tool_result` | 工具结果，`{ tcId, tool, output, outputBytes, truncated, success, durationMs?, error? }` | live 侧叫 `tool_done` |
| `notice` | 运行时通知，`{ level, message }` | 同形 |
| `error` | 错误，`{ code, message, hint? }` | 同形 |
| `run_status` | 终态，`{ status, reason? }` | live 侧是 `run_finished`；终态**要**落库，好让重载的会话不 join Run 表也能显示「已停止」 |

`run_started` / `run_finished` 不落库（Run 行才是真相）。无法解码的历史行会被替换成一条
`warn` 级 `notice` 占位，而不是让整条时间线失败。

**示例：**

```json
{
  "items": [
    {
      "id": 9001,
      "turn": 3,
      "seq": 41,
      "createdAt": "2026-09-18T04:12:33",
      "runId": 41,
      "event": { "type": "user", "text": "查看集群状态" }
    },
    {
      "id": 9002,
      "turn": 3,
      "seq": 42,
      "createdAt": "2026-09-18T04:12:34",
      "runId": 41,
      "event": {
        "type": "tool_result",
        "tcId": "toolu_01A",
        "tool": "rmq.topic.list",
        "output": "{\"items\":[{\"name\":\"StudioTest\"}]}",
        "outputBytes": 33,
        "truncated": false,
        "success": true,
        "durationMs": 212
      }
    },
    {
      "id": 9003,
      "turn": 3,
      "seq": 43,
      "createdAt": "2026-09-18T04:12:41",
      "runId": 41,
      "event": { "type": "run_status", "status": "COMPLETED" }
    }
  ],
  "nextAfter": null,
  "activeRun": null
}
```

**错误：** `404` —— id 不存在或属于别人。

### 15.7 发送消息并流式返回

```
POST /api/ai/conversations/:id/messages
```

发送一轮用户消息，并以 SSE 流式返回它开启的 Run。**这是 `POST /api/ai/chat` 的替代者。**

准入在返回前完成：用户消息已落库、`run_started` 已发布，所以开始读 body 的客户端不可能漏掉
第一帧。

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `message` | `string` | 是 | 用户消息，非空，最长 8192 字符 |
| `model` | `string` | 否 | 覆盖本轮模型，最长 128 字符；Run 行会快照它 |
| `engine` | `string` | 否 | 覆盖本轮引擎（`http` / `claude-code` / `qoder`），最长 16 字符 |
| `mode` | `string` | 否 | 覆盖本轮模式，最长 16 字符 |
| `enhance` | `boolean` | 否 | 是否先做 prompt 增强改写；改写过程以 `source: "enhance"` 的 `thinking` 帧流回，默认 `false` |
| `resume` | `boolean` | 否 | 是否复用上游会话。**省略 = 沿用会话自身状态**，`false` = 强制开新会话，`true` = 强制复用。CLI 引擎（`claude-code` / `qoder`）表现为是否带 `--resume`；**`http` 引擎表现为是否随本轮携带此前对话历史**——`false` 只发本轮提问，省略或 `true` 时附带**有界**历史（读当前 run `start_seq` 之前最近 200 条事件，最多 16 轮 / 64 KiB UTF-8，只取完整的用户问题与助手文本，超预算整轮丢弃） |

> `http` 引擎的历史只作为普通 `user` / `assistant` 消息附带，不取得系统提示词的权限；历史超过 64 条、
> 或累计超过出站上下文预算时按 **400** 拒绝（与 `AiPayloadGuard` 同一口径）。`resume=false` 只影响
> 本次请求，不删除库里的历史、也不为后续请求建立持久重置点。CLI 引擎与旧的单 prompt HTTP 调用行为不变。

**Response:** `text/event-stream`

响应头：`X-Accel-Buffering: no`、`Cache-Control: no-cache, no-transform`、
`Connection: keep-alive`。服务端每 **15 s** 发一个 `:hb` 心跳注释帧；客户端 idle 超时取 **30 s**
（心跳的 2 倍），超时即判定连接被缓冲或已断开。

**SSE 线格式**：所有领域事件统一走 `event: agent`，具体类型由 payload 里的 `type` 字段判别；
另有 `event: error` 与 `event: done` 两个终态控制帧。

| 事件名 | 含义 |
|--------|------|
| `agent` | 一个领域帧，payload 是下表 8 种 `type` 之一 |
| `error` | 终止性错误，payload 为 `{ code, message, hint?, status? }` |
| `done` | 流结束（**替代旧的 `data: [DONE]` 哨兵**） |
| `:hb`（注释帧） | 心跳，无 data，客户端忽略 |

`event: agent` 的 8 种 `type`：

| `type` | 字段 | 说明 |
|--------|------|------|
| `run_started` | `runId`, `conversationId`, `title`, `turn` | Run 已准入，不渲染任何内容 |
| `text_delta` | `content` | 助手正文增量 |
| `thinking` | `content`, `source` | 推理增量；`source` 为 `model`（模型自己的推理）或 `enhance`（Studio 的 prompt 改写）。**两者只在 `source` 相同时才可合并渲染** |
| `tool_start` | `tcId`, `tool`, `input` | 工具调用开始 |
| `tool_done` | `tcId`, `tool`, `output`, `outputBytes`, `truncated`, `success`, `durationMs?`, `error?` | 工具调用结束；`output` 服务端截断到 32 KiB，`outputBytes` 是真实大小，`truncated` 标记是否被截 |
| `notice` | `level`, `message` | 运行时通知，`level` 为 `info` / `warn` / `error`。`error` 级 notice 不等于失败——Run 会继续 |
| `error` | `code`, `message`, `hint?` | 错误 |
| `run_finished` | `runId`, `status`, `durationMs` | Run 到达终态，不渲染任何内容 |

**示例（一轮完整问答）：**

```
event: agent
data: {"type":"run_started","runId":41,"conversationId":7,"title":"查看集群状态","turn":3}

event: agent
data: {"type":"thinking","content":"用户想确认堆积，先查 topic 路由","source":"model"}

event: agent
data: {"type":"tool_start","tcId":"toolu_01A","tool":"rmq.topic.list","input":{"instanceId":"open-source-local"}}

event: agent
data: {"type":"tool_done","tcId":"toolu_01A","tool":"rmq.topic.list","output":"{\"items\":[{\"name\":\"StudioTest\"}]}","outputBytes":33,"truncated":false,"durationMs":212,"success":true}

event: agent
data: {"type":"text_delta","content":"集群当前有 "}

event: agent
data: {"type":"run_finished","runId":41,"status":"COMPLETED","durationMs":8123}

event: done
data:
```

**拒绝语义（重要）**：这个端点的两种结果都是事件流，所以**拒绝不以 HTTP 错误状态码返回**，
而是以 200 + 一个 `event: error` 帧返回，帧里带对应的 `status` 与 `code`。原因是请求声明了
`Accept: text/event-stream`，映射也只产出它，JSON 转换器写不出 `Result` 信封。

| 场景 | `event: error` 的 `status` |
|------|---------------------------|
| 请求体校验失败（如 `message` 为空或超长） | `400` |
| 会话不存在或属于别人 | `404` |
| 该会话已有进行中的 Run | `409` |
| 未配置可用的 LLM 提供方 / 缺少模型 | `400`（`code` 为 `llm.config.incomplete` / `llm.config.model_required`） |

### 15.8 重连进行中的 AI 任务

```
GET /api/ai/runs/:runId/stream?after={seq}
```

接上一个正在生成的 Run：先回放 `seq > after` 的已落库事件（翻译回 live 帧），把本连接注册为
观察者，然后 tail 到 `done`。已经终态的 Run 会回放完立即关闭。

**Path Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `runId` | `number` | 是 | Run ID |

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `after` | `number` | 否 | 只回放 `seq > after` 的事件，默认 `0`（即整个 Run）。刚加载完时间线的客户端传自己持有的最大 `seq` |

**Response:** `text/event-stream`，线格式、响应头、心跳与拒绝语义同 15.7。

**错误：** Run 不存在，或其会话属于别人 —— 以 `event: error` 帧返回（`status: 404`）。

### 15.9 停止 AI 任务

```
POST /api/ai/runs/:runId/stop
```

停止一个 Run。会真正杀掉 Agent CLI 子进程树（先 `descendants()` 后父进程），不是只断开 TCP。

**幂等**：它支撑的是一个用户可能连按两次的按钮，所以对已终态的 Run 返回 `200` 空操作。

停止**不会**关闭流：15.7 / 15.8 的连接会继续开着，用来投递终态 `run_status` 帧与 `done`，
按钮的「停止中」状态靠它退出。

**Response `data`:** `AiRunVO`

**错误：**

| 状态码 | 场景 |
|--------|------|
| `404` | Run 不属于调用者 |
| `409` | 该 Run 已不是所属会话的当前 Run —— **不会杀任何东西**。调用者手里的 `runId` 可能来自一整轮之前的 `run_started`，这里唯一不可挽回的错误就是停掉用户正在看的那个答案 |

### 15.10 获取 Agent 运行时能力

```
GET /api/ai/agent-capabilities
```

请求时探测、短暂缓存。存在这个接口是为了让 UI 能**解释**一次拒绝，而不是抛一个看不懂的错误：
`mcpEnabled=false` 时任何层级的工具都执行不了，`l3ToolsAllowed=false` 时托管 Agent 跑不了破坏性
工具——这两件事都是部署事实，composer 没有别的途径知道。

**Response `data`:** `AiAgentCapabilitiesVO`（5 个字段都是必填 `boolean`，永不为 `null`）

| 字段 | 类型 | 说明 |
|------|------|------|
| `rmqctlAvailable` | `boolean` | `rmqctl` 在 PATH 上且可执行 |
| `claudeAvailable` | `boolean` | `claude` CLI 在 PATH 上且可执行 |
| `qoderAvailable` | `boolean` | `qoder` CLI 在 PATH 上且可执行 |
| `mcpEnabled` | `boolean` | Studio MCP server 已启用，即 Agent 工具整体可用 |
| `l3ToolsAllowed` | `boolean` | 配置允许破坏性（L3）工具 |

**示例：**

```json
{
  "rmqctlAvailable": true,
  "claudeAvailable": true,
  "qoderAvailable": false,
  "mcpEnabled": true,
  "l3ToolsAllowed": false
}
```

### 15.11 获取外部 Agent 的 rmqctl MCP 配置

```
GET /api/ai/conversations/:id/rmqctl-config
```

返回一段可直接粘贴的 `{"mcpServers":{...}}` 配置，用于让 Studio **不托管**的 Agent
（Claude Desktop、Cursor 等）接入这个会话绑定的实例。走的是同一个签名网关、同一套实例绑定与
风险闸门——托管 Agent 只是这条工具通道的第一个客户，这个接口让该说法可被验证。

**永不含密钥，也不可能含**：凭据在用户自己的 `rmqctl` 配置里保持 `env:` 引用形式。这也是片段
里省略 `--config`（服务端会传的那个路径只存在于它自己的容器内）、并把 `server` 单独返回的原因。

**Response `data`:** `AiRmqctlConfigVO`

| 字段 | 类型 | 说明 |
|------|------|------|
| `snippet` | `string` | `{"mcpServers":{...}}` JSON 文档，可直接粘贴进外部 Agent |
| `instanceId` | `string` | 工具绑定的实例（`rmqctl --instance-id`） |
| `server` | `string` | 签名 MCP 请求需要到达的 Studio base URL |

**错误：**

| 状态码 | 场景 |
|--------|------|
| `404` | 会话属于别人 |
| `400` | 会话未绑定实例 —— `rmqctl` 拒绝给 `--instance-id` 兜默认值，所以一个没有它的片段会在第一次工具调用时才失败，不如在配置阶段就报错 |

### 15.12 获取可用工具列表

```
GET /api/ai/tools
```

**Response `data`:** `Tool[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `name` | `string` | 工具名称 |
| `description` | `string` | 工具描述 |
| `parameters` | `object` | 参数 Schema |

### 15.13 执行只读工具

```
POST /api/ai/tools/:name/execute
```

**Path Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `name` | `string` | 是 | 工具名称；NameServer 配置漂移检查使用 `rmq.nameserver.config.diff` |

**`rmq.nameserver.config.diff` Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `cluster` | `string` | 是 | Studio 集群 ID |

该工具逐个读取集群内的 NameServer 配置，只比较预定义的非敏感运行参数白名单。完整配置、路径、密码和凭据不会返回。单节点失败不会丢弃其他节点的检查结果。

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `cluster` | `string` | 集群 ID |
| `complete` | `boolean` | 是否成功读取全部 NameServer；为 `false` 时漂移结论不完整 |
| `driftDetected` | `boolean` | 可达节点之间是否发现白名单配置差异 |
| `nodeCount` | `number` | NameServer 节点总数 |
| `reachableNodeCount` | `number` | 成功读取配置的节点数 |
| `comparedKeys` | `string[]` | 本次允许比较的配置键白名单 |
| `nodes` | `object[]` | 节点地址及可达状态 |
| `nodes[].address` | `string` | NameServer 地址 |
| `nodes[].reachable` | `boolean` | 是否成功读取该节点配置 |
| `differences` | `object[]` | 可达节点之间存在差异的配置项 |
| `differences[].key` | `string` | 配置键 |
| `differences[].values` | `object[]` | 各可达节点的配置值 |
| `differences[].values[].address` | `string` | NameServer 地址 |
| `differences[].values[].configured` | `boolean` | 节点是否显式包含该配置键 |
| `differences[].values[].value` | `string?` | 白名单配置值；未配置时为 `null` |

**示例：**

```json
{
  "cluster": "cluster-prod",
  "complete": true,
  "driftDetected": true,
  "nodeCount": 2,
  "reachableNodeCount": 2,
  "comparedKeys": ["listenPort", "serverWorkerThreads"],
  "nodes": [
    {"address": "10.0.0.1:9876", "reachable": true},
    {"address": "10.0.0.2:9876", "reachable": true}
  ],
  "differences": [
    {
      "key": "serverWorkerThreads",
      "values": [
        {"address": "10.0.0.1:9876", "configured": true, "value": "8"},
        {"address": "10.0.0.2:9876", "configured": true, "value": "16"}
      ]
    }
  ]
}
```

---

### 15.14 获取追问建议

```
POST /api/ai/conversations/:id/followups
```

对会话的「最后一问 + 最后一答」跑一次小补全，返回运营者最可能接着问的追问，前端渲染成可一键发送的
按钮。与其他 POST 一样仅管理员可调用（要花模型 token），会话归属校验与其他会话端点一致。

**空数组是正常返回**：没有可建议的内容、模型未配置就绪、读取会话尾部失败或补全调用失败，一律返回
`[]` 且只在服务端记 warn，不以错误状态码返回——建议失败不该把一次已经完成的对话变成错误提示。
最后一答最多取 4000 字符，返回最多 3 条、每条最多 60 字符，模型自带的编号 / 项目符号 / 引号会被剥掉
（这些字符会随芯片一起被当作下一个问题发出去）。

**Path Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `number` | 是 | AI 会话 ID |

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `(root)` | `string[]` | 0~3 条追问文本，顺序即建议展示顺序；无建议时为 `[]` |

**示例：**

```json
["查看该 Group 的堆积明细", "把位点重置到最近", "对比两个集群的 NameServer 配置"]
```

### 15.15 上报生成速度

```
POST /api/ai/runs/:runId/speed
```

**Path Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `runId` | `number` | 是 | Run ID |

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `tokensPerSecond` | `number` | 是 | 客户端在流式输出期间实测的生成速度（token/s）；缺失返回 400，取值范围 0~100000，越界返回 400 |

持久化客户端实测的生成速度，回放的会话记录会在回答旁显示同样的数字。Run 不属于调用者时按
不存在处理（404）。

**Response `data`:** `null`

---

## 16. 监控指标 Metrics

### 16.1 查询监控指标数据

```
POST /api/metrics/query
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `metric` | `string` | 是 | PromQL 表达式，最大 4096 个字符 |
| `start` | `number` | 是 | 起始时间（Unix 时间戳，秒） |
| `end` | `number` | 是 | 结束时间（Unix 时间戳，秒） |
| `step` | `string` | 是 | 查询分辨率，可以是持续时间或秒数（如 `"30s"`、`"5m"`、`"1h"`） |

**Request 示例：**

```json
{
  "metric": "sum(rate(rocketmq_messages_in_total[1m])) by (node_id)",
  "start": 1784112606,
  "end": 1784114406,
  "step": "30s"
}
```

**Response `data`:** `MetricData`

| 字段 | 类型 | 说明 |
|------|------|------|
| `resultType` | `string` | Prometheus 结果类型；范围查询通常为 `matrix` |
| `series` | `MetricSeries[]` | 查询返回的时间序列 |
| `warnings` | `string[]` | Prometheus 返回的非致命警告，没有警告时为空数组 |

**MetricSeries：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `labels` | `object` | 序列的完整标签集合，包括可能存在的 `__name__` |
| `values` | `MetricSample[]` | 浮点样本；没有浮点样本时为空数组 |
| `histograms` | `MetricHistogramSample[]` | Native Histogram 样本；没有 Histogram 样本时为空数组 |

同一序列可能只有 `values`、只有 `histograms`，或同时包含两者。

**MetricSample：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `timestamp` | `number` | Unix 时间戳，可能包含小数秒 |
| `value` | `string` | Prometheus 样本原始字符串，保留小数精度以及 `NaN`、`+Inf`、`-Inf` |

**MetricHistogramSample：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `timestamp` | `number` | Unix 时间戳，可能包含小数秒 |
| `histogram` | `object` | Prometheus Native Histogram 原始对象，包含 `count`、`sum` 和 `buckets` |

**Prometheus 配置：**

```yaml
studio:
  metrics:
    prometheus:
      base-url: ${STUDIO_METRICS_PROMETHEUS_BASE_URL:}
      connect-timeout: ${STUDIO_METRICS_PROMETHEUS_CONNECT_TIMEOUT:3s}
      read-timeout: ${STUDIO_METRICS_PROMETHEUS_READ_TIMEOUT:10s}
      username: ${STUDIO_METRICS_PROMETHEUS_USERNAME:}
      password: ${STUDIO_METRICS_PROMETHEUS_PASSWORD:}
      bearer-token: ${STUDIO_METRICS_PROMETHEUS_BEARER_TOKEN:}
```

- `base-url` 是 Prometheus 或 Prometheus-compatible 服务的 URL 前缀；服务会在其后追加 `/api/v1/query_range`。
- 未配置 `base-url` 时，查询接口返回 HTTP 503。
- `connect-timeout` 默认 3 秒，`read-timeout` 默认 10 秒。
- Bearer Token 的优先级高于 Basic Auth；Basic Auth 必须同时配置 `username` 和 `password`。
- 密码和 Token 等敏感配置应通过环境变量或其他外部化配置传入，不应提交到代码仓库。

**错误响应：**

| HTTP 状态 | 场景 |
|-----------|------|
| `400` | JSON 无法解析、字段类型错误、请求校验失败或 PromQL 参数错误 |
| `422` | Prometheus 无法执行 PromQL 表达式 |
| `502` | 无法连接 Prometheus，或 Prometheus 返回非法响应 |
| `503` | Prometheus 未配置或暂时不可用 |
| `504` | Prometheus 查询超时 |

### 16.2 Grafana 看板列表

```
GET /api/metrics/grafana/dashboards
```

返回内置的 RocketMQ Grafana 看板资产元数据。服务端只返回可以解析为 JSON
对象且包含有效 `uid` 的看板；无效资产会被跳过。

**Response `data`:** `GrafanaDashboardInfo[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `uid` | `string` | Grafana 看板 UID，同时用于详情和导出接口 |
| `title` | `string` | 看板标题 |
| `description` | `string` | 看板说明 |
| `tags` | `string[]` | 看板标签 |

**Response 示例：**

```json
[
  {
    "uid": "rocketmq-overview",
    "title": "RocketMQ Cluster Overview",
    "description": "Overview dashboard for RocketMQ cluster metrics",
    "tags": ["rocketmq"]
  }
]
```

### 16.3 获取 Grafana 看板 JSON 模型

```
GET /api/metrics/grafana/dashboards/:uid
```

**Path Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `uid` | `string` | 是 | Grafana 看板 UID |

**Response `data`:** `Record<string, any>`

响应体是完整 Grafana dashboard JSON 模型，前端可用于预览或复制配置。

**错误响应：**

| HTTP 状态 | 场景 |
|-----------|------|
| `404` | 指定 UID 的内置看板不存在 |
| `500` | 看板 JSON 读取失败 |

### 16.4 导出单个 Grafana 看板

```
GET /api/metrics/grafana/dashboards/:uid/export
```

**Path Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `uid` | `string` | 是 | Grafana 看板 UID |

**Response:**

- `Content-Type: application/json`
- `Content-Disposition: attachment; filename="{uid}.json"`
- Body 为原始 Grafana dashboard JSON 文件内容。

**错误响应：**

| HTTP 状态 | 场景 |
|-----------|------|
| `404` | 指定 UID 的内置看板不存在 |
| `500` | 看板 JSON 读取失败 |

### 16.5 打包导出全部 Grafana 看板

```
GET /api/metrics/grafana/dashboards/export
```

返回全部有效内置 Grafana 看板的 zip 压缩包。压缩包内每个条目按
`{uid}.json` 命名，条目集合与 `GET /api/metrics/grafana/dashboards`
返回的可见看板列表保持一致。

**Response:**

- `Content-Type: application/zip`
- `Content-Disposition: attachment; filename="rocketmq-grafana-dashboards.zip"`
- Body 为 zip 文件二进制内容。

**错误响应：**

| HTTP 状态 | 场景 |
|-----------|------|
| `404` | 没有可导出的有效内置看板 |
| `500` | 看板 JSON 读取或 zip 打包失败 |

### 16.6 获取指标画像列表

```
GET /api/metrics/profiles
```

返回版本感知的语义指标到 PromQL 的映射画像（`rocketmq4-exporter`、`rocketmq5-native`）；
`application.yml` 里配置的 `profile` 对应的那一份会被排到列表首位。

**Response `data`:** `MetricProfile[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `string` | 画像 ID |
| `name` | `string` | 画像名称 |
| `description` | `string` | 描述 |
| `metrics` | `object[]` | 指标映射：`{ semanticMetric, name, unit, prometheusMetric, promql, labels, scopeLabels }` |

`labels` 是该指标的分组标签名列表；`scopeLabels` 是「语义作用域 → Prometheus 标签名」的映射
（如 `{ "cluster": "cluster", "consumer_group": "consumer_group" }`），可能为空对象。

### 16.7 按数据源查询指标数据

```
POST /api/metrics/query/datasource?key={key}
```

在 14.3 / 14.4 的数据源配置流里登记的某个 Prometheus 兼容数据源上执行一次 range 查询。后端类型
与地址取自已持久化的配置；凭据**按请求提供、绝不落库**。

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `key` | `string` | 是 | 数据源 ID；未知数据源返回 400 |

**Request Body:** `MetricsDataSourceQueryRequest`

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `query` | `MetricQuery` | 是 | 查询体，形状同 16.1 的请求体；缺失返回 400 `query is required` |
| `instanceId` | `string` | 否 | 实例 ID |
| `username` | `string` | 否 | Basic 认证用户名 |
| `password` | `string` | 否 | Basic 认证口令（不会被日志记录，也不会持久化） |
| `bearerToken` | `string` | 否 | Bearer token（同样不落库、不入日志） |

**Response `data`:** `MetricData`（同 16.1）

错误码与 16.1 一致，另加：`400` 未知数据源、`422` 后端无法执行该表达式、`502` 后端连接或响应
失败、`503` 后端不可用或未配置、`504` 后端查询超时。

---

## 17. Studio 账号与会话 Studio Users and Sessions

> 本节记录 Studio 账号的完整生命周期（列表、创建、启用/禁用、重置密码、改角色、删除）、登录锁定
> 快照，以及会话的注销、概览、客户端归因与按账号查询。

### 17.1 注销其他账号的全部会话

```
POST /api/studio-users/sessions/revoke-all
```

把**除当前登录账号以外**所有账号的有效会话（`revoked_at IS NULL` 且未过期）一次性注销，用于凭据
外泄或人员变动后的收口。调用者自己的会话**不受影响**，所以这次调用不会把操作者自己踢下线。
仅数据库态会话可用（内存态直接拒绝）。

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `revokedSessionCount` | `number` | 本次注销的会话条数 |

### 17.2 注销单条会话

```
DELETE /api/studio-users/sessions/:sessionId
```

**Path Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `sessionId` | `number` | 是 | 会话行 ID |

会话不存在返回 **404**；已注销或已过期的会话是 **no-op**（返回 200），所以一个过期的抽屉反复确认
不会变成错误。**Response `data`:** `null`。

### 17.3 会话明细的客户端归因字段

会话明细（`GET /api/studio-users/:userId/sessions` 与 `GET /api/studio-users/sessions/overview`）
额外返回签发该会话时的客户端信息：

| 字段 | 类型 | 说明 |
|------|------|------|
| `clientIp` | `string?` | 签发会话的客户端地址；经反向代理时取 `X-Forwarded-For` 首跳。本次改动之前签发的会话为 `null` |
| `userAgent` | `string?` | 签发会话的客户端 User-Agent。本次改动之前签发的会话为 `null` |

### 17.4 修改账号角色

```
POST /api/studio-users/:userId/role
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `admin` | `boolean` | 是 | 是否授予管理员角色；缺省返回 **400** |

最后一名处于启用状态的管理员不能被降级（**409**）。仅管理员可调用。角色变更后该账号已有的会话
按服务端策略处理，不隐式续期。

**Response `data`:** 变更后的 `StudioUser`（字段同账号列表单条）。

### 17.5 删除账号

```
DELETE /api/studio-users/:userId
```

永久删除账号及其全部会话。**不能删除当前登录账号**（**400**，提示改为禁用）；最后一名处于启用
状态的管理员同样不能被删除（**409**）。仅管理员可调用。**Response `data`:** `null`。

### 17.6 登录锁定快照

```
GET /api/studio-users/login-lockouts
```

当前被登录失败限流锁定的用户名与剩余秒数，按剩余时间排序。锁定**一律自行到期解除**，没有解锁
端点；快照只反映**本实例**的内存态（限流器与其他登录保护状态一样是进程内的），多副本部署下每个
副本各有一份。仅管理员可调用。

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `username` | `string` | 被锁定的用户名 |
| `remainingSeconds` | `number` | 剩余锁定秒数 |

### 17.7 分页获取账号列表

```
GET /api/studio-users?search={search}&admin={admin}&enabled={enabled}&page={page}&pageSize={pageSize}
```

仅管理员可用。

**Query Parameters:** `search`（否）、`admin`（否）、`enabled`（否）、`page`（默认 1）、
`pageSize`（默认 20）。

**Response `data`:** `PageResult<StudioUser>`

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `number` | 用户 ID |
| `username` | `string` | 用户名 |
| `admin` | `boolean` | 是否管理员 |
| `enabled` | `boolean` | 是否启用 |
| `passwordMustChange` | `boolean` | 下次登录是否必须改密码 |
| `activeSessionCount` | `number` | 活跃会话数 |
| `lastSessionSeenAt` | `string` | 最近活跃时间 (ISO 8601) |
| `nearestSessionExpiresAt` | `string` | 最近到期会话时间 (ISO 8601) |
| `passwordChangedAt` | `string` | 密码修改时间 (ISO 8601) |
| `gmtCreate` | `string` | 创建时间 (ISO 8601) |
| `gmtModified` | `string` | 更新时间 (ISO 8601) |

三个会话相关字段来自一次批量会话汇总查询，没有活跃会话的账号分别是 `0` / `null` / `null`。

### 17.8 创建账号

```
POST /api/studio-users
```

仅管理员可用。

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `username` | `string` | 是 | 用户名，最长 128 字符 |
| `password` | `string` | 是 | 初始密码，8~256 字符 |
| `admin` | `boolean` | 否 | 是否管理员，默认 `false` |

**Response `data`:** `StudioUser`（字段同 17.7 的单条）

### 17.9 启用/禁用账号

```
POST /api/studio-users/:userId/status
```

仅管理员可用。

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `enabled` | `boolean` | 是 | 启用或禁用；缺省返回 **400**（`Enabled is required`） |

**Response `data`:** `StudioUser`（字段同 17.7 的单条）

### 17.10 重置账号密码

```
POST /api/studio-users/:userId/password
```

仅管理员可用。管理员代改密码时不校验原密码。

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `newPassword` | `string` | 是 | 新密码，8~256 字符 |

**Response `data`:** `null`

### 17.11 会话概览

```
GET /api/studio-users/sessions/overview
```

仅管理员可用。全实例的会话健康度快照，供账号页顶部展示。

**Response `data`:**

| 字段 | 类型 | 说明 |
|------|------|------|
| `activeSessionCount` | `number` | 活跃会话总数 |
| `activeUserCount` | `number` | 活跃用户数 |
| `expiringSoonSessionCount` | `number` | 即将到期的会话数 |
| `staleSessionCount` | `number` | 僵尸会话数 |
| `expiringSoonWindowMinutes` | `number` | 即将到期的判定窗口（分钟） |
| `staleSessionThresholdMinutes` | `number` | 僵尸会话的判定阈值（分钟） |

### 17.12 获取账号的活跃会话

```
GET /api/studio-users/:userId/sessions
```

仅管理员可用。

**Response `data`:** `StudioUserSession[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `number` | 会话 ID |
| `userId` | `number` | 用户 ID |
| `lastSeenAt` | `string` | 最近活跃时间 (ISO 8601) |
| `expiresAt` | `string` | 到期时间 (ISO 8601) |
| `gmtCreate` | `string` | 创建时间 (ISO 8601) |
| `remainingSeconds` | `number` | 剩余秒数 |
| `idleSeconds` | `number` | 空闲秒数 |
| `expiringSoon` | `boolean` | 是否即将到期 |
| `stale` | `boolean` | 是否僵尸会话 |
| `clientIp` | `string?` | 签发会话的客户端地址，语义同 17.3 |
| `userAgent` | `string?` | 签发会话的客户端 User-Agent，语义同 17.3 |

---

## 18. 云凭证 Cloud Credentials

管理用于访问云厂商（阿里云 / 腾讯云）OpenAPI 的 AccessKey 凭证。列表与导出接口对 `accessKey`
脱敏、`secretKey` 置空；仅 18.6 的凭据查看接口返回完整密钥，且该接口仅管理员可用。

### 18.1 分页获取云凭证列表

```
GET /api/cloud-credentials?vendor={vendor}&search={search}&page={page}&pageSize={pageSize}
```

**Query Parameters:**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `vendor` | `string` | 否 | 按厂商过滤: `APACHE` / `ALIYUN` / `TENCENT` |
| `search` | `string` | 否 | 按名称模糊搜索 |
| `page` | `number` | 否 | 页码，默认 1 |
| `pageSize` | `number` | 否 | 每页条数，默认 20，范围 1-100；越界返回 400 |

**Response `data`:** `PageResult<CloudCredential>`

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `number` | 凭证 ID |
| `name` | `string` | 凭证名称 |
| `vendor` | `string` | 厂商: `APACHE` / `ALIYUN` / `TENCENT` |
| `accessKey` | `string` | AccessKey（脱敏显示） |
| `secretKey` | `string` | 恒为 `null`（列表不返回） |
| `remark` | `string` | 备注 |
| `gmtCreate` | `string` | 创建时间 (ISO 8601) |
| `gmtModified` | `string` | 更新时间 (ISO 8601) |

### 18.2 导出云凭证列表（CSV）

```
GET /api/cloud-credentials/export?vendor={vendor}&search={search}
```

**Query Parameters:** 同 18.1（无分页参数）。

**Response `data`:** `string`（CSV 文本，带 UTF-8 BOM，表头
`Name,Vendor,Access Key,Remark,Created,Modified`；`accessKey` 脱敏、不含 `secretKey`）。
命中记录超过 10000 条时返回 **400**，要求收窄过滤条件。

### 18.3 创建云凭证

```
POST /api/cloud-credentials/create
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `name` | `string` | 是 | 凭证名称 |
| `vendor` | `string` | 是 | 厂商，大小写不敏感；无法识别时按 `null` 处理 |
| `accessKey` | `string` | 是 | AccessKey |
| `secretKey` | `string` | 是 | SecretKey |
| `remark` | `string` | 否 | 备注 |

请求体缺失返回 400（`Cloud credential request is required`）。

**Response `data`:** `CloudCredential`（`secretKey` 不返回）

### 18.4 更新云凭证

```
POST /api/cloud-credentials/update
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `number` | 是 | 凭证 ID；缺失返回 400 `credential id is required` |
| `name` | `string` | 否 | 新名称 |
| `secretKey` | `string` | 否 | 新 SecretKey（不传则保留） |
| `remark` | `string` | 否 | 备注 |

`vendor` 与 `accessKey` 不可通过本端点修改。请求体缺失返回 400。

**Response `data`:** `CloudCredential`（`secretKey` 不返回）

### 18.5 删除云凭证

```
POST /api/cloud-credentials/delete
```

**Request Body:**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `string` | 是 | 凭证 ID（数字字符串） |

**Response `data`:** `null`

### 18.6 查看云凭证密钥

```
GET /api/cloud-credentials/:id/credentials
```

**Response `data`:** `CloudCredential`（`accessKey` / `secretKey` 为完整明文，仅用于需要直连云
OpenAPI 的场景）。响应带 `Cache-Control: no-store`。仅管理员可用（`AuthInterceptor` 的
credential-reveal 守卫）。凭证不存在返回 **404**，`id` 缺失返回 **400**。

读取明文密钥是本资源上唯一不留其他痕迹的操作，因此和写操作一样记审计
（`REVEAL_CLOUD_CREDENTIAL`）；审计详情只记凭证标识，不记密钥。

---

## 19. LLM 配置

管理 AI 交互使用的 LLM 提供商连接配置。

### 19.1 获取 LLM 配置

```
GET /api/llm/config
```

**Response `data`:** `LlmConfig`

| 字段 | 类型 | 说明 |
|------|------|------|
| `provider` | `string` | 提供商: `openai` / `azure` / `anthropic` / `deepseek` / `tongyi` / `ollama` / `bedrock` |
| `engine` | `string` | 执行引擎: `http` / `claude-code` / `qoder`（空值按 `http` 处理） |
| `apiKeyConfigured` | `boolean` | 是否已配置 API Key；只读派生字段，响应不会返回密钥内容 |
| `ready` | `boolean` | 只读派生字段：配置是否已可直接发起调用 |
| `apiBase` | `string` | API Base URL |
| `model` | `string` | 模型名称 |
| `maxTokens` | `number` | 最大输出 token 数 |
| `temperature` | `number` | 采样温度 |
| `enabled` | `boolean` | 是否启用 |
| `deploymentName` | `string` | Azure 部署名 |
| `apiVersion` | `string` | Azure API 版本 |
| `awsRegion` | `string` | AWS 区域（Bedrock） |

`ready` 的判定：未启用或未填 `model` 时为 `false`；引擎不是 `http` 时只看前两条；引擎是 `http`
时还要求 `apiBase` 非空，且除 `ollama` 之外的提供商都要求已配置密钥。

`apiKey` 与 `clearApiKey` 是**只写**字段，不会出现在响应里。该接口仅管理员可用。

### 19.2 保存 LLM 配置

```
POST /api/llm/config
```

**Request Body:** 19.1 的字段，另加两个只写字段：`apiKey`（新密钥）、`clearApiKey`（显式清除）；
省略 `apiKey` 时保留现有密钥。

**Response `data`:** `LlmOperationResult`

| 字段 | 类型 | 说明 |
|------|------|------|
| `status` | `number` | 结果状态码：`0` 成功、`1` 失败 |
| `msg` | `string` | 提示信息（成功时为 `saved`） |
| `errMsg` | `string` | 失败原因 |
| `code` | `string` | 错误码（默认 `llm.config.invalid`） |
| `hint` | `string` | 修复建议 |
| `models` | `object[]` | 可用模型：`{ id, name }` |

### 19.3 测试 LLM 配置

```
POST /api/llm/config/test
```

**Request Body:** 同 19.2（测试请求体中的配置，不落库）。

**Response `data`:** `LlmOperationResult`（同 19.2）

### 19.4 获取可用模型列表

```
GET /api/llm/models
```

**Response `data`:** `LlmModelsResult`

| 字段 | 类型 | 说明 |
|------|------|------|
| `status` | `number` | 结果状态码：`0` 成功、`1` 失败 |
| `data` | `object[]` | 模型列表：`{ id, name }` |
| `source` | `string` | 模型列表来源: `provider` / `builtin` / `fallback` |
| `warning` | `string` | 警告信息 |
| `warningCode` | `string` | 警告码 |
| `hint` | `string` | 修复建议 |

该接口仅管理员可用。

---

## 20. 运维配置 Ops

经典运维页使用的 NameServer / VIP 通道 / TLS 配置接口。

### 20.1 获取运维配置概览

```
GET /api/ops/homePage
```

**Response `data`:** `OpsHome`

| 字段 | 类型 | 说明 |
|------|------|------|
| `configurationAvailable` | `boolean` | 集群是否支持读写 Ops 配置 |
| `unavailableReason` | `string` | 不可用原因 |
| `namesvrAddrList` | `string[]` | NameServer 地址列表 |
| `useVIPChannel` | `boolean` | 是否启用 VIP 通道 |
| `useTLS` | `boolean` | 是否启用 TLS |
| `currentNamesrv` | `string` | 当前生效的 NameServer 地址 |

### 20.2 更新当前 NameServer

```
POST /api/ops/updateNameSvrAddr
```

**Request Body:** `{ namesrvAddr: string }`（必填，缺失或空白返回 400 `namesrvAddr is required`）。

**Response `data`:** `null`

### 20.3 新增 NameServer 地址

```
POST /api/ops/addNameSvrAddr
```

**Request Body:** 同 20.2。

**Response `data`:** `null`

### 20.4 删除 NameServer 地址

```
POST /api/ops/deleteNameSvrAddr
```

**Request Body:** 同 20.2。

**Response `data`:** `null`

### 20.5 更新 VIP 通道设置

```
POST /api/ops/updateIsVIPChannel
```

**Request Body:** `{ useVIPChannel: boolean }`（必填，缺省返回 400 `useVIPChannel is required`）。

**Response `data`:** `null`

### 20.6 更新 TLS 设置

```
POST /api/ops/updateUseTLS
```

**Request Body:** `{ useTLS: boolean }`（必填，缺省返回 400 `useTLS is required`）。

**Response `data`:** `null`

---

## 21. 云厂商目录 Cloud Catalog

供实例创建页选择云厂商区域与实例；两个厂商的接口形状一致，且**都仅管理员可用**
（`AuthInterceptor.isAdminOnlyGetPath` 把 `/api/cloud/aliyun/*` 与 `/api/cloud/tencent/*` 整体列为
管理员只读路径）。

### 21.1 获取阿里云区域列表

```
GET /api/cloud/aliyun/regions?credentialId={credentialId}
```

**Query Parameters:** `credentialId`（`number`，必填，云凭证 ID）。

**Response `data`:** `CloudRegion[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `regionId` | `string` | 区域 ID |
| `regionName` | `string` | 区域名称 |

### 21.2 获取阿里云实例选项

```
GET /api/cloud/aliyun/instances?credentialId={credentialId}&regionId={regionId}&search={search}
```

**Query Parameters:** `credentialId`（必填）、`regionId`（必填）、`search`（否）。

**Response `data`:** `CloudInstanceOption[]`

| 字段 | 类型 | 说明 |
|------|------|------|
| `instanceId` | `string` | 云实例 ID |
| `instanceName` | `string` | 云实例名称 |
| `status` | `string` | 实例状态 |
| `regionId` | `string` | 区域 ID |
| `topicCount` | `number` | Topic 数 |
| `groupCount` | `number` | 消费组数 |
| `remark` | `string` | 备注 |

### 21.3 获取腾讯云区域列表

```
GET /api/cloud/tencent/regions?credentialId={credentialId}
```

**Response `data`:** 同 21.1。

### 21.4 获取腾讯云实例选项

```
GET /api/cloud/tencent/instances?credentialId={credentialId}&regionId={regionId}&search={search}
```

**Response `data`:** 同 21.2。

---

## 附录 A：枚举值速查

| 枚举 | 值 |
|------|---|
| **集群状态** | `healthy`, `warning`, `error`, `offline` |
| **Broker 状态** | `running`, `readonly`, `maintenance` |
| **节点状态** | `healthy`, `warning`, `error`, `offline` |
| **Topic 类型** | `NORMAL`, `FIFO`, `DELAY`, `TRANSACTION`, `LITE` |
| **Topic 权限** | `RW`, `RO`, `WO` |
| **消费类型** | `CLUSTERING`, `BROADCASTING` |
| **订阅模式** | `Push`, `Pop` |
| **协议** | `gRPC`, `Remoting` |
| **客户端语言** | `Java`, `Go`, `Python`, `Rust`, `Cpp`, `CSharp`, `NodeJS`, `PHP` |
| **ACL 资源类型** | `Topic`, `Group`, `Cluster` |
| **ACL 匹配模式** | `LITERAL`, `PREFIX` |
| **ACL 操作** | `PUB`, `SUB`, `ALL` |
| **ACL 决策** | `ALLOW`, `DENY` |
| **告警级别** | `error`, `warning`, `info` |
| **审计结果** | `SUCCESS`, `FAILED`, `PARTIAL` |
| **投递状态** | `success`, `failed`, `pending` |
| **证书状态** | `valid`, `expiring`, `expired` |
| **证书类型** | `TLS`, `mTLS`, `ServiceAccount` |
| **刷盘方式** | `ASYNC_FLUSH`, `SYNC_FLUSH` |
| **集群类型** | `V4_DIRECT`, `V5_PROXY_LOCAL`, `V5_PROXY_CLUSTER` |
| **顺序类型** | `PARTITON_ORDER`, `MESSAGES_ORDER` |
| **通知渠道** | `dingtalk`, `email`, `sms` |
| **LLM 提供商** | `openai`, `azure`, `anthropic`, `deepseek`, `tongyi`, `ollama`, `bedrock` |
| **数据源类型** | `Prometheus`, `VictoriaMetrics`, `Thanos`, `Mimir`, `Cortex`, `ARMS` |
| **AI 会话模式** | `chat`, `diagnose`, `manage`, `query` |
| **AI 引擎** | `http`, `claude-code`, `qoder` |
| **AI Run 状态** | `QUEUED`, `RUNNING`, `COMPLETED`, `STOPPED`, `FAILED`（后三者为终态） |
| **AI 停止原因** | `USER_STOP`, `SHUTDOWN`, `TIMEOUT`, `OUTPUT_LIMIT`, `PROVIDER_ERROR`, `SERVER_RESTART`, `OVERLOADED`, `ORPHANED` |
| **AI 思维链来源** | `model`（模型推理）, `enhance`（Studio 的 prompt 增强改写） |
| **AI 通知级别** | `info`, `warn`, `error` |
| **AI live 事件类型**（SSE `event: agent`） | `run_started`, `text_delta`, `thinking`, `tool_start`, `tool_done`, `notice`, `error`, `run_finished` |
| **AI 时间线事件类型**（持久化） | `user`, `thinking`, `text`, `tool_use`, `tool_result`, `notice`, `error`, `run_status` |
| **AI SSE 事件名** | `agent`, `error`, `done`（另有 `:hb` 心跳注释帧） |

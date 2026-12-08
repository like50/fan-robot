# fan-robot 智能工作机器人 技术方案 v3

> v3 变更（2026-12-07）：范围进一步收缩为**对话 + 钉钉文档/日志 MCP**。
> 提醒、AI 定时任务、规则引擎、聊天总结、消息缓存全部下线；
> **数据库收敛为零**（无持久化），凭据走配置文件。
> 历史版本结论（消息通道/渲染约束）仍有效，见第 5 节。

## 1. 产品范围

| 模块 | 状态 | 说明 |
|------|------|------|
| AI 对话 | ✅ 保留 | 通用问答（MiMo），可自主调用 MCP 工具 |
| 钉钉日志 MCP | ✅ 保留 | 个人空间；查询当前人创建的日志详情列表（内容/名称/创建时间/访问地址） |
| 钉钉文档 MCP | ✅ 保留 | 个人空间；文档读写与创建 |
| 文件消息处理 | ✅ 保留 | 下载 + 纯文本提取（基础消息能力） |
| `/mcp list` | ✅ 保留 | 查看自己的 MCP 配置（key 脱敏） |
| 静态提醒 / AI 定时任务 | ❌ 下线 | reminder、task_execution 相关代码全部删除 |
| 规则引擎 / 聊天总结 / 消息缓存 | ❌ 下线 | 已在 v2 砍除，本次连同提醒一并清理 |
| 数据库 | ❌ 不再使用 | SQLite 依赖、schema、DAO 全部删除 |

## 2. 系统架构

```
┌───────────────────────────────────────────────────────────┐
│                      钉钉开放平台                           │
│  Stream 消息通道（@机器人/私聊）      消息发送 OpenAPI        │
│  （sessionWebhook 回复 + orgGroupSend/batchSendOTO 推送）   │
└──────────────┬────────────────────────────┬───────────────┘
               │                            │
┌──────────────▼────────────────────────────▼───────────────┐
│                  Fan-Robot（Spring Boot）                  │
│                                                            │
│  ChatBotCallbackListener（消息接入/内容提取/回复分发）        │
│       │                                                    │
│       ├─ /mcp ─────▶ McpCredentialService.listCommand     │
│       ├─ 文件类 ───▶ FileReceiveService（下载+文本提取）    │
│       └─ 默认 ─────▶ AgentService.chat                     │
│                          │  (MiMo + MCP 工具循环 ≤8轮)      │
│                          ▼                                 │
│                     McpToolRegistry                        │
│              （合并用户已配置服务的工具，按名分发执行）          │
│                          │                                 │
│                     McpClient（streamable-http JSON-RPC）  │
│                          │                                 │
│            ┌─────────────┴─────────────┐                  │
│            ▼                           ▼                  │
│      钉钉日志 MCP                  钉钉文档 MCP             │
│   （key 内嵌 URL，个人空间）      （key 内嵌 URL，个人空间）   │
│                                                            │
│  基础设施：LlmClient(AnthropicLlmClient/MiMo)、             │
│           RobotMessageService(全消息通道)、                  │
│           AccessTokenService(定时刷新，@EnableScheduling)    │
│  无数据库、无定时任务调度                                    │
└────────────────────────────────────────────────────────────┘
```

## 3. 核心设计

### 3.1 AI 对话（AgentService）

- 单轮入口 `chat(userId, chatId, message)`，System Prompt 精简（对话 + 查询个人日志/文档能力声明）
- **工具循环**：模型自主决定是否调用 MCP 工具，≤8 轮；工具执行结果回喂，直到产出最终文本
- 降级：模型/工具异常 → 友好话术，不抛异常

### 3.2 MCP 集成

#### 接入格式（已确认的实际格式）

```json
{
  "mcpServers": {
    "钉钉日志": {
      "type": "streamable-http",
      "url": "https://mcp-gw.dingtalk.com/server/<id>?key=<apiKey>"
    }
  }
}
```

- **URL 即全部凭据**（key 内嵌 query 参数）；个人空间由 key 绑定，无独立空间 ID
- 协议：JSON-RPC 2.0 over HTTP POST（streamable-http）：
  `initialize` 握手（缓存并回传 `Mcp-Session-Id`）→ `notifications/initialized`
  → `tools/list` / `tools/call`；响应兼容 `application/json` 与 `text/event-stream`（SSE）

#### 凭据管理（配置文件，v1 不做对话式配置）

```yaml
# application-local.yml（已 gitignore，URL 含 key 天然不入库）
mcp:
  servers:
    - user-id: "004050"     # 钉钉 sender_id（消息中自动携带）
      log-url: "https://mcp-gw.dingtalk.com/server/<日志服务id>?key=<apiKey>"
      doc-url: "https://mcp-gw.dingtalk.com/server/<文档服务id>?key=<apiKey>"
```

- 绑定：`@ConfigurationProperties("mcp")` → 内存 List，启动加载
- 查找：`McpCredentialService.lookup` 由消息 **senderStaffId**（钉钉服务端可信）匹配
  → 天然身份隔离：A 的凭据查不到 B 的空间；模型不参与身份参数
- 新增用户/更新 key：改配置文件 + 重启；命令仅 `/mcp list`（脱敏展示）

#### 鉴权失败被动提示（不主动提醒）

```
McpClient 调用失败：
  ├─ HTTP 401/403 或服务方 key 失效类错误 →
  │    "「钉钉日志」的 API Key 无效或已过期，请联系管理员更新配置文件中的 URL"
  └─ 其他错误 → 透出错误摘要
```

不存到期时间——过期与否以调用结果为唯一事实源，无主动扫描/推送。

### 3.3 消息处理链路

```
收到消息 → 提取内容（文本剥离@ / 文件→[文件]名 / 转发记录→占位）
  ├─ text：/mcp 命令 → 配置展示；否则 → AgentService.chat（带工具）
  ├─ file → FileReceiveService（下载 data/files + 纯文本提取）
  ├─ chatRecord → 引导文案（钉钉不下发转发内容，粘贴代替）
  └─ 其他类型 → 确认收到（每类消息必有响应）
```

## 4. 数据库设计

**v3 无持久化**：对话单轮、凭据走配置文件、无提醒/任务——SQLite 依赖、
`schema.sql`、全部 DAO 已删除。历史遗留的 `data/fan-robot.db` 已清理。

（若未来恢复会话记忆等需求，再引入存储层。）

## 5. 消息通道规范（历史实测结论，硬约束，仍然有效）

| 内容类型 | 通道 | 要点 |
|---------|------|------|
| 普通回复 | text（webhook） | 人设禁用 Markdown 标题语法 |
| 结构化长文（如需要） | markdown（OpenAPI sampleMarkdown，msgParam={title,text}） | **正文禁 Unicode emoji**；表情用方括号短代码 `[OK] [加油] [时间]`（清单 `docs/dingding_emoji.txt`） |
| 主动推送 | pushText / pushMarkdown | 群 orgGroupSend、私聊 batchSendOTO→PrivateChatSend 兜底 |
| 会话类型 | conversationType | **1=单聊 2=群聊** |
| robotCode | `dingkxgg…` 格式 | 非 appKey；应用需已发布版本，否则报"robot 不存在" |
| 转发记录 | chatRecord | 内容不下发（隐私限制），粘贴代替 |

## 6. LLM 集成（不变）

- `LlmClient` 接口 + `AnthropicLlmClient`（MiMo Anthropic 兼容端点），
  工具调用协议（tools / tool_use / tool_result）完整支持
- 换模型：新增实现类 + 改配置（`llm.base-url / api-key / model`）

## 7. 安全设计

- appKey/appSecret/LLM Key/MCP URL（含 key）全部在 `application-local.yml`（gitignore）
  或环境变量；启动 fail-fast 校验钉钉凭证
- 日志脱敏：MCP URL 显示为 `...?key=***`；异常信息不含密钥
- 身份隔离：MCP 凭据只按 senderStaffId 取，模型输出不参与身份判定

## 8. 代码结构（v3 终态）

```
com.fan.robot/
├── FanRobotApplication          # @EnableScheduling（仅用于 AccessToken 刷新）
├── callback/
│   └── ChatBotCallbackListener  # 消息接入/提取/路由（/mcp、文件、对话）
├── config/
│   ├── DingTalkProperties       # 钉钉凭证（fail-fast）
│   ├── DingTalkStreamClientConfiguration
│   ├── LlmProperties
│   └── McpProperties            # mcp.servers 配置绑定
├── dingtalk/
│   ├── AccessTokenService       # Token 定时刷新
│   └── RobotMessageService      # 全消息通道（text/markdown/主动推送）
├── llm/                         # LlmClient 抽象 + Anthropic 实现 + 工具协议
├── mcp/                         # ★ MCP 四件套
│   ├── McpClient                # streamable-http JSON-RPC 客户端
│   ├── McpCredentialService     # userId+service → URL（/mcp list）
│   ├── McpToolRegistry          # 工具合并/按名分发/鉴权失败转提示
│   ├── McpAuthException / McpException
├── service/
│   ├── AgentService             # 对话 + MCP 工具循环（≤8轮）
│   └── FileReceiveService       # 文件下载+文本提取
└── util/MessageParser           # @前缀剥离
```

**本次已删除**：ReminderService/Scheduler、TaskExecutor、ChatSummaryService、
RuleEngineService、PromptBuilder、ToolRegistry、全部 DAO、全部 model、
MessageRouter、CronUtil、schema.sql、SQLite/JDBC 依赖、全部 /diag 诊断命令。

## 9. 验收清单（v3）

- [ ] 启动无残留 Bean、无数据库依赖；`mvn clean package` 通过
- [ ] 群聊 @机器人 / 私聊发消息 → AI 正常回复
- [ ] 配置日志 MCP URL 后，问"查我最近的日志" → 返回日志列表（名称/时间/内容/访问地址）
- [ ] 未配置用户问同类问题 → "未为你配置 MCP 服务…"引导，不报错
- [ ] 把 URL 的 key 改错 → "API Key 无效或已过期，请联系管理员更新配置"
- [ ] `/mcp list` → 显示已配置服务，key 脱敏
- [ ] A 的 sender_id 用不到 B 的 URL（身份隔离）
- [ ] 发文件 → 下载成功 + 文本格式可提取
- [ ] 全仓 grep 无明文密钥

## 10. 风险与对策

| 风险 | 对策 |
|------|------|
| MCP 服务协议与实现有出入（SSE 细节/字段命名） | McpClient 单点适配；配置好 URL 后第一件事跑通 tools/list |
| 两个服务工具名冲突 | 按 URL 逐个匹配执行（hasTool 探测），冲突概率低 |
| key 失效体验 | 被动提示指向"管理员更新配置"，无重试轰炸 |

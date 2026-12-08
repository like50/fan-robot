# fan-robot · 钉钉智能工作机器人「小帆」

基于钉钉 Stream 消息模式的轻量 AI 办公机器人：在群聊（@机器人）或私聊中与大模型对话，
并可查询你个人的钉钉日志与钉钉文档。

## 功能

- **AI 对话**：自然语言问答，带会话记忆（同会话最近 20 条）、当前时间感知
- **钉钉日志查询**：经日志 MCP 查询你创建的日志详情（内容 / 名称 / 创建时间 / 访问地址）
- **钉钉文档查询**：经文档 MCP 操作你的个人文档空间
- **文件消息**：接收文件自动下载并提取纯文本内容
- **消息通道**：自动识别群聊/私聊，回复即时回执（"思考中…"），支持超长消息拆分

> 消息记录的处理以**复制粘贴**为主（钉钉不下发转发记录内容）。

## 部署

### 前置条件

1. **钉钉开放平台**创建企业内部应用
   - 开启机器人能力，消息模式选择 **Stream 模式**
   - 获取 `appKey` / `appSecret`，以及机器人页面的 `robotCode`（`dingkxgg…` 格式，**不是** appKey）
   - **应用需发布版本**（未发布时发送消息接口会报 "robot 不存在"）
2. **大模型**：Anthropic 兼容端点（默认小米 MiMo 网关），获取 API Key
3. **MCP 服务**（可选）：钉钉日志 / 钉钉文档的 MCP 接入 URL（含 key）

### 配置

复制配置模板并填入真实值（该文件已被 gitignore，**不会提交到仓库**）：

```bash
cp src/main/resources/application-local.yml.example src/main/resources/application-local.yml
```

```yaml
dingtalk:
  app-key: 钉钉应用 appKey
  app-secret: 钉钉应用 appSecret
  robot-code: 机器人 robotCode（dingkxgg… 格式）

llm:
  api-key: 大模型 API Key
  # base-url / model 有默认值（MiMo 网关），按需覆盖

mcp:
  servers:
    - user-id: "钉钉 sender_id"      # 机器人收到消息里带的发送者ID
      log-url: "https://mcp-gw.dingtalk.com/server/xxx?key=yyy"   # 钉钉日志
      doc-url: "https://mcp-gw.dingtalk.com/server/xxx?key=yyy"   # 钉钉文档
```

- 凭据按 `sender_id` 匹配用户，各用户只能查自己的空间
- 新增用户 / 更换 MCP Key：改配置后**重启生效**
- 其余可选项（模型名、temperature 等）见 `application.yml` 中的默认值

### 运行

```bash
# 开发运行（JDK 17+）
mvn spring-boot:run

# 打包部署
mvn clean package -DskipTests
java -jar target/fan-robot-0.1.0-SNAPSHOT.jar
```

启动成功日志会出现钉钉 Stream 连接建立的输出。无需公网 IP / 域名。

## 使用

| 场景 | 用法 |
|------|------|
| 群聊 | **@机器人** + 消息内容 |
| 私聊 | 直接发送消息 |
| AI 对话 | 直接提问，同会话自动延续上下文 |
| 查日志/文档 | "查我最近的日志" / "我的文档里有什么"（需配置对应 MCP） |
| 查看 MCP 配置 | `/mcp list`（Key 脱敏显示） |
| 发文件 | 直接发送，自动下载并提取文本 |

**回复约定**：慢请求先回"⏳ 收到，思考中…"，随后送达正式结果。

## 技术要点

- 钉钉 Stream 长连接收消息（无需公网）；会话类型 `1=单聊 2=群聊`
- 大模型为 Anthropic 兼容协议，接口抽象为 `LlmClient`，换模型只需换实现与配置
- MCP 采用 streamable-http（JSON-RPC），凭据=完整 URL（key 内嵌），鉴权失败原地提示续约
- 无数据库、无外部存储依赖，凭据与密钥全部走本地配置文件

详细设计见 [docs/technical-design.md](docs/technical-design.md)。

## 目录结构

```
src/main/java/com/fan/robot/
├── callback/     消息回调（提取/回执/路由）
├── config/       钉钉、LLM、MCP 配置绑定
├── dingtalk/     Token 管理与消息通道（text/markdown/主动推送）
├── llm/          LlmClient 抽象 + Anthropic 实现（含工具调用协议）
├── mcp/          MCP 客户端、凭据查找、工具注册
├── service/      对话服务、文件处理、会话记忆
└── util/         消息解析工具
```

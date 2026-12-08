package com.fan.robot.dingtalk;

import com.aliyun.dingtalkrobot_1_0.Client;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.aliyun.dingtalkrobot_1_0.models.OrgGroupSendHeaders;
import com.aliyun.dingtalkrobot_1_0.models.OrgGroupSendRequest;
import com.aliyun.dingtalkrobot_1_0.models.OrgGroupSendResponse;
import com.dingtalk.open.app.api.models.bot.ChatbotMessage;
import com.fan.robot.config.DingTalkProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 机器人消息发送：群聊与私聊兼容
 * <p>
 * 优先使用回调消息自带的 sessionWebhook（群聊/私聊通用，直接回复到会话）；
 * webhook 不可用时，群聊降级走 orgGroupSend API。
 */
@Slf4j
@Service
public class RobotMessageService {

    /** 钉钉会话类型（实测）：1=单聊 2=群聊 */
    private static final String CONVERSATION_TYPE_GROUP = "2";

    /** 单条消息长度上限（钉钉约 7500 字符，留余量），超过则拆分多条 */
    private static final int MAX_MESSAGE_LENGTH = 5000;

    /**
     * 消息体序列化用 Jackson（输出原样 UTF-8 字节）。
     * 禁用 fastjson：它把 emoji 转义为 Unicode 转义序列（代理对形式），
     * 钉钉拼接该形式时出现 emoji 重复、相邻字符被吞的渲染 bug。
     */
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

    private final AccessTokenService accessTokenService;
    private final DingTalkProperties properties;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private Client robotClient;

    public RobotMessageService(AccessTokenService accessTokenService, DingTalkProperties properties) {
        this.accessTokenService = accessTokenService;
        this.properties = properties;
    }

    @PostConstruct
    public void init() throws Exception {
        com.aliyun.teaopenapi.models.Config config = new com.aliyun.teaopenapi.models.Config();
        config.protocol = "https";
        config.regionId = "central";
        robotClient = new Client(config);
    }

    /**
     * 回复纯文本消息（群聊 + 私聊），超长自动拆分为多条
     *
     * @param message 收到的回调消息（携带 sessionWebhook / 会话信息）
     * @param text    回复内容
     */
    public void send(ChatbotMessage message, String text) {
        sendParts(message, text, false, null);
    }

    /**
     * 回复 Markdown 消息（钉钉端渲染排版，用于总结等结构化输出）
     *
     * @param title    消息卡片标题（通知栏摘要）
     * @param markdown Markdown 内容
     */
    public void sendMarkdown(ChatbotMessage message, String title, String markdown) {
        sendParts(message, markdown, true, title);
    }

    private void sendParts(ChatbotMessage message, String content, boolean markdown, String title) {
        for (String part : splitMessage(content)) {
            sendSingle(message, part, markdown, title);
        }
    }

    private void sendSingle(ChatbotMessage message, String text, boolean markdown, String title) {
        // 1. 优先 sessionWebhook：单次 HTTP 调用，群聊/私聊通用
        String webhook = message.getSessionWebhook();
        if (webhook != null && !webhook.isBlank()) {
            try {
                sendBySessionWebhook(webhook, text, markdown, title);
                return;
            } catch (Exception e) {
                log.warn("sessionWebhook 发送失败，尝试降级: {}", e.getMessage());
            }
        }

        // 2. 降级：群聊走 orgGroupSend（私聊无 webhook 时无兜底手段，仅记录错误）
        if (CONVERSATION_TYPE_GROUP.equals(message.getConversationType())) {
            try {
                sendToGroup(message.getConversationId(), text, markdown, title);
            } catch (Exception e) {
                log.error("群消息降级发送失败, conversationId={}", message.getConversationId(), e);
            }
            return;
        }
        log.error("无法发送消息：sessionWebhook 不可用且为私聊, conversationId={}", message.getConversationId());
    }

    /**
     * 超长消息拆分：优先在换行处断开，找不到合适位置则硬切
     */
    private List<String> splitMessage(String text) {
        List<String> parts = new ArrayList<>();
        String remaining = text == null ? "" : text;
        while (remaining.length() > MAX_MESSAGE_LENGTH) {
            int cut = remaining.lastIndexOf('\n', MAX_MESSAGE_LENGTH);
            if (cut < MAX_MESSAGE_LENGTH / 2) {
                cut = MAX_MESSAGE_LENGTH;
            }
            parts.add(remaining.substring(0, cut));
            remaining = remaining.substring(cut).stripLeading();
        }
        if (!remaining.isBlank()) {
            parts.add(remaining);
        }
        return parts;
    }

    /**
     * 查询群内机器人列表（诊断用）：返回每个机器人的 name/robotCode/类型，
     * 并与本地配置的 robotCode 对比
     */
    public String debugGroupBots(String openConversationId) throws Exception {
        var headers = new com.aliyun.dingtalkrobot_1_0.models.GetBotListInGroupHeaders();
        headers.setXAcsDingtalkAccessToken(accessTokenService.getAccessToken());
        var request = new com.aliyun.dingtalkrobot_1_0.models.GetBotListInGroupRequest()
                .setOpenConversationId(openConversationId);
        var resp = robotClient.getBotListInGroupWithOptions(request, headers,
                new com.aliyun.teautil.models.RuntimeOptions());

        String configured = properties.getRobotCode();
        StringBuilder sb = new StringBuilder();
        sb.append("本地配置 robotCode = ").append(configured).append('\n');
        sb.append("群内机器人（服务端记录）：\n");
        var list = resp.getBody().getChatbotInstanceVOList();
        if (list == null || list.isEmpty()) {
            sb.append("（空）");
        }
        boolean matched = false;
        if (list != null) {
            for (var vo : list) {
                boolean same = configured.equals(vo.getRobotCode());
                if (same) {
                    matched = true;
                }
                sb.append(String.format("- %s | code=%s | type=%s | %s%n",
                        vo.getName(), vo.getRobotCode(), vo.getOpenRobotType(),
                        same ? "✅ 与配置一致" : ""));
            }
        }
        if (!matched) {
            sb.append("⚠️ 群内没有 code 与配置一致的机器人——配置的 robotCode 有误");
        }
        return sb.toString();
    }

    /**
     * 主动推送消息（定时提醒等无用户消息触发的场景，不依赖 sessionWebhook）
     *
     * @param conversationType 会话类型（实测：1=单聊 2=群聊）
     */
    public void pushText(String conversationType, String chatId, String userId, String text)
            throws Exception {
        if (CONVERSATION_TYPE_GROUP.equals(conversationType)) {
            sendToGroup(chatId, text, false, null);
            return;
        }
        // 私聊：先 batchSendOTO（按 userId），失败换 PrivateChatSend（按会话ID）
        String msgParam = JSON_MAPPER.writeValueAsString(
                java.util.Map.of("content", text));
        sendPrivateChat(chatId, userId, "sampleText", msgParam);
    }

    /**
     * 主动推送 Markdown 消息（OpenAPI sampleMarkdown 管线，
     * 与 sessionWebhook 是不同渲染管线，emoji 表现待实测 /diag7）
     */
    public void pushMarkdown(String conversationType, String chatId, String userId,
                             String title, String markdown) throws Exception {
        String msgParam = JSON_MAPPER.writeValueAsString(
                java.util.Map.of("title", title != null ? title : "小帆", "text", markdown));
        if (CONVERSATION_TYPE_GROUP.equals(conversationType)) {
            sendToGroup(chatId, markdown, true, title);
            return;
        }
        sendPrivateChat(chatId, userId, "sampleMarkdown", msgParam);
    }

    /**
     * 私聊发送：batchSendOTO（按 userId），失败换 PrivateChatSend（按会话ID）
     */
    private void sendPrivateChat(String chatId, String userId,
                                 String msgKey, String msgParam) throws Exception {
        try {
            var headers = new com.aliyun.dingtalkrobot_1_0.models.BatchSendOTOHeaders();
            headers.setXAcsDingtalkAccessToken(accessTokenService.getAccessToken());
            var request = new com.aliyun.dingtalkrobot_1_0.models.BatchSendOTORequest()
                    .setRobotCode(properties.getRobotCode())
                    .setUserIds(java.util.List.of(userId))
                    .setMsgKey(msgKey)
                    .setMsgParam(msgParam);
            robotClient.batchSendOTOWithOptions(request, headers,
                    new com.aliyun.teautil.models.RuntimeOptions());
            log.info("私聊主动推送成功(batchSendOTO), msgKey={}", msgKey);
        } catch (Exception e) {
            log.warn("batchSendOTO 失败({})，改用 PrivateChatSend 重试", e.getMessage());
            var headers = new com.aliyun.dingtalkrobot_1_0.models.PrivateChatSendHeaders();
            headers.setXAcsDingtalkAccessToken(accessTokenService.getAccessToken());
            var request = new com.aliyun.dingtalkrobot_1_0.models.PrivateChatSendRequest()
                    .setRobotCode(properties.getRobotCode())
                    .setOpenConversationId(chatId)
                    .setMsgKey(msgKey)
                    .setMsgParam(msgParam);
            robotClient.privateChatSendWithOptions(request, headers,
                    new com.aliyun.teautil.models.RuntimeOptions());
            log.info("私聊主动推送成功(PrivateChatSend), msgKey={}", msgKey);
        }
    }

    /**
     * 回复交互卡片消息（card 为卡片 JSON 结构，走钉钉卡片渲染引擎）
     */
    public void sendCard(ChatbotMessage message, java.util.Map<String, Object> card) {
        String webhook = message.getSessionWebhook();
        if (webhook != null && !webhook.isBlank()) {
            try {
                String jsonBody = JSON_MAPPER.writeValueAsString(
                        java.util.Map.of("msgtype", "interactive", "card", card));
                postWebhook(webhook, jsonBody);
                return;
            } catch (Exception e) {
                log.warn("卡片 webhook 发送失败: {}", e.getMessage());
            }
        }
        if (CONVERSATION_TYPE_GROUP.equals(message.getConversationType())) {
            try {
                OrgGroupSendHeaders headers = new OrgGroupSendHeaders();
                headers.setXAcsDingtalkAccessToken(accessTokenService.getAccessToken());
                OrgGroupSendRequest request = new OrgGroupSendRequest();
                request.setMsgKey("sampleInteractive");
                request.setRobotCode(properties.getRobotCode());
                request.setOpenConversationId(message.getConversationId());
                request.setMsgParam(JSON_MAPPER.writeValueAsString(card));
                robotClient.orgGroupSendWithOptions(request, headers,
                        new com.aliyun.teautil.models.RuntimeOptions());
            } catch (Exception e) {
                log.error("卡片群发兜底失败, conversationId={}", message.getConversationId(), e);
            }
            return;
        }
        log.error("卡片发送失败：无 webhook 且为私聊, conversationId={}", message.getConversationId());
    }

    private void postWebhook(String webhook, String jsonBody) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(webhook))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("sessionWebhook HTTP " + response.statusCode() + ": " + response.body());
        }
        var resp = JSON_MAPPER.readTree(response.body());
        if (resp != null && resp.has("errcode") && resp.get("errcode").asInt() != 0) {
            throw new IllegalStateException("sessionWebhook 业务错误: " + response.body());
        }
        log.info("sessionWebhook 发送成功");
    }

    /**
     * 通过会话 webhook 回复（DingTalk 回调自带，群聊/私聊均返回）
     *
     * @param markdown true 时以 markdown 类型发送（钉钉端渲染排版）
     * @param title    markdown 卡片标题
     */
    private void sendBySessionWebhook(String webhook, String text,
                                      boolean markdown, String title) throws Exception {
        java.util.Map<String, Object> body;
        if (markdown) {
            body = java.util.Map.of(
                    "msgtype", "markdown",
                    "markdown", java.util.Map.of(
                            "title", title != null ? title : "小帆",
                            "text", text));
        } else {
            body = java.util.Map.of(
                    "msgtype", "text",
                    "text", java.util.Map.of("content", text));
        }
        String jsonBody = JSON_MAPPER.writeValueAsString(body);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(webhook))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("sessionWebhook HTTP " + response.statusCode() + ": " + response.body());
        }
        // DingTalk 返回体即使 HTTP 200 也可能携带业务错误
        var resp = JSON_MAPPER.readTree(response.body());
        if (resp != null && resp.has("errcode") && resp.get("errcode").asInt() != 0) {
            throw new IllegalStateException("sessionWebhook 业务错误: " + response.body());
        }
        log.info("sessionWebhook 消息发送成功");
    }

    /**
     * 发送群消息（orgGroupSend，sessionWebhook 失效时的兜底）
     *
     * @param openConversationId 群会话ID
     * @param text               消息内容
     * @param markdown           true 时用 sampleMarkdown 类型
     * @param title              markdown 消息标题（官方 msgParam 结构：{title, text}）
     * @return processQueryKey，失败返回 null
     */
    public String sendToGroup(String openConversationId, String text,
                              boolean markdown, String title) throws Exception {
        OrgGroupSendHeaders headers = new OrgGroupSendHeaders();
        headers.setXAcsDingtalkAccessToken(accessTokenService.getAccessToken());

        OrgGroupSendRequest request = new OrgGroupSendRequest();
        request.setMsgKey(markdown ? "sampleMarkdown" : "sampleText");
        request.setRobotCode(properties.getRobotCode());
        request.setOpenConversationId(openConversationId);

        String msgParam = JSON_MAPPER.writeValueAsString(markdown
                ? java.util.Map.of("title", title != null ? title : "小帆", "text", text)
                : java.util.Map.of("content", text));
        request.setMsgParam(msgParam);

        try {
            OrgGroupSendResponse response = robotClient.orgGroupSendWithOptions(
                    request, headers, new com.aliyun.teautil.models.RuntimeOptions());
            if (Objects.isNull(response) || Objects.isNull(response.getBody())) {
                log.error("发送群消息返回空响应, conversationId={}", openConversationId);
                return null;
            }
            return response.getBody().getProcessQueryKey();
        } catch (Exception e) {
            log.error("发送群消息失败, conversationId=" + openConversationId, e);
            throw e;
        }
    }
}

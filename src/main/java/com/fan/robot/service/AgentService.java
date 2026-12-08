package com.fan.robot.service;

import com.fan.robot.llm.ChatMessage;
import com.fan.robot.llm.LlmClient;
import com.fan.robot.llm.LlmRequest;
import com.fan.robot.llm.LlmResponse;
import com.fan.robot.llm.ToolCall;
import com.fan.robot.llm.ToolDefinition;
import com.fan.robot.mcp.McpToolRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 对话服务：通用问答 + MCP 工具调用（查日志/文档，凭据按用户身份隔离）
 */
@Slf4j
@Service
public class AgentService {

    private static final String SYSTEM_PROMPT = """
            你是「小帆」，钉钉上的轻量 AI 办公助手。

            你的能力：
            - 日常对话与问答
            - 通过工具查询该用户个人的钉钉日志、钉钉文档（凭据按用户身份配置，
              查不到数据时如实说明，不要编造）

            要求：
            - 回复使用简体中文，简洁、友好
            - 回复会作为钉钉聊天消息直接发送：输出消息正文即可，
              不要使用 Markdown 标题语法（#、## 等）
            - 消息列表中包含本会话此前的对话历史，回答时自然延续上文、
              记住用户此前说过的信息（如名字、偏好）
            - 涉及无法完成的操作，如实说明""";

    private static final int MAX_TOOL_ROUNDS = 8;

    private static final java.time.ZoneId ZONE = java.time.ZoneId.of("Asia/Shanghai");

    private static final String[] WEEKDAYS = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};

    private final LlmClient llmClient;
    private final McpToolRegistry mcpToolRegistry;
    private final ConversationContextService contextService;

    public AgentService(LlmClient llmClient, McpToolRegistry mcpToolRegistry,
                        ConversationContextService contextService) {
        this.llmClient = llmClient;
        this.mcpToolRegistry = mcpToolRegistry;
        this.contextService = contextService;
    }

    /**
     * 对话入口：注入当前时间 + 会话历史，模型可自主调用 MCP 工具（最多 8 轮）。
     * 模型/工具异常时返回友好降级话术，不抛异常。
     */
    public String chat(String userId, String chatId, String userMessage) {
        try {
            List<ToolDefinition> tools = mcpToolRegistry.toolsFor(userId);
            // 加载会话历史（内存滑动窗口）+ 本轮用户消息
            List<ChatMessage> messages = contextService.load(chatId);
            messages.add(ChatMessage.user(userMessage));

            String system = buildSystem();

            String finalText = null;
            for (int round = 0; round < MAX_TOOL_ROUNDS; round++) {
                LlmResponse response = llmClient.chat(LlmRequest.builder()
                        .system(system)
                        .messages(messages)
                        .tools(tools.isEmpty() ? null : tools)
                        .build());
                if (!response.hasToolCalls()) {
                    finalText = response.getText();
                    break;
                }
                // 回传工具调用，逐个执行后喂回（中间过程不入会话记忆）
                messages.add(ChatMessage.assistant(response.getText(), response.getToolCalls()));
                for (ToolCall call : response.getToolCalls()) {
                    log.info("工具调用[{}]: {} args={}", round + 1, call.getName(), call.getArguments());
                    String result;
                    try {
                        result = mcpToolRegistry.execute(userId, call.getName(), call.getArguments());
                    } catch (Exception e) {
                        result = "工具执行失败: " + e.getMessage();
                    }
                    messages.add(ChatMessage.toolResult(call.getId(), result));
                }
                if (round == MAX_TOOL_ROUNDS - 1) {
                    finalText = "这次对话的工具调用轮次过多，请换个更具体的问题再试～";
                }
            }
            if (finalText == null) {
                finalText = "抱歉，我暂时思考不了了，请稍后再试～";
            }

            // 记忆只存对话轮：本轮用户消息 + 最终回复
            contextService.append(chatId,
                    ChatMessage.user(userMessage),
                    ChatMessage.assistant(finalText, null));
            log.info("模型回复: {}", preview(finalText));
            return finalText;
        } catch (Exception e) {
            log.error("对话失败: " + e.getMessage(), e);
            return "抱歉，我暂时思考不了了（模型服务不可用），请稍后再试～";
        }
    }

    /**
     * system prompt = 人设 + 动态当前时间（LLM 无时间感知，每次调用注入）
     */
    private String buildSystem() {
        java.time.LocalDateTime now = java.time.LocalDateTime.now(ZONE);
        String weekday = WEEKDAYS[now.getDayOfWeek().getValue() - 1];
        return SYSTEM_PROMPT
                + "\n\n【当前时间】" + now.format(java.time.format.DateTimeFormatter
                        .ofPattern("yyyy-MM-dd HH:mm:ss"))
                + "（" + weekday + "，Asia/Shanghai）。涉及「今天/明天/本周」等时间问题据此回答。";
    }

    private String preview(String text) {
        String compact = text == null ? "" : text.replaceAll("\\s+", " ").trim();
        return compact.length() <= 200 ? compact : compact.substring(0, 200) + "...";
    }
}

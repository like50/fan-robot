package com.fan.robot.llm;

import lombok.Builder;
import lombok.Value;

import java.util.List;

/**
 * 模型对话请求（中性格式，与具体厂商协议无关）
 */
@Value
@Builder
public class LlmRequest {

    /**
     * 系统提示词（人设 + 规则注入）
     */
    String system;

    /**
     * 对话消息，role 取 user / assistant
     */
    List<ChatMessage> messages;

    /**
     * 可用工具列表（null/空 = 不启用工具调用）
     */
    List<ToolDefinition> tools;
}

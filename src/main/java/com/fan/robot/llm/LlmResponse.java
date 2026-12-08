package com.fan.robot.llm;

import lombok.Value;

import java.util.List;

/**
 * 模型对话响应（中性格式）
 */
@Value
public class LlmResponse {

    /**
     * 文本回复内容（可能为空串——纯工具调用时）
     */
    String text;

    /**
     * 模型发起的工具调用（非空表示需要执行工具后回传）
     */
    List<ToolCall> toolCalls;

    public boolean hasToolCalls() {
        return toolCalls != null && !toolCalls.isEmpty();
    }

    public static LlmResponse text(String text) {
        return new LlmResponse(text, null);
    }

    public static LlmResponse of(String text, List<ToolCall> toolCalls) {
        return new LlmResponse(text, toolCalls);
    }
}

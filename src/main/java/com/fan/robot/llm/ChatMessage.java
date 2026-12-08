package com.fan.robot.llm;

import lombok.Value;

import java.util.List;

/**
 * 对话消息（中性格式），支持三类：
 * 1. 普通消息：role + content
 * 2. assistant 携带工具调用：role + content + toolCalls（回传时序列化回 tool_use）
 * 3. 工具结果：role=user + toolCallId + content（序列化为 tool_result）
 */
@Value
public class ChatMessage {

    /** user / assistant */
    String role;

    String content;

    /** 非空表示本条是 tool_use_id 对应的工具结果 */
    String toolCallId;

    /** 非空表示 assistant 消息携带的工具调用 */
    List<ToolCall> toolCalls;

    public static ChatMessage user(String content) {
        return new ChatMessage("user", content, null, null);
    }

    public static ChatMessage assistant(String content, List<ToolCall> toolCalls) {
        return new ChatMessage("assistant", content, null, toolCalls);
    }

    public static ChatMessage toolResult(String toolCallId, String content) {
        return new ChatMessage("user", content, toolCallId, null);
    }

    public boolean isToolResult() {
        return toolCallId != null;
    }

    public boolean hasToolCalls() {
        return toolCalls != null && !toolCalls.isEmpty();
    }
}

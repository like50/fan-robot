package com.fan.robot.llm;

import lombok.Value;

import java.util.Map;

/**
 * 工具定义（中性格式，序列化由各 LlmClient 实现负责）
 */
@Value
public class ToolDefinition {

    String name;

    String description;

    /**
     * JSON Schema 格式的参数定义
     */
    Map<String, Object> inputSchema;

    public static ToolDefinition of(String name, String description, Map<String, Object> inputSchema) {
        return new ToolDefinition(name, description, inputSchema);
    }
}

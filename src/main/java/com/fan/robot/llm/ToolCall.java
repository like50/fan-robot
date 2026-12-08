package com.fan.robot.llm;

import lombok.Value;

/**
 * 模型发起的工具调用（中性格式）
 */
@Value
public class ToolCall {

    /** 调用 ID（tool_result 回传时引用） */
    String id;

    String name;

    /** JSON 字符串形式的参数 */
    String arguments;
}

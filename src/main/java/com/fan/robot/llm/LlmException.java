package com.fan.robot.llm;

/**
 * 大模型调用异常（网络/认证/限流/模型错误）
 * 注意：message 中不得包含 API Key 等敏感信息
 */
public class LlmException extends RuntimeException {

    public LlmException(String message) {
        super(message);
    }

    public LlmException(String message, Throwable cause) {
        super(message, cause);
    }
}

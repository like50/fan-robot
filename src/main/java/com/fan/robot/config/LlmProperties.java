package com.fan.robot.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 大模型配置。
 * <p>
 * 注意：不做启动 fail-fast——模型配置缺失/错误时机器人仍可启动，
 * 对话降级为友好提示（见 AgentService），避免模型侧问题阻塞整个机器人。
 */
@Data
@Component
@ConfigurationProperties(prefix = "llm")
public class LlmProperties {

    /**
     * API 端点（Anthropic 兼容格式），如 https://api.xiaomimimo.com/anthropic
     */
    private String baseUrl;

    private String apiKey;

    /**
     * 模型名，如 mimo-v2.6-pro
     */
    private String model;

    private int maxTokens = 2048;

    private double temperature = 0.7;
}

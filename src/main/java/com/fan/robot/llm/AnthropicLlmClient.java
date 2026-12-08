package com.fan.robot.llm;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.fan.robot.config.LlmProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Anthropic 兼容协议实现（/v1/messages）。
 * <p>
 * 类名绑定的是协议格式而非厂商：MiMo 提供 Anthropic 兼容端点可直接使用；
 * 将来接入 OpenAI 格式模型时新增对应实现类，调用方无需改动。
 */
@Slf4j
@Component
public class AnthropicLlmClient implements LlmClient {

    private static final String ANTHROPIC_VERSION = "2023-06-01";

    private final LlmProperties properties;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public AnthropicLlmClient(LlmProperties properties) {
        this.properties = properties;
    }

    @Override
    public LlmResponse chat(LlmRequest request) throws LlmException {
        if (properties.getApiKey() == null || properties.getApiKey().isBlank()) {
            throw new LlmException("模型 api-key 未配置（环境变量 LLM_API_KEY）");
        }

        JSONObject body = new JSONObject();
        body.put("model", properties.getModel());
        body.put("max_tokens", properties.getMaxTokens());
        body.put("temperature", properties.getTemperature());
        if (request.getSystem() != null && !request.getSystem().isBlank()) {
            body.put("system", request.getSystem());
        }
        body.put("messages", request.getMessages().stream()
                .map(this::serializeMessage)
                .collect(Collectors.toList()));

        // 工具定义（Anthropic tools 格式）
        if (request.getTools() != null && !request.getTools().isEmpty()) {
            body.put("tools", request.getTools().stream()
                    .map(t -> {
                        JSONObject tool = new JSONObject();
                        tool.put("name", t.getName());
                        tool.put("description", t.getDescription());
                        tool.put("input_schema", t.getInputSchema());
                        return tool;
                    })
                    .collect(Collectors.toList()));
        }

        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(properties.getBaseUrl() + "/v1/messages"))
                .timeout(Duration.ofSeconds(60))
                .header("x-api-key", properties.getApiKey())
                .header("anthropic-version", ANTHROPIC_VERSION)
                .header("content-type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toJSONString(), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response;
        try {
            response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            throw new LlmException("模型服务连接失败: " + e.getMessage(), e);
        }

        if (response.statusCode() / 100 != 2) {
            throw new LlmException("模型服务返回错误: HTTP " + response.statusCode()
                    + ", " + extractErrorMessage(response.body()));
        }

        return parseResponse(response.body());
    }

    /**
     * 序列化单条消息（Anthropic 格式）：
     * 普通消息 content 为字符串；assistant 携带 tool_use 块；
     * 工具结果为 user 消息 + tool_result 块
     */
    private Object serializeMessage(ChatMessage m) {
        JSONObject msg = new JSONObject();
        msg.put("role", m.getRole());

        if (m.isToolResult()) {
            JSONObject toolResult = new JSONObject();
            toolResult.put("type", "tool_result");
            toolResult.put("tool_use_id", m.getToolCallId());
            toolResult.put("content", m.getContent());
            msg.put("content", new JSONArray(List.of(toolResult)));
            return msg;
        }
        if (m.hasToolCalls()) {
            JSONArray blocks = new JSONArray();
            if (m.getContent() != null && !m.getContent().isBlank()) {
                JSONObject textBlock = new JSONObject();
                textBlock.put("type", "text");
                textBlock.put("text", m.getContent());
                blocks.add(textBlock);
            }
            for (ToolCall call : m.getToolCalls()) {
                JSONObject toolUse = new JSONObject();
                toolUse.put("type", "tool_use");
                toolUse.put("id", call.getId());
                toolUse.put("name", call.getName());
                toolUse.put("input", JSONObject.parseObject(call.getArguments()));
                blocks.add(toolUse);
            }
            msg.put("content", blocks);
            return msg;
        }
        msg.put("content", m.getContent());
        return msg;
    }

    /**
     * 解析 Anthropic 响应：text 块拼接文本，tool_use 块转为 ToolCall
     */
    private LlmResponse parseResponse(String responseBody) {
        JSONObject json = JSONObject.parseObject(responseBody);
        JSONArray content = json.getJSONArray("content");
        if (content == null) {
            throw new LlmException("模型响应缺少 content 字段");
        }
        StringBuilder text = new StringBuilder();
        java.util.List<ToolCall> toolCalls = new java.util.ArrayList<>();
        for (Object o : content) {
            JSONObject block = (JSONObject) o;
            switch (block.getString("type")) {
                case "text":
                    if (block.getString("text") != null) {
                        text.append(block.getString("text"));
                    }
                    break;
                case "tool_use":
                    toolCalls.add(new ToolCall(
                            block.getString("id"),
                            block.getString("name"),
                            block.getJSONObject("input") != null
                                    ? block.getJSONObject("input").toJSONString() : "{}"));
                    break;
                default:
                    break;
            }
        }
        if (text.length() == 0 && toolCalls.isEmpty()) {
            throw new LlmException("模型返回了空内容");
        }
        return LlmResponse.of(text.toString(), toolCalls.isEmpty() ? null : toolCalls);
    }

    /**
     * 提取错误信息（Anthropic 错误体: {"type":"error","error":{"type":...,"message":...}}），
     * 异常时回退原始 body 截断
     */
    private String extractErrorMessage(String body) {
        if (body == null || body.isBlank()) {
            return "(无响应体)";
        }
        try {
            JSONObject json = JSONObject.parseObject(body);
            JSONObject error = json.getJSONObject("error");
            if (error != null && error.getString("message") != null) {
                return error.getString("message");
            }
        } catch (Exception ignored) {
            // 非 JSON 响应，回退截断输出
        }
        return body.length() > 300 ? body.substring(0, 300) + "..." : body;
    }
}

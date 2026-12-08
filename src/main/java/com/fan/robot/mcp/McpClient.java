package com.fan.robot.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fan.robot.llm.ToolDefinition;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * MCP 客户端（streamable-http 传输，JSON-RPC 2.0）。
 * <p>
 * 流程：initialize 握手（缓存 Mcp-Session-Id）→ initialized 通知 → tools/list / tools/call。
 * 鉴权失败（401/403/服务方 key 失效错误）转 {@link McpAuthException}，由上层转友好提示。
 */
@Slf4j
@Component
public class McpClient {

    private static final String PROTOCOL_VERSION = "2025-06-18";

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicInteger idSeq = new AtomicInteger();
    /** url -> Mcp-Session-Id（服务端握手下发，后续请求回传） */
    private final Map<String, String> sessions = new ConcurrentHashMap<>();
    /** 已完成 initialize 握手的 url */
    private final java.util.Set<String> initialized = ConcurrentHashMap.newKeySet();
    private final Map<String, List<ToolDefinition>> toolCache = new ConcurrentHashMap<>();

    /**
     * 获取服务的工具清单（带进程内缓存）
     */
    public List<ToolDefinition> listTools(String url) {
        return toolCache.computeIfAbsent(url, u -> {
            try {
                ensureInitialized(u);
                JsonNode result = post(u, "tools/list", mapper.createObjectNode());
                List<ToolDefinition> tools = new ArrayList<>();
                JsonNode toolArray = result.path("tools");
                for (JsonNode t : toolArray) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> schema = mapper.convertValue(
                            t.path("inputSchema"), Map.class);
                    tools.add(new ToolDefinition(
                            t.path("name").asText(),
                            t.path("description").asText(""),
                            schema != null ? schema : Map.of()));
                }
                log.info("MCP 工具发现成功: {} 个工具", tools.size());
                return tools;
            } catch (McpAuthException e) {
                throw e;
            } catch (Exception e) {
                throw new McpException("工具清单获取失败: " + e.getMessage(), e);
            }
        });
    }

    public boolean hasTool(String url, String toolName) {
        try {
            return listTools(url).stream().anyMatch(t -> t.getName().equals(toolName));
        } catch (McpAuthException | McpException e) {
            return false;
        }
    }

    /**
     * 调用工具，返回结果文本（MCP 内容块拼接）
     */
    public String callTool(String url, String toolName, String argsJson) throws McpAuthException {
        ensureInitialized(url);
        ObjectNode params = mapper.createObjectNode();
        params.put("name", toolName);
        try {
            params.set("arguments", mapper.readTree(
                    argsJson == null || argsJson.isBlank() ? "{}" : argsJson));
        } catch (Exception e) {
            params.set("arguments", mapper.createObjectNode());
        }
        JsonNode result = post(url, "tools/call", params);
        StringBuilder sb = new StringBuilder();
        for (JsonNode block : result.path("content")) {
            String text = block.path("text").asText(null);
            if (text == null && block.has("data")) {
                text = block.path("data").asText(null);
            }
            if (text != null) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(text);
            }
        }
        if (sb.length() == 0) {
            return result.toString();
        }
        return sb.toString();
    }

    /**
     * initialize 握手 + initialized 通知（每 URL 一次）；
     * 服务端下发的 Mcp-Session-Id 由 sendRaw 自动缓存并随后续请求回传
     */
    private void ensureInitialized(String url) throws McpAuthException {
        if (initialized.contains(url)) {
            return;
        }
        synchronized (this) {
            if (initialized.contains(url)) {
                return;
            }
            ObjectNode params = mapper.createObjectNode();
            params.put("protocolVersion", PROTOCOL_VERSION);
            params.set("capabilities", mapper.createObjectNode());
            ObjectNode clientInfo = params.putObject("clientInfo");
            clientInfo.put("name", "fan-robot");
            clientInfo.put("version", "1.0");
            post(url, "initialize", params);
            // initialized 通知（无 id）
            ObjectNode note = mapper.createObjectNode();
            note.put("jsonrpc", "2.0");
            note.put("method", "notifications/initialized");
            sendRaw(url, note);
            initialized.add(url);
            log.info("MCP 握手成功: {}", maskUrl(url));
        }
    }

    /**
     * JSON-RPC POST：处理 application/json 与 text/event-stream 两种响应
     */
    private JsonNode post(String url, String method, ObjectNode params) throws McpAuthException {
        ObjectNode body = mapper.createObjectNode();
        body.put("jsonrpc", "2.0");
        body.put("id", idSeq.incrementAndGet());
        body.put("method", method);
        body.set("params", params);

        HttpResponse<String> resp = sendRaw(url, body);
        if (resp.statusCode() == 401 || resp.statusCode() == 403) {
            throw new McpAuthException("HTTP " + resp.statusCode());
        }
        if (resp.statusCode() / 100 != 2) {
            throw new McpException("HTTP " + resp.statusCode() + ": " + truncate(resp.body()));
        }
        JsonNode rpc = parseResponse(resp);
        if (rpc == null) {
            throw new McpException("响应无法解析: " + truncate(resp.body()));
        }
        if (rpc.has("error")) {
            JsonNode err = rpc.path("error");
            String msg = err.path("message").asText("未知错误");
            // 服务方对 key 失效/鉴权类错误的常见 message 特征
            if (msg.contains("unauthorized") || msg.contains("401")
                    || msg.contains("鉴权") || msg.contains("key") && msg.contains("invalid")
                    || msg.contains("token")) {
                throw new McpAuthException(msg);
            }
            throw new McpException("MCP 错误: " + msg);
        }
        return rpc.path("result");
    }

    private HttpResponse<String> sendRaw(String url, ObjectNode body) throws McpAuthException {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json, text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            body.toString(), StandardCharsets.UTF_8));
            // 已有会话则回传（streamable-http 规范）
            String session = sessions.get(url);
            if (session != null) {
                builder.header("Mcp-Session-Id", session);
            }
            HttpResponse<String> resp = http.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString());
            // 缓存服务端下发的会话 ID
            resp.headers().firstValue("mcp-session-id")
                    .ifPresent(id -> sessions.put(url, id));
            return resp;
        } catch (McpAuthException e) {
            throw e;
        } catch (Exception e) {
            throw new McpException("请求失败: " + e.getMessage(), e);
        }
    }

    /**
     * 解析 JSON-RPC 响应：直连 JSON 或 SSE（data: 行）
     */
    private JsonNode parseResponse(HttpResponse<String> resp) {
        String contentType = resp.headers().firstValue("content-type").orElse("");
        String body = resp.body();
        if (contentType.contains("text/event-stream")) {
            for (String line : body.split("\n")) {
                if (line.startsWith("data:")) {
                    String data = line.substring(5).trim();
                    if (!data.isEmpty()) {
                        try {
                            return mapper.readTree(data);
                        } catch (Exception ignored) {
                            // 继续找下一条 data
                        }
                    }
                }
            }
            return null;
        }
        try {
            return mapper.readTree(body);
        } catch (Exception e) {
            return null;
        }
    }

    private String maskUrl(String url) {
        int idx = url.indexOf("key=");
        if (idx > 0) {
            return url.substring(0, idx) + "key=***";
        }
        return url;
    }

    private String truncate(String s) {
        return s == null ? "" : (s.length() > 200 ? s.substring(0, 200) + "..." : s);
    }

    public List<String> toolNames(List<ToolDefinition> tools) {
        return tools.stream().map(ToolDefinition::getName).collect(Collectors.toList());
    }
}

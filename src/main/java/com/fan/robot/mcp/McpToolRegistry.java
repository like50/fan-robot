package com.fan.robot.mcp;

import com.fan.robot.config.McpProperties;
import com.fan.robot.llm.ToolDefinition;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * MCP 工具注册：把用户已配置服务的工具合并暴露给 LLM，
 * 并按工具名反查所属服务 URL 执行——身份隔离由"只取该用户 URL"保证。
 */
@Slf4j
@Component
public class McpToolRegistry {

    private final McpProperties properties;
    private final McpClient client;

    public McpToolRegistry(McpProperties properties, McpClient client) {
        this.properties = properties;
        this.client = client;
    }

    /**
     * 用户可用的全部 MCP 工具（日志 + 文档服务合并）
     */
    public List<ToolDefinition> toolsFor(String userId) {
        List<ToolDefinition> all = new ArrayList<>();
        for (McpProperties.NamedUrl nu : properties.urlsFor(userId)) {
            try {
                all.addAll(client.listTools(nu.url()));
            } catch (McpAuthException e) {
                log.warn("服务 {} 鉴权失败（key 失效？），跳过其工具: {}",
                        nu.service(), e.getMessage());
            } catch (McpException e) {
                log.warn("服务 {} 工具发现失败，跳过: {}", nu.service(), e.getMessage());
            }
        }
        return all;
    }

    /**
     * 执行工具：按工具名找到所属服务 URL 后调用。
     * 未配置用户 → 引导文案；鉴权失败 → 续约提示（均作为工具结果回给模型转述）
     */
    public String execute(String userId, String toolName, String argsJson) {
        List<McpProperties.NamedUrl> urls = properties.urlsFor(userId);
        if (urls.isEmpty()) {
            return "未为你配置 MCP 服务，无法执行。请引导用户联系管理员配置 user-id="
                    + userId;
        }
        for (McpProperties.NamedUrl nu : urls) {
            try {
                if (client.hasTool(nu.url(), toolName)) {
                    return client.callTool(nu.url(), toolName, argsJson);
                }
            } catch (McpAuthException e) {
                String name = "log".equals(nu.service()) ? "钉钉日志" : "钉钉文档";
                return "「" + name + "」的 API Key 无效或已过期，请联系管理员更新配置文件中的 URL。";
            } catch (McpException e) {
                return "「" + nu.service() + "」服务调用失败: " + e.getMessage();
            }
        }
        return "没有找到工具 " + toolName + "（当前服务未提供该能力）";
    }
}

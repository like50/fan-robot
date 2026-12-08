package com.fan.robot.mcp;

import com.fan.robot.config.McpProperties;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * MCP 凭据查找（数据源=配置文件，按消息 sender_id 匹配，天然身份隔离）
 */
@Service
public class McpCredentialService {

    private static final String SERVICE_NAME_LOG = "钉钉日志";
    private static final String SERVICE_NAME_DOC = "钉钉文档";

    private final McpProperties properties;

    public McpCredentialService(McpProperties properties) {
        this.properties = properties;
    }

    /**
     * 取用户全部已配置服务
     */
    public List<McpProperties.NamedUrl> urlsFor(String userId) {
        return properties.urlsFor(userId);
    }

    /**
     * /mcp list 展示（URL 中 key 参数脱敏）
     */
    public String listCommand(String userId) {
        List<McpProperties.NamedUrl> urls = properties.urlsFor(userId);
        if (urls.isEmpty()) {
            return "你尚未配置任何 MCP 服务。\n"
                    + "请联系管理员在配置文件中添加：\n"
                    + "  mcp.servers[].user-id = " + userId;
        }
        StringBuilder sb = new StringBuilder("📎 已配置的 MCP 服务：\n");
        for (McpProperties.NamedUrl nu : urls) {
            String name = "log".equals(nu.service()) ? SERVICE_NAME_LOG : SERVICE_NAME_DOC;
            sb.append("- ").append(name).append("：").append(maskUrl(nu.url())).append('\n');
        }
        return sb.toString();
    }

    /**
     * 未配置时的引导文案
     */
    public String notConfiguredHint(String userId) {
        return "你尚未配置 MCP 服务，暂时无法查询日志/文档。\n"
                + "请联系管理员在配置文件添加：mcp.servers[].user-id = " + userId;
    }

    private String maskUrl(String url) {
        int idx = url.indexOf("key=");
        if (idx > 0) {
            return url.substring(0, idx) + "key=***";
        }
        return url;
    }
}

package com.fan.robot.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * MCP 服务凭据配置（配置文件方式，v1 不做对话式配置）。
 * <p>
 * 凭据 = 完整的服务 URL（streamable-http，key 内嵌 query 参数），
 * 按钉钉 sender_id 匹配用户，个人空间由 key 绑定。
 */
@Data
@Component
@ConfigurationProperties(prefix = "mcp")
public class McpProperties {

    private List<ServerEntry> servers = new ArrayList<>();

    /**
     * 取某用户的指定服务 URL；未配置返回 null
     *
     * @param service "log"（钉钉日志）/ "doc"（钉钉文档）
     */
    public String urlFor(String userId, String service) {
        if (userId == null) {
            return null;
        }
        for (ServerEntry entry : servers) {
            if (userId.equals(entry.getUserId())) {
                return "log".equals(service) ? entry.getLogUrl() : entry.getDocUrl();
            }
        }
        return null;
    }

    /**
     * 取某用户已配置的全部服务 URL（非空）
     */
    public List<NamedUrl> urlsFor(String userId) {
        List<NamedUrl> result = new ArrayList<>();
        if (userId == null) {
            return result;
        }
        for (ServerEntry entry : servers) {
            if (userId.equals(entry.getUserId())) {
                if (entry.getLogUrl() != null && !entry.getLogUrl().isBlank()) {
                    result.add(new NamedUrl("log", entry.getLogUrl()));
                }
                if (entry.getDocUrl() != null && !entry.getDocUrl().isBlank()) {
                    result.add(new NamedUrl("doc", entry.getDocUrl()));
                }
            }
        }
        return result;
    }

    public record NamedUrl(String service, String url) {
    }

    @Data
    public static class ServerEntry {
        /** 钉钉 sender_id，如 004050 */
        private String userId;
        /** 钉钉日志 MCP 服务 URL（含 key） */
        private String logUrl;
        /** 钉钉文档 MCP 服务 URL（含 key） */
        private String docUrl;
    }
}

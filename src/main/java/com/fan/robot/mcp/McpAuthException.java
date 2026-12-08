package com.fan.robot.mcp;

/**
 * MCP 鉴权失败（401/403/key 失效）——转为"请联系管理员更新配置"友好提示
 */
public class McpAuthException extends RuntimeException {

    public McpAuthException(String message) {
        super(message);
    }
}

package com.fan.robot.mcp;

/**
 * MCP 一般性错误（网络/协议/服务端错误）
 */
public class McpException extends RuntimeException {

    public McpException(String message) {
        super(message);
    }

    public McpException(String message, Throwable cause) {
        super(message, cause);
    }
}

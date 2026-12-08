package com.fan.robot.callback;

import com.alibaba.fastjson.JSONObject;
import com.dingtalk.open.app.api.callback.OpenDingTalkCallbackListener;
import com.dingtalk.open.app.api.models.bot.ChatbotMessage;
import com.dingtalk.open.app.api.models.bot.MessageContent;
import com.fan.robot.dingtalk.RobotMessageService;
import com.fan.robot.mcp.McpCredentialService;
import com.fan.robot.service.AgentService;
import com.fan.robot.service.FileReceiveService;
import com.fan.robot.util.MessageParser;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 机器人消息回调（群聊 @机器人 / 私聊）
 * <p>
 * v3 精简：对话（含 MCP 工具）+ 文件处理 + /mcp 配置查看，
 * 其余功能（总结/提醒/规则）已收敛下线。
 */
@Slf4j
@Component
public class ChatBotCallbackListener implements OpenDingTalkCallbackListener<ChatbotMessage, JSONObject> {

    private final RobotMessageService robotMessageService;
    private final FileReceiveService fileReceiveService;
    private final AgentService agentService;
    private final McpCredentialService mcpCredentialService;

    public ChatBotCallbackListener(RobotMessageService robotMessageService,
                                   FileReceiveService fileReceiveService,
                                   AgentService agentService,
                                   McpCredentialService mcpCredentialService) {
        this.robotMessageService = robotMessageService;
        this.fileReceiveService = fileReceiveService;
        this.agentService = agentService;
        this.mcpCredentialService = mcpCredentialService;
    }

    @Override
    public JSONObject execute(ChatbotMessage message) {
        try {
            log.info("收到消息, type={}, msgType={}, sender={}, conversationId={}",
                    message.getConversationType(), message.getMsgtype(),
                    message.getSenderStaffId(), message.getConversationId());

            String userContent = extractUserContent(message);

            // 慢路径先发回执（LLM/下载耗时长，先给用户即时反馈；回执失败不阻断）
            sendQuickAck(message, userContent);

            BotReply reply = buildReply(message, userContent);

            if (reply.markdown()) {
                robotMessageService.sendMarkdown(message, reply.title(), reply.content());
            } else {
                robotMessageService.send(message, reply.content());
            }
        } catch (Exception e) {
            log.error("处理消息失败: " + e.getMessage(), e);
        }
        return new JSONObject();
    }

    /**
     * 慢路径即时回执：对话（LLM 思考/工具调用）与文件（下载提取）先回一条，
     * 其余类型本就是固定文案秒回，无需回执
     */
    private void sendQuickAck(ChatbotMessage message, String userContent) {
        String msgType = message.getMsgtype();
        boolean slowText = "text".equals(msgType) && userContent != null
                && !userContent.isBlank()
                && !userContent.startsWith("/mcp")
                && !"[转发记录]".equals(userContent);
        boolean slowFile = "file".equals(msgType);
        if (!slowText && !slowFile) {
            return;
        }
        try {
            robotMessageService.send(message,
                    slowFile ? "📥 收到文件，正在下载处理…" : "⏳ 收到，思考中…");
        } catch (Exception e) {
            log.warn("即时回执发送失败（忽略）: {}", e.getMessage());
        }
    }

    /**
     * 回复载体：markdown=true 时钉钉端按 Markdown 渲染排版
     */
    private record BotReply(String content, boolean markdown, String title) {
        static BotReply text(String content) {
            return new BotReply(content, false, null);
        }

        static BotReply markdown(String title, String content) {
            return new BotReply(content, true, title);
        }
    }

    /**
     * 提取用户消息的有效内容：
     * 文本→剥离@前缀；文件/图片/视频等→占位描述；转发记录→占位
     * （转发记录内容不下发：钉钉隐私限制，多路取证的定论）
     */
    private String extractUserContent(ChatbotMessage message) {
        String msgType = message.getMsgtype();
        if (msgType == null) {
            return null;
        }
        switch (msgType) {
            case "text": {
                MessageContent text = message.getText();
                String content = text != null ? text.getContent() : null;
                return MessageParser.stripLeadingMentions(content);
            }
            case "richText": {
                String joined = joinRichText(message);
                return joined.isEmpty() ? null : joined;
            }
            case "audio": {
                MessageContent content = contentOf(message);
                String recognition = content != null ? content.getRecognition() : null;
                return (recognition == null || recognition.isBlank()) ? "[语音]" : "[语音] " + recognition;
            }
            case "file": {
                MessageContent content = contentOf(message);
                String fileName = content != null ? content.getFileName() : null;
                return fileName != null ? "[文件] " + fileName : "[文件]";
            }
            case "picture":
                return "[图片]";
            case "video":
                return "[视频]";
            case "chatRecord":
                return "[转发记录]";
            default:
                return "[" + msgType + "]";
        }
    }

    /**
     * 按内容生成回复
     */
    private BotReply buildReply(ChatbotMessage message, String userContent) {
        String msgType = message.getMsgtype();
        if (msgType == null || msgType.isBlank()) {
            return BotReply.text("收到消息");
        }
        switch (msgType) {
            case "text": {
                if (userContent == null || userContent.isBlank()) {
                    return BotReply.text("收到空消息");
                }
                // /mcp 命令：查看自己的 MCP 配置（key 脱敏）
                if (userContent.startsWith("/mcp")) {
                    return BotReply.text(mcpCredentialService.listCommand(
                            message.getSenderStaffId()));
                }
                // 转发记录：内容不下发，引导粘贴
                if ("[转发记录]".equals(userContent)) {
                    return BotReply.text("转发的聊天记录我拿不到内容（钉钉隐私限制）。\n"
                            + "如需处理记录内容，请复制后直接粘贴发给我。");
                }
                log.info("文本内容: {}", userContent);
                return BotReply.text(agentService.chat(
                        message.getSenderStaffId(), message.getConversationId(), userContent));
            }
            case "file":
                return BotReply.text(fileReceiveService.handle(message));
            case "picture":
                return BotReply.text("收到图片");
            case "richText":
                return BotReply.text(userContent == null ? "收到图文消息" : "收到图文消息：" + userContent);
            case "audio": {
                if (userContent != null && userContent.startsWith("[语音] ")) {
                    return BotReply.text("收到语音：" + userContent.substring("[语音] ".length()));
                }
                return BotReply.text("收到语音消息");
            }
            case "video":
                return BotReply.text("收到视频");
            default:
                return BotReply.text("收到 [" + msgType + "] 消息");
        }
    }

    /**
     * 富文本消息拼接各段文字
     */
    private String joinRichText(ChatbotMessage message) {
        MessageContent content = contentOf(message);
        if (content == null || content.getRichText() == null) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (MessageContent item : content.getRichText()) {
            String part = item.getText() != null ? item.getText() : item.getContent();
            if (part != null && !part.isBlank()) {
                parts.add(part.trim());
            }
        }
        return String.join(" ", parts);
    }

    /** 取回调消息的内容对象：非文本消息在 content，文本在 text */
    private MessageContent contentOf(ChatbotMessage message) {
        return message.getContent() != null ? message.getContent() : message.getText();
    }
}

package com.fan.robot.util;

/**
 * 消息解析工具
 */
public class MessageParser {

    private MessageParser() {
    }

    /**
     * 剥离消息开头的 @xxx 标记（钉钉群聊 @机器人 会把 @昵称 放进正文）。
     * 只处理前缀连续的 @ 段，正文中的 @其他人 不受影响。
     */
    public static String stripLeadingMentions(String content) {
        if (content == null) {
            return null;
        }
        return content.replaceAll("^(?:@\\S+\\s*)+", "").trim();
    }
}

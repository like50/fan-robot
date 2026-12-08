package com.fan.robot.service;

import com.fan.robot.llm.ChatMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 会话上下文记忆（纯内存，v3 零数据库原则）。
 * <p>
 * - 按 chatId 隔离（同一群聊/单聊共享对话历史）
 * - 滑动窗口：每会话保留最近 {@link #MAX_TURNS} 条消息
 * - 过期清理：{@link #TTL_MS} 无活动的会话懒清理；应用重启后记忆清空（可接受）
 * <p>
 * 只存"对话轮"（用户消息 + 最终回复），工具调用的中间过程不入记忆。
 */
@Slf4j
@Service
public class ConversationContextService {

    /** 每会话保留的最大消息条数（user+assistant 各算一条） */
    private static final int MAX_TURNS = 20;

    /** 无活动过期时间：1 小时 */
    private static final long TTL_MS = 60 * 60 * 1000L;

    private static class Session {
        final List<ChatMessage> messages = new ArrayList<>();
        long lastActive = System.currentTimeMillis();
    }

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    /**
     * 加载会话历史（副本，可安全修改）
     */
    public List<ChatMessage> load(String chatId) {
        evictExpired();
        Session session = sessions.get(chatId);
        if (session == null) {
            return new ArrayList<>();
        }
        session.lastActive = System.currentTimeMillis();
        return new ArrayList<>(session.messages);
    }

    /**
     * 追加一轮对话（用户消息 + 最终回复），并做滑动截断
     */
    public void append(String chatId, ChatMessage userMessage, ChatMessage assistantReply) {
        evictExpired();
        Session session = sessions.computeIfAbsent(chatId, k -> new Session());
        session.messages.add(userMessage);
        session.messages.add(assistantReply);
        session.lastActive = System.currentTimeMillis();
        while (session.messages.size() > MAX_TURNS) {
            session.messages.remove(0);
        }
    }

    private void evictExpired() {
        long now = System.currentTimeMillis();
        sessions.entrySet().removeIf(e -> now - e.getValue().lastActive > TTL_MS);
    }
}

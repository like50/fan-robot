package com.fan.robot.llm;

/**
 * 大模型统一接口。调用方（AgentService 等）只依赖本接口，
 * 不感知具体模型；更换模型/协议时新增实现类即可。
 */
public interface LlmClient {

    /**
     * 单轮对话（携带 system prompt 与消息列表）
     *
     * @param request 对话请求
     * @return 模型文本回复
     * @throws LlmException 调用失败（网络/认证/模型错误）
     */
    LlmResponse chat(LlmRequest request) throws LlmException;
}

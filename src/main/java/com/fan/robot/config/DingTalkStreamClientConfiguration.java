package com.fan.robot.config;

import com.dingtalk.open.app.api.OpenDingTalkClient;
import com.dingtalk.open.app.api.OpenDingTalkStreamClientBuilder;
import com.dingtalk.open.app.api.callback.DingTalkStreamTopics;
import com.dingtalk.open.app.api.security.AuthClientCredential;
import com.fan.robot.callback.ChatBotCallbackListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 钉钉 Stream 长连接配置：启动时建立连接并注册机器人消息回调
 */
@Configuration
public class DingTalkStreamClientConfiguration {

    @Bean(initMethod = "start")
    public OpenDingTalkClient dingTalkStreamClient(DingTalkProperties properties,
                                                   ChatBotCallbackListener chatBotCallbackListener) {
        return OpenDingTalkStreamClientBuilder.custom()
                .credential(new AuthClientCredential(properties.getAppKey(), properties.getAppSecret()))
                .registerCallbackListener(DingTalkStreamTopics.BOT_MESSAGE_TOPIC, chatBotCallbackListener)
                .build();
    }
}

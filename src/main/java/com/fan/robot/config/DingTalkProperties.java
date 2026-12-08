package com.fan.robot.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.annotation.PostConstruct;

/**
 * 钉钉应用配置，敏感信息通过环境变量/本地配置注入，不入库
 */
@Data
@Component
@ConfigurationProperties(prefix = "dingtalk")
public class DingTalkProperties {

    /**
     * 钉钉应用凭证
     */
    private String appKey;
    private String appSecret;

    /**
     * 机器人 code
     */
    private String robotCode;

    /**
     * 启动时校验配置完整性（fail-fast），不在日志中打印具体值
     */
    @PostConstruct
    public void validate() {
        if (!StringUtils.hasText(appKey)) {
            throw new IllegalStateException("缺少配置 dingtalk.app-key（环境变量 DINGTALK_APP_KEY）");
        }
        if (!StringUtils.hasText(appSecret)) {
            throw new IllegalStateException("缺少配置 dingtalk.app-secret（环境变量 DINGTALK_APP_SECRET）");
        }
        if (!StringUtils.hasText(robotCode)) {
            throw new IllegalStateException("缺少配置 dingtalk.robot-code（环境变量 DINGTALK_ROBOT_CODE）");
        }
    }
}

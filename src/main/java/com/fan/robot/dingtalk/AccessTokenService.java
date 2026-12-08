package com.fan.robot.dingtalk;

import com.aliyun.dingtalkoauth2_1_0.Client;
import com.aliyun.dingtalkoauth2_1_0.models.GetAccessTokenRequest;
import com.aliyun.dingtalkoauth2_1_0.models.GetAccessTokenResponse;
import com.aliyun.dingtalkoauth2_1_0.models.GetAccessTokenResponseBody;
import com.fan.robot.config.DingTalkProperties;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import java.util.Objects;

/**
 * 钉钉 AccessToken 管理：启动时获取，过期前自动刷新
 */
@Slf4j
@Service
public class AccessTokenService {

    private final DingTalkProperties properties;
    private Client auth2Client;
    private volatile AccessToken accessToken;

    public AccessTokenService(DingTalkProperties properties) {
        this.properties = properties;
    }

    @Getter
    static class AccessToken {
        private final String token;
        private final long expireTimestamp;

        AccessToken(String token, long expireTimestamp) {
            this.token = token;
            this.expireTimestamp = expireTimestamp;
        }
    }

    @PostConstruct
    public void init() throws Exception {
        com.aliyun.teaopenapi.models.Config config = new com.aliyun.teaopenapi.models.Config();
        config.protocol = "https";
        config.regionId = "central";
        auth2Client = new Client(config);

        int maxTryTimes = 3;
        while (maxTryTimes-- > 0) {
            if (refreshAccessToken()) {
                return;
            }
            Thread.sleep(100);
        }
        throw new IllegalStateException("获取钉钉 AccessToken 失败（已重试3次），请检查 app-key/app-secret");
    }

    /**
     * 过期前 10 分钟刷新
     */
    @Scheduled(fixedRate = 60 * 1000)
    public void checkAccessToken() {
        if (Objects.isNull(accessToken)) {
            return;
        }
        long advanceCheckTime = 10 * 60L;
        if (accessToken.expireTimestamp - System.currentTimeMillis() > advanceCheckTime * 1000L) {
            return;
        }
        refreshAccessToken();
    }

    private boolean refreshAccessToken() {
        GetAccessTokenRequest request = new GetAccessTokenRequest()
                .setAppKey(properties.getAppKey())
                .setAppSecret(properties.getAppSecret());
        try {
            GetAccessTokenResponse response = auth2Client.getAccessToken(request);
            if (Objects.isNull(response) || Objects.isNull(response.body)) {
                log.error("获取 AccessToken 返回空响应");
                return false;
            }
            GetAccessTokenResponseBody body = response.body;
            if (Objects.isNull(body.accessToken) || Objects.isNull(body.expireIn)) {
                log.error("获取 AccessToken 响应缺少 token 或 expireIn");
                return false;
            }
            this.accessToken = new AccessToken(
                    body.accessToken,
                    System.currentTimeMillis() + body.expireIn * 1000);
            log.info("AccessToken 刷新成功, expireIn={}s", body.expireIn);
            return true;
        } catch (Exception e) {
            log.error("获取 AccessToken 异常: " + e.getMessage(), e);
            return false;
        }
    }

    public String getAccessToken() {
        return accessToken.token;
    }
}

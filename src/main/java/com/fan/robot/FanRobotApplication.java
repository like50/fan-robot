package com.fan.robot;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 钉钉智能工作机器人「小帆」启动类
 */
@SpringBootApplication
@EnableScheduling
public class FanRobotApplication {

    public static void main(String[] args) {
        SpringApplication.run(FanRobotApplication.class, args);
    }
}

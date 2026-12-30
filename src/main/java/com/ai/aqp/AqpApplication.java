package com.ai.aqp;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 启动评测平台，装配工作台接口、评测调度器和数据访问组件。
 *
 * <p>独立评测服务入口，仅扫描评测工程的组件。</p>
 */
@SpringBootApplication
@EnableScheduling
public class AqpApplication {

    /**
     * 启动独立评测服务并加载工作台组件。
     *
     * @param args 启动命令行参数
     */
    public static void main(String[] args) {
        SpringApplication.run(AqpApplication.class, args);
    }
}

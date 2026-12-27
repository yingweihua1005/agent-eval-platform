package com.ai.aqp;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 独立评测服务入口，仅扫描评测工程的组件。 */
@SpringBootApplication
@EnableScheduling
public class AqpApplication {

    /** 启动工作台、评测接口和本机执行调度。 */
    public static void main(String[] args) {
        SpringApplication.run(AqpApplication.class, args);
    }
}

package com.example.complaintassistant;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** 应用启动入口。配置统一从本地 application.yml 绑定，不依赖配置中心。 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class ComplaintAssistantApplication {
    public static void main(String[] args) {
        SpringApplication.run(ComplaintAssistantApplication.class, args);
    }
}

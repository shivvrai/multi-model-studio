package com.promptlab;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class PromptLabApplication {
    public static void main(String[] args) {
        SpringApplication.run(PromptLabApplication.class, args);
    }
}

package com.promptlab.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Configuration
public class ExecutorConfig {
    /** Model calls are I/O bound; one virtual thread per call keeps fan-out cheap. */
    @Bean(destroyMethod = "close")
    ExecutorService modelCallExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }
}

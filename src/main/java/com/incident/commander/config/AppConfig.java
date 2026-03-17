package com.incident.commander.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

@Configuration
public class AppConfig {

    /**
     * Virtual thread executor — Java 25+.
     * Все асинхронные задачи (@Async и CompletableFuture.supplyAsync) будут
     * использовать виртуальные потоки вместо platform threads.
     */
    @Bean(name = "taskExecutor")
    public Executor taskExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    /**
     * Shared RestClient.Builder — каждый клиент создаёт свой RestClient
     * через builder.baseUrl(...).defaultHeader(...).build()
     */
    @Bean
    public RestClient.Builder restClientBuilder() {
        return RestClient.builder();
    }
}

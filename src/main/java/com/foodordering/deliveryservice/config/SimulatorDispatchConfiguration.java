package com.foodordering.deliveryservice.config;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.ThreadPoolExecutor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
		prefix = "delivery.dispatch",
		name = "enabled",
		havingValue = "true",
		matchIfMissing = true)
@EnableScheduling
public class SimulatorDispatchConfiguration {

	@Bean
	HttpClient simulatorDispatchHttpClient(DeliveryProperties properties) {
		return HttpClient.newBuilder()
				.connectTimeout(Duration.ofMillis(properties.timeouts().connectMillis()))
				.build();
	}

	@Bean("simulatorDispatchExecutor")
	TaskExecutor simulatorDispatchExecutor(DeliveryProperties properties) {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setCorePoolSize(properties.dispatch().workerConcurrency());
		executor.setMaxPoolSize(properties.dispatch().workerConcurrency());
		executor.setQueueCapacity(0);
		executor.setThreadNamePrefix("simulator-dispatch-");
		executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
		return executor;
	}
}

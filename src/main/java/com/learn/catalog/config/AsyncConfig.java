package com.learn.catalog.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

/**
 * Enables Spring's {@code @Async} support and provides a dedicated, bounded
 * thread pool for the bulk CSV suggestion endpoint.
 *
 * <p><strong>Why a dedicated pool?</strong>
 * Each bulk-suggest row fires 2-3 OpenAI calls. With the JVM's common
 * ForkJoinPool (used by {@code parallelStream()}), long-running I/O tasks
 * starve every other parallel workload in the app. A dedicated pool keeps
 * the fan-out isolated and lets us bound concurrency to a safe number.
 *
 * <p><strong>Why bounded?</strong>
 * OpenAI enforces RPM (requests-per-minute) and TPM (tokens-per-minute)
 * limits. Unbounded concurrency would trigger HTTP 429s on larger CSVs.
 * Tuning: start at 8 threads (≈ 24 concurrent OpenAI calls after the 3
 * sub-requests per row). Raise to 16 if your OpenAI tier allows more.
 *
 * <p>All values are overridable from {@code application.yml} under
 * {@code bulk-suggest.executor.*}.
 */
@Slf4j
@Configuration
@EnableAsync
public class AsyncConfig {

    @Value("${bulk-suggest.executor.core-pool-size:8}")
    private int corePoolSize;

    @Value("${bulk-suggest.executor.max-pool-size:8}")
    private int maxPoolSize;

    @Value("${bulk-suggest.executor.queue-capacity:200}")
    private int queueCapacity;

    @Value("${bulk-suggest.executor.keep-alive-seconds:60}")
    private int keepAliveSeconds;

    /**
     * Dedicated executor referenced by
     * {@code @Async("bulkSuggestExecutor")} in {@code AiSuggestionService}.
     */
    @Bean(name = "bulkSuggestExecutor")
    public Executor bulkSuggestExecutor() {
        ThreadPoolTaskExecutor ex = new ThreadPoolTaskExecutor();
        ex.setCorePoolSize(corePoolSize);
        ex.setMaxPoolSize(maxPoolSize);
        ex.setQueueCapacity(queueCapacity);
        ex.setKeepAliveSeconds(keepAliveSeconds);
        ex.setThreadNamePrefix("bulk-suggest-");
        // When queue is full, the submitting thread runs the task itself —
        // natural backpressure instead of rejecting the request outright.
        ex.setRejectedExecutionHandler(new java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy());
        ex.initialize();

        log.info("bulkSuggestExecutor initialized — core={}, max={}, queue={}",
            corePoolSize, maxPoolSize, queueCapacity);
        return ex;
    }
}

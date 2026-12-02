package com.example.conversationtitle.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;

@Configuration
@EnableAsync
public class AppConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    /**
     * Plain HTTP/1.1 + Content-Length for every RestClient, including the one
     * Spring AI uses for model calls. The default JDK HttpClient prefers
     * HTTP/2 and emits "Upgrade: h2c" + chunked bodies on cleartext http://
     * URLs, which some OpenAI-compatible relays reject as
     * "invalid JSON request body".
     *
     * Same fix as company-research-agent (commits 4f4b614 and e64e703).
     */
    @Bean
    public RestClient.Builder restClientBuilder() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) Duration.ofSeconds(8).toMillis());
        factory.setReadTimeout((int) Duration.ofSeconds(120).toMillis());
        // Always connect directly, ignoring any macOS system proxy (e.g.
        // Shadowrocket on 127.0.0.1:1082). Local proxies stall or kill the
        // silent connections a reasoning model produces.
        factory.setProxy(java.net.Proxy.NO_PROXY);
        return RestClient.builder()
                .requestFactory(factory)
                // Declaring the body length forces Content-Length framing, so
                // Transfer-Encoding: chunked disappears.
                .requestInterceptor((request, body, execution) -> {
                    if (request.getHeaders().getContentLength() < 0) {
                        request.getHeaders().setContentLength(body.length);
                    }
                    return execution.execute(request, body);
                });
    }

    /**
     * Bounded executor for title generation. Title calls run off the caller's
     * thread so a slow model never delays the main agent's turn; the bound
     * keeps a burst of conversations from flooding the model endpoint.
     */
    @Bean("titleExecutor")
    public ThreadPoolTaskExecutor titleExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(100);
        executor.setThreadNamePrefix("title-agent-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        return executor;
    }

}

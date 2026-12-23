package com.kilogram.backendcore.config;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.InetSocketAddress;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** WP-C / H1: a hanging AI service must not hang request threads. */
class RestTemplateTimeoutTest {

    @Test
    void slowServer_failsFastWithResourceAccessException() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/slow", exchange -> {
            try {
                Thread.sleep(5000);
                exchange.sendResponseHeaders(200, -1);
            } catch (Exception ignored) {
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            RestTemplate rt = new RestTemplateConfig().restTemplate(500, 1000);
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/slow";

            long start = System.nanoTime();
            assertThatThrownBy(() -> rt.getForObject(url, String.class)).isInstanceOf(ResourceAccessException.class);
            Duration took = Duration.ofNanos(System.nanoTime() - start);

            assertThat(took).isLessThan(Duration.ofSeconds(3));
        } finally {
            server.stop(0);
        }
    }
}

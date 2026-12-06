package com.hottalk.hottalkserver.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.*;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import java.lang.reflect.Type;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="SSUM_REDIS_TEST", matches="true")
class ChatSocketTest {
    @Configuration
    @EnableWebSocketMessageBroker
    @Import({ChatDelivery.class, ServletWebServerFactoryAutoConfiguration.class,
        org.springframework.boot.autoconfigure.websocket.servlet.WebSocketServletAutoConfiguration.class,
        org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration.class})
    static class Server implements WebSocketMessageBrokerConfigurer {
        public void registerStompEndpoints(StompEndpointRegistry registry) { registry.addEndpoint("/test"); }
        public void configureMessageBroker(MessageBrokerRegistry registry) { registry.enableSimpleBroker("/topic"); }
        @Bean ObjectMapper mapper() { return new ObjectMapper(); }
        @Bean LettuceConnectionFactory connection() { return new LettuceConnectionFactory("127.0.0.1", 6381); }
        @Bean StringRedisTemplate redis(LettuceConnectionFactory factory) { return new StringRedisTemplate(factory); }
    }

    private ServletWebServerApplicationContext start(String channel) {
        return (ServletWebServerApplicationContext) new SpringApplicationBuilder(Server.class)
                .run("--server.address=127.0.0.1", "--server.port=0", "--chat.redis.enabled=true",
                        "--chat.redis.channel=" + channel, "--spring.config.name=isolated-test");
    }

    @Test
    void receivesAcrossTwoServers() throws Exception {
        String channel = UUID.randomUUID().toString();
        String room = "/topic/chatroom/42";
        try (var sender = start(channel); var receiver = start(channel)) {
            var client = new WebSocketStompClient(new StandardWebSocketClient());
            client.setMessageConverter(new MappingJackson2MessageConverter());
            client.start();
            try {
                String url = "ws://127.0.0.1:" + receiver.getWebServer().getPort() + "/test";
                var session = client.connectAsync(url, new StompSessionHandlerAdapter() {}).get(10, TimeUnit.SECONDS);
                var received = new LinkedBlockingQueue<Integer>();
                session.subscribe(room, new StompFrameHandler() {
                    public Type getPayloadType(StompHeaders headers) { return Map.class; }
                    public void handleFrame(StompHeaders headers, Object payload) {
                        received.add((Integer) ((Map<?, ?>) payload).get("id"));
                    }
                });
                var delivery = sender.getBean(ChatDelivery.class);
                // 구독이 등록된 뒤부터 측정
                for (int i = 0; i < 50; i++) {
                    delivery.convertAndSend(room, Map.of("id", -1));
                    if (received.poll(100, TimeUnit.MILLISECONDS) != null) break;
                }
                Set<Integer> ids = new HashSet<>();
                long start = System.nanoTime();
                for (int i = 0; i < 100; i++) delivery.convertAndSend(room, Map.of("id", i));
                while (ids.size() < 100) {
                    Integer id = received.poll(5, TimeUnit.SECONDS);
                    assertNotNull(id);
                    if (id >= 0) assertTrue(id < 100 && ids.add(id));
                }
                System.out.println("batchMillis=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
                session.disconnect();
            } finally {
                client.stop();
            }
        }
    }
}

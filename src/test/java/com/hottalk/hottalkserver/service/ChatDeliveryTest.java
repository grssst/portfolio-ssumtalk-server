package com.hottalk.hottalkserver.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ChatDeliveryTest {
    @Test
    void redisFailureStillDeliversLocally() {
        var local = mock(SimpMessagingTemplate.class);
        var redis = mock(StringRedisTemplate.class);
        when(redis.convertAndSend(eq("test"), anyString()))
                .thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("연결 실패"));
        var delivery = new ChatDelivery(local, redis, new ObjectMapper(), "test");
        org.springframework.test.util.ReflectionTestUtils.setField(delivery, "enabled", true);
        delivery.convertAndSend("/topic/chatroom/1", "message");
        verify(local).convertAndSend("/topic/chatroom/1", "message");
        verify(redis).convertAndSend(eq("test"), anyString());
    }

    private AnnotationConfigApplicationContext node(String channel) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test",
                Map.of("chat.redis.enabled", "true", "chat.redis.channel", channel)));
        context.registerBean(LettuceConnectionFactory.class, () -> new LettuceConnectionFactory("127.0.0.1", 6381));
        context.registerBean(StringRedisTemplate.class, () -> new StringRedisTemplate(context.getBean(LettuceConnectionFactory.class)));
        context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
        context.registerBean(SimpMessagingTemplate.class, () -> mock(SimpMessagingTemplate.class));
        context.register(ChatDelivery.class);
        context.refresh();
        return context;
    }

    @Test
    @EnabledIfEnvironmentVariable(named="SSUM_REDIS_TEST", matches="true")
    void forwardsOnceAcrossContexts() {
        String channel = UUID.randomUUID().toString();
        try (var first = node(channel); var second = node(channel)) {
            String room = "/topic/chatroom/1";
            for (int i = 0; i < 100; i++) {
                first.getBean(ChatDelivery.class).convertAndSend(room, Map.of("id", i));
            }
            var remote = second.getBean(SimpMessagingTemplate.class);
            verify(remote, timeout(5000).times(100)).convertAndSend(eq(room), any(Object.class));
            for (int i = 0; i < 100; i++) {
                verify(remote).convertAndSend(room, new ObjectMapper().createObjectNode().put("id", i));
            }
            verify(first.getBean(SimpMessagingTemplate.class), times(100)).convertAndSend(eq(room), any(Object.class));
        }
    }
}

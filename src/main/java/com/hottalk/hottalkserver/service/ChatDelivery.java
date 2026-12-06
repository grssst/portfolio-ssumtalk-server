package com.hottalk.hottalkserver.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

@Component
public class ChatDelivery {
    private final SimpMessagingTemplate local;
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final String channel;
    private final String instance = UUID.randomUUID().toString();
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ChatDelivery.class);

    public ChatDelivery(SimpMessagingTemplate local, StringRedisTemplate redis, ObjectMapper mapper,
                        @Value("${chat.redis.channel:ssumtalk.chat}") String channel) {
        this.local = local;
        this.redis = redis;
        this.mapper = mapper;
        this.channel = channel;
    }

    @Value("${chat.redis.enabled:false}")
    private boolean enabled;

    record Event(String origin, String destination, JsonNode payload) {}

    public void convertAndSend(String destination, Object message) {
        local.convertAndSend(destination, message);
        if (!enabled) return;
        try {
            Event event = new Event(instance, destination, mapper.valueToTree(message));
            redis.convertAndSend(channel, mapper.writeValueAsString(event));
        } catch (Exception error) {
            log.warn("다른 서버로 채팅 전달 실패. 저장된 대화 내역에서 재조회 필요", error);
        }
    }

    @Bean
    @ConditionalOnProperty(name = "chat.redis.enabled", havingValue = "true")
    RedisMessageListenerContainer chatSubscription() {
        var container = new RedisMessageListenerContainer();
        container.setConnectionFactory(redis.getRequiredConnectionFactory());
        container.addMessageListener((message, pattern) -> {
            try {
                Event event = mapper.readValue(new String(message.getBody(), StandardCharsets.UTF_8), Event.class);
                // 발신 서버는 이미 전송했으므로 제외하고, 수신 서버는 저장이나 푸시 없이 구독자에게만 전달
                if (!instance.equals(event.origin()) && event.destination().startsWith("/topic/")) {
                    local.convertAndSend(event.destination(), event.payload());
                }
            } catch (Exception error) {
                log.warn("채팅 구독 메시지 처리 실패", error);
            }
        }, new ChannelTopic(channel));
        return container;
    }
}

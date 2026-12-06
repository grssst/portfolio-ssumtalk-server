package com.hottalk.hottalkserver.util;

import com.hottalk.hottalkserver.service.ChatAccess;
import org.springframework.messaging.*;
import org.springframework.messaging.simp.stomp.*;
import org.springframework.messaging.support.*;
import org.springframework.stereotype.Component;
import java.security.Principal;

@Component
public class ChatFrames implements ChannelInterceptor {
    private final ChatAccess access;
    private record Login(String subject, java.time.Instant expires) {}
    private final java.util.Map<String, Login> sessions = new java.util.concurrent.ConcurrentHashMap<>();

    public ChatFrames(ChatAccess access) { this.access = access; }

    @org.springframework.context.event.EventListener
    public void disconnected(org.springframework.web.socket.messaging.SessionDisconnectEvent event) {
        sessions.remove(event.getSessionId());
    }

    private Login current(String id) {
        Login login = id == null ? null : sessions.get(id);
        if (login == null || !login.expires().isAfter(java.time.Instant.now())) throw ChatAccess.denied();
        return login;
    }

    // 구독 후 강퇴된 회원에게도 메시지가 갈 수 있어 전달 직전에 다시 확인한다.
    public ChannelInterceptor outbound() {
        return new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                var h = org.springframework.messaging.simp.SimpMessageHeaderAccessor.wrap(message);
                if (h.getMessageType() != org.springframework.messaging.simp.SimpMessageType.MESSAGE) return message;
                String path = h.getDestination();
                if (path == null || !path.startsWith(PREFIX)) return null;
                try {
                    access.require(current(h.getSessionId()).subject(), path.substring(PREFIX.length()));
                    return message;
                } catch (org.springframework.security.access.AccessDeniedException denied) {
                    return null;
                }
            }
        };
    }
    private static final String PREFIX = "/topic/chatroom/";

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        var h = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (h == null || h.getCommand() == null) return message;
        String path = h.getDestination();
        switch (h.getCommand()) {
            case CONNECT, STOMP -> {
                String auth = h.getFirstNativeHeader("Authorization");
                if (auth == null || !auth.startsWith("Bearer ")) throw ChatAccess.denied();
                var claims = JwtUtil.validateTokenAndGetClaims(auth.substring(7));
                String subject = claims.getSubject();
                if (subject == null || claims.getExpiration() == null) throw ChatAccess.denied();
                var user = access.user(subject);
                h.setUser((Principal) () -> subject);
                h.getSessionAttributes().put("myUserId", user.getId().toString());
                String room = h.getFirstNativeHeader("roomId");
                if (room != null) {
                    access.require(subject, room);
                    h.getSessionAttributes().put("roomId", room);
                }
                sessions.put(h.getSessionId(), new Login(subject, claims.getExpiration().toInstant()));
            }
            case SUBSCRIBE -> {
                if (h.getUser() == null || path == null || !path.startsWith(PREFIX)) throw ChatAccess.denied();
                access.require(current(h.getSessionId()).subject(), path.substring(PREFIX.length()));
            }
            case SEND -> {
                current(h.getSessionId());
                if (h.getUser() == null || !("/app/postMessage".equals(path)
                        || "/app/postMessage/meeting".equals(path))) throw ChatAccess.denied();
            }
            case DISCONNECT, UNSUBSCRIBE, ACK, NACK -> {}
            default -> throw ChatAccess.denied();
        }
        return message;
    }
}

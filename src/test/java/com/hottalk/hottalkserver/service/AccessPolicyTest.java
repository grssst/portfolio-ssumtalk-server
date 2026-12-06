package com.hottalk.hottalkserver.service;

import com.hottalk.hottalkserver.config.SecurityConfig;
import com.hottalk.hottalkserver.model.User;
import com.hottalk.hottalkserver.repository.*;
import com.hottalk.hottalkserver.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.stomp.*;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.bind.annotation.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

class AccessPolicyTest {
    @RestController
    @org.springframework.web.servlet.config.annotation.EnableWebMvc
    public static class Endpoint {
        @GetMapping("/api/admin/reports") public String reports() { return "ok"; }
    }

    @Test void appleChecksSignatureAndAudience() throws Exception {
        var generator = java.security.KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        var key = (java.security.interfaces.RSAPublicKey) pair.getPublic();
        var algorithm = com.auth0.jwt.algorithms.Algorithm.RSA256(key,
                (java.security.interfaces.RSAPrivateKey) pair.getPrivate());
        String token = com.auth0.jwt.JWT.create().withSubject("owner").withIssuer("https://appleid.apple.com")
                .withAudience("app").withExpiresAt(new Date(System.currentTimeMillis()+60000)).sign(algorithm);
        var identity = new AppleIdentity();
        assertEquals("owner", identity.verify(token,"app",key).getSubject());
        assertThrows(com.auth0.jwt.exceptions.JWTVerificationException.class, () -> identity.verify(token,"other",key));
        var other = (java.security.interfaces.RSAPublicKey) generator.generateKeyPair().getPublic();
        assertThrows(com.auth0.jwt.exceptions.JWTVerificationException.class, () -> identity.verify(token,"app",other));
    }

    @Test void adminRequiresRole() throws Exception {
        try (var ctx = new AnnotationConfigWebApplicationContext()) {
            ctx.setServletContext(new MockServletContext());
            ctx.register(SecurityConfig.class, JwtAuthenticationFilter.class, Endpoint.class);
            ctx.refresh();
            var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(ctx)
                    .apply(springSecurity()).build();
            String path = "/api/admin/reports";
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            try (var jwt = mockStatic(JwtUtil.class)) {
                var claims = mock(io.jsonwebtoken.Claims.class);
                when(claims.getSubject()).thenReturn("member");
                jwt.when(() -> JwtUtil.validateTokenAndGetClaims("test")).thenReturn(claims);
                mvc.perform(get(path).header("Authorization", "Bearer test")).andExpect(status().isForbidden());
                when(claims.get("role")).thenReturn("admin");
                mvc.perform(get(path).header("Authorization", "Bearer test")).andExpect(status().isOk());
            }
        }
    }

    @Test void membershipAndRevocation() {
        var users = mock(UserRepository.class);
        var rooms = mock(UserChatRoomsRepository.class);
        var user = mock(User.class);
        when(user.getId()).thenReturn(7L);
        when(users.findByExternalUserId("me")).thenReturn(Optional.of(user));
        when(rooms.existsByUserIdAndRoomId(7L, "meeting_4_7")).thenReturn(true);
        var members = mock(MeetingParticipantsRepository.class);
        when(members.findByMeetingIdAndUser_ExternalUserId(4L, "me")).thenReturn(Optional.of(mock(com.hottalk.hottalkserver.model.MeetingParticipant.class)));
        var access = new ChatAccess(users, rooms, members);
        assertEquals("8", access.recipient(user, "room_7_8"));
        assertThrows(AccessDeniedException.class, () -> access.recipient(user, "room_1_2"));
        assertSame(user, access.require("me", "meeting_4"));
        assertThrows(AccessDeniedException.class, () -> access.require("me", "meeting_4_8"));
        assertThrows(AccessDeniedException.class, () -> access.require("me", "room_1_2"));
        var frames = new ChatFrames(access);
        var connect = StompHeaderAccessor.create(StompCommand.CONNECT);
        connect.setSessionId("s");
        connect.setSessionAttributes(new HashMap<>());
        assertThrows(AccessDeniedException.class, () -> frames.preSend(frame(connect), null));
        try (var jwt = mockStatic(JwtUtil.class)) {
            var claims = mock(io.jsonwebtoken.Claims.class);
            when(claims.getSubject()).thenReturn("me");
            when(claims.getExpiration()).thenReturn(new Date(System.currentTimeMillis()+60000));
            jwt.when(() -> JwtUtil.validateTokenAndGetClaims("test")).thenReturn(claims);
            connect.setNativeHeader("Authorization", "Bearer test");
            frames.preSend(frame(connect), null);
            var sub = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
            sub.setSessionId("s");
            sub.setUser(connect.getUser());
            sub.setDestination("/topic/chatroom/**");
            assertThrows(AccessDeniedException.class, () -> frames.preSend(frame(sub), null));
            sub.setDestination("/topic/chatroom/meeting_4");
            assertNotNull(frames.preSend(frame(sub), null));
            var out = StompHeaderAccessor.create(StompCommand.MESSAGE);
            out.setSessionId("s");
            out.setDestination(sub.getDestination());
            assertNotNull(frames.outbound().preSend(frame(out), null));
            when(rooms.existsByUserIdAndRoomId(7L, "meeting_4_7")).thenReturn(false);
            assertNull(frames.outbound().preSend(frame(out), null));
        }
    }

    private org.springframework.messaging.Message<byte[]> frame(StompHeaderAccessor h) {
        h.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], h.getMessageHeaders());
    }
}

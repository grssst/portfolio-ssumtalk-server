package com.hottalk.hottalkserver.service;

import com.hottalk.hottalkserver.model.User;
import com.hottalk.hottalkserver.repository.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

@Service
public record ChatAccess(UserRepository users, UserChatRoomsRepository rooms, MeetingParticipantsRepository members) {
    public User user(String subject) {
        return users.findByExternalUserId(subject).orElseThrow(ChatAccess::denied);
    }

    public User require(String subject, String room) {
        User user = user(subject);
        if (room == null || !room.matches("[a-zA-Z0-9_-]+")) throw denied();
        String key = room;
        // 모임 구독 주소는 공통이지만 참여 기록은 회원별로 저장한다.
        if (room.startsWith("meeting_")) {
            String[] parts = room.split("_", -1);
            if (!room.matches("meeting_[0-9]+(_[0-9]+)?")) throw denied();
            if (members.findByMeetingIdAndUser_ExternalUserId(Long.valueOf(parts[1]), subject).isEmpty()) throw denied();
            key = "meeting_" + parts[1] + "_" + user.getId();
            if (parts.length == 3 && !room.equals(key)) throw denied();
        }
        if (!rooms.existsByUserIdAndRoomId(user.getId(), key)) throw denied();
        return user;
    }

    // 개인방의 수신자도 요청 본문 대신 서버에서 확인한 방 번호로 정한다.
    public String recipient(User actor, String room) {
        if (room.startsWith("meeting_")) return "meeting_" + room.split("_")[1];
        if (!room.matches("room_[0-9]+_[0-9]+")) throw denied();
        String[] ids = room.split("_");
        String me = actor.getId().toString();
        if (me.equals(ids[1])) return ids[2];
        if (me.equals(ids[2])) return ids[1];
        throw denied();
    }

    public static AccessDeniedException denied() {
        return new AccessDeniedException("채팅방 접근 권한이 없습니다.");
    }
}

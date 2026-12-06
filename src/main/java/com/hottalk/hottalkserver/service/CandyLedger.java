package com.hottalk.hottalkserver.service;

import com.hottalk.hottalkserver.model.*;
import com.hottalk.hottalkserver.repository.*;
import jakarta.persistence.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class CandyLedger {
    private final UserRepository users;
    private final BalanceHistoryRepository history;
    @PersistenceContext private EntityManager em;

    public CandyLedger(UserRepository users, BalanceHistoryRepository history) {
        this.users = users;
        this.history = history;
    }

    public User lock(String externalId) {
        return lock(users.findByExternalUserId(externalId).orElseThrow().getId());
    }

    public User lock(Long id) {
        User user = users.findById(id).orElseThrow();
        // 먼저 읽은 회원 정보가 남아 있을 수 있어 잠금을 잡으면서 잔액을 다시 읽는다.
        em.refresh(user, LockModeType.PESSIMISTIC_WRITE);
        return user;
    }

    public int change(User user, Long transaction, int amount, String reason) {
        em.lock(user, LockModeType.PESSIMISTIC_WRITE);
        int before = user.getCandy() == null ? 0 : user.getCandy();
        int after = Math.addExact(before, amount);
        if (after < 0) throw new IllegalArgumentException("캔디가 부족합니다.");
        user.setCandy(after);
        BalanceHistory row = new BalanceHistory();
        row.setUserId(user.getId());
        row.setExternalUserId(user.getExternalUserId());
        row.setChangeType(reason);
        row.setAmount(amount);
        row.setBalanceBefore(before);
        row.setBalanceAfter(after);
        row.setRelatedTransactionId(transaction);
        history.save(row);
        return after;
    }

    @Transactional
    public int adjust(Long id, int amount, String reason) {
        if (amount < 0) throw new IllegalArgumentException("음수는 입력할 수 없습니다.");
        User user = lock(id);
        int delta = switch (reason) {
            case "adminAdd" -> amount;
            case "AdminRemove" -> -amount;
            case "AdminSet" -> amount - (user.getCandy() == null ? 0 : user.getCandy());
            default -> throw new IllegalArgumentException("잘못된 조정 사유입니다.");
        };
        return change(user, null, delta, reason);
    }
}

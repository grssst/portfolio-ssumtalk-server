package com.hottalk.hottalkserver.controller;

import com.apple.itunes.storekit.model.Environment;
import com.apple.itunes.storekit.model.NotificationTypeV2;
import com.apple.itunes.storekit.verification.SignedDataVerifier;
import com.apple.itunes.storekit.verification.VerificationException;
import com.hottalk.hottalkserver.service.CandyService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.util.Set;

@RestController
@ConditionalOnProperty(name="store.apple.notifications", havingValue="true")
public class AppleRefundController {
    private final CandyService candy;
    private final SignedDataVerifier verifier;

    public AppleRefundController(CandyService candy, @Value("${store.apple.root}") Resource root,
            @Value("${store.application-id:com.grsst.MyHotTalk}") String bundle,
            @Value("${store.apple.id}") Long appId) throws IOException {
        this.candy = candy;
        try (var certificate = root.getInputStream()) {
            verifier = new SignedDataVerifier(Set.of(certificate), bundle, appId, Environment.PRODUCTION, true);
        }
    }

    public record Notification(String signedPayload) {}

    @PostMapping("/api/purchase/apple/notifications")
    public void receive(@RequestBody Notification notification) throws VerificationException {
        if (notification.signedPayload() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        // 알림과 내부 거래의 서명을 각각 확인한다. 검증 실패 시 성공 응답을 보내지 않는다.
        var event = verifier.verifyAndDecodeNotification(notification.signedPayload());
        if (event.getNotificationType() != NotificationTypeV2.REFUND) return;
        var transaction = verifier.verifyAndDecodeTransaction(event.getData().getSignedTransactionInfo());
        String id = transaction.getTransactionId();
        if (id == null || id.isBlank() || transaction.getRevocationDate() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        candy.cancelIos(id);
    }
}

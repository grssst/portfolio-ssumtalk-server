package com.hottalk.hottalkserver.service;

import com.hottalk.hottalkserver.model.User;
import com.hottalk.hottalkserver.repository.*;
import com.hottalk.hottalkserver.util.JwtUtil;
import com.hottalk.hottalkserver.util.GooglePlayAuthService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.locationtech.jts.geom.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.*;
import org.springframework.web.client.RestTemplate;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "SSUM_MYSQL_TEST", matches = "true")
@DataJpaTest(showSql = false, properties = {
    "spring.datasource.url=jdbc:mysql://127.0.0.1:3307/ssumtalk_test?allowPublicKeyRetrieval=true&useSSL=false",
    "spring.datasource.username=ssumtest", "spring.datasource.password=localTestOnly",
    "spring.jpa.hibernate.ddl-auto=update", "ios.shared-secret=test", "spring.config.name=isolated-test"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({CandyService.class, CandyLedger.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class IosPurchaseMysqlTest {
    @MockBean GooglePlayAuthService google;
    @MockBean FcmService fcm;
    @Autowired CandyService service;
    @Autowired CandyLedger ledger;

    @Test
    void refundAndSpendingNeverOverdraw() throws Exception {
        var buyer = buyer(10);
        String key = buyer.getExternalUserId();
        Long id = users.findByExternalUserId(key).orElseThrow().getId();
        var receipt = order().put("obfuscatedExternalAccountId", service.accountToken(key));
        assertTrue(service.applyAndroid(buyer, receipt).isSuccess());
        var start = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var refund = pool.submit(() -> {
                start.await();
                service.cancelAndroid(receipt.get("orderId").asText(), buyer.getPurchaseToken());
                return true;
            });
            var spend = pool.submit(() -> {
                start.await();
                try {
                    ledger.adjust(id, 20, "AdminRemove");
                    return true;
                } catch (IllegalArgumentException insufficient) {
                    return false;
                }
            });
            refund.get();
            boolean spent = spend.get();
            assertEquals(spent ? 20 : 10, users.findById(id).orElseThrow().getCandy());
            ledger.adjust(id, 30, "adminAdd");
            service.retryRefunds();
            service.retryRefunds();
            assertEquals(spent ? 20 : 40, users.findById(id).orElseThrow().getCandy());
        }
    }

    @Test
    void missingOwnerCannotClaim() {
        var buyer = buyer(0);
        assertFalse(service.applyAndroid(buyer, order()).isSuccess());
        assertEquals(0, users.findByExternalUserId(buyer.getExternalUserId()).orElseThrow().getCandy());
    }

    @Test
    void concurrentCreditAndDebitKeepBothChanges() throws Exception {
        var buyer = buyer(50);
        String key = buyer.getExternalUserId();
        Long id = users.findByExternalUserId(key).orElseThrow().getId();
        var receipt = order().put("obfuscatedExternalAccountId", service.accountToken(key));
        var start = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var credit = pool.submit(() -> { start.await(); return service.applyAndroid(buyer, receipt).isSuccess(); });
            var debit = pool.submit(() -> { start.await(); return ledger.adjust(id, 10, "AdminRemove"); });
            assertTrue(credit.get());
            debit.get();
        }
        assertEquals(70, users.findById(id).orElseThrow().getCandy());
        assertThrows(IllegalArgumentException.class, () -> ledger.adjust(id, 71, "AdminRemove"));
        assertEquals(70, users.findById(id).orElseThrow().getCandy());
    }
    @Autowired UserRepository users;
    @Autowired PurchaseTransactionIosRepository purchases;
    @Autowired BalanceHistoryRepository history;
    @Autowired PurchaseTransactionAndroidRepository android;

    private com.hottalk.hottalkserver.dto.PurchaseVerifyRequestAndroidDTO buyer(int balance) {
        String id = UUID.randomUUID().toString();
        User user = new User(id, "google");
        user.setLocation(new GeometryFactory(new PrecisionModel(), 4326).createPoint(new Coordinate(127, 37)));
        user.setCandy(balance);
        users.saveAndFlush(user);
        var request = new com.hottalk.hottalkserver.dto.PurchaseVerifyRequestAndroidDTO();
        request.setExternalUserId(id);
        request.setPurchaseToken(id);
        request.setProductId("com.grsst.myhottalk.candy_30");
        return request;
    }

    private com.fasterxml.jackson.databind.node.ObjectNode order() {
        return new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode()
                .put("orderId", UUID.randomUUID().toString()).put("purchaseState", 0);
    }

    @Test
    void wrongAccountCannotClaimEvenBeforeOwner() {
        var owner = buyer(0);
        var other = buyer(0);
        var receipt = order().put("obfuscatedExternalAccountId", service.accountToken(owner.getExternalUserId()));
        assertFalse(service.applyAndroid(other, receipt).isSuccess());
        assertEquals(30, service.applyAndroid(owner, receipt).getUpdatedCandy());
    }

    @Test
    void cancellationBeforePaymentBlocksLateApproval() {
        var buyer = buyer(0);
        var order = order().put("obfuscatedExternalAccountId", service.accountToken(buyer.getExternalUserId()));
        service.cancelAndroid(order.get("orderId").asText(), buyer.getPurchaseToken());
        assertFalse(service.applyAndroid(buyer, order).isSuccess());
        assertEquals(0, users.findByExternalUserId(buyer.getExternalUserId()).orElseThrow().getCandy());
    }

    @Test
    void competingAccountsCannotBothClaimAnOrder() throws Exception {
        var first = buyer(0);
        var second = buyer(0);
        second.setPurchaseToken(first.getPurchaseToken());
        var order = order().put("obfuscatedExternalAccountId", service.accountToken(first.getExternalUserId()));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> service.applyAndroid(first, order).isSuccess());
            var b = pool.submit(() -> service.applyAndroid(second, order).isSuccess());
            assertNotEquals(a.get(), b.get());
        }
        assertEquals(30, users.findByExternalUserId(first.getExternalUserId()).orElseThrow().getCandy()
                + users.findByExternalUserId(second.getExternalUserId()).orElseThrow().getCandy());
    }

    @Test
    void repeatedPaymentAndRefundChangeBalanceOnce() {
        var buyer = buyer(10);
        var order = order().put("obfuscatedExternalAccountId", service.accountToken(buyer.getExternalUserId()));
        assertEquals(40, service.applyAndroid(buyer, order).getUpdatedCandy());
        assertEquals(40, service.applyAndroid(buyer, order).getUpdatedCandy());
        order.put("purchaseState", 1);
        assertEquals(10, service.applyAndroid(buyer, order).getUpdatedCandy());
        assertEquals(10, service.applyAndroid(buyer, order).getUpdatedCandy());
        assertFalse(service.applyAndroid(buyer, order.put("purchaseState", 0)).isSuccess());
    }

    @Test
    void failedCreditRollsBackOrderAndAllowsRetry() {
        var buyer = buyer(Integer.MAX_VALUE);
        var order = order().put("obfuscatedExternalAccountId", service.accountToken(buyer.getExternalUserId()));
        assertThrows(ArithmeticException.class, () -> service.applyAndroid(buyer, order));
        assertNull(android.findByOrderId(order.get("orderId").asText()));
        User user = users.findByExternalUserId(buyer.getExternalUserId()).orElseThrow();
        user.setCandy(0);
        users.saveAndFlush(user);
        assertEquals(30, service.applyAndroid(buyer, order).getUpdatedCandy());
    }

    @Test
    void insufficientBalanceDefersRecoveryUntilRechecked() {
        var buyer = buyer(0);
        var order = order().put("obfuscatedExternalAccountId", service.accountToken(buyer.getExternalUserId()));
        service.applyAndroid(buyer, order);
        User user = users.findByExternalUserId(buyer.getExternalUserId()).orElseThrow();
        user.setCandy(5);
        users.saveAndFlush(user);
        order.put("purchaseState", 1);
        assertEquals(5, service.applyAndroid(buyer, order).getUpdatedCandy());
        user.setCandy(35);
        users.saveAndFlush(user);
        service.retryRefunds();
        assertEquals(5, users.findByExternalUserId(buyer.getExternalUserId()).orElseThrow().getCandy());
        assertEquals(5, service.applyAndroid(buyer, order).getUpdatedCandy());
        assertEquals(5, service.applyAndroid(buyer, order).getUpdatedCandy());
    }

    @Test
    void iosRefundOnlyReversesCancelledItem() {
        String id = buyer(0).getExternalUserId();
        String receipt = """
            {"status":0,"receipt":{"bundle_id":"com.grsst.MyHotTalk","in_app":[
              {"transaction_id":"%s-a","product_id":"com.grsst.myhottalk.candy_30"},
              {"transaction_id":"%s-b","product_id":"com.grsst.myhottalk.candy_100"}
            ]}}
            """.formatted(id, id).replace("\"transaction_id\"", "\"app_account_token\":\"" + service.accountToken(id) + "\",\"transaction_id\"");
        String refund = receipt.replace("candy_30\"", "candy_30\",\"cancellation_date_ms\":\"1\"");
        try (var jwt = mockStatic(JwtUtil.class);
             var http = mockConstruction(RestTemplate.class, (client, context) ->
                     when(client.postForEntity(anyString(), any(), eq(String.class)))
                             .thenReturn(ResponseEntity.ok(context.getCount() == 1 ? receipt : refund)))) {
            jwt.when(() -> JwtUtil.validateToken("test")).thenReturn(id);
            assertEquals(130, service.verifyAndCompletePurchaseIos("Bearer test", "test").getUpdatedCandy());
            assertEquals(100, service.verifyAndCompletePurchaseIos("Bearer test", "test").getUpdatedCandy());
            assertEquals(100, service.verifyAndCompletePurchaseIos("Bearer test", "test").getUpdatedCandy());
        }
    }

    @Test
    void distinctOrdersAccumulate() throws Exception {
        var buyer = buyer(0);
        try (var pool = Executors.newFixedThreadPool(10)) {
            List<Future<?>> requests = new ArrayList<>();
            for (int i = 0; i < 100; i++) {
                requests.add(pool.submit(() -> assertTrue(service.applyAndroid(buyer, order().put("obfuscatedExternalAccountId", service.accountToken(buyer.getExternalUserId()))).isSuccess())));
            }
            for (var request : requests) request.get(60, TimeUnit.SECONDS);
        }
        assertEquals(3000, users.findByExternalUserId(buyer.getExternalUserId()).orElseThrow().getCandy());
    }

    @Test
    void repeatedReceiptCreditsOnce() throws Exception {
        String id = UUID.randomUUID().toString();
        User user = new User(id, "apple");
        user.setLocation(new GeometryFactory(new PrecisionModel(), 4326).createPoint(new Coordinate(127, 37)));
        users.saveAndFlush(user);
        long before = history.count();
        String receipt = """
            {"status":0,"receipt":{"bundle_id":"com.grsst.MyHotTalk","in_app":[
              {"app_account_token":"%s","transaction_id":"%s","product_id":"com.grsst.myhottalk.candy_30"}
            ]}}
            """.formatted(service.accountToken(id), id);

        // 외부 인증과 애플 응답만 고정하고 요청마다 별도 트랜잭션으로 지급 처리
        try (var pool = Executors.newFixedThreadPool(10)) {
            List<Future<?>> requests = new ArrayList<>();
            for (int i = 0; i < 100; i++) {
                requests.add(pool.submit(() -> {
                    try (var jwt = mockStatic(JwtUtil.class);
                         var http = mockConstruction(RestTemplate.class, (client, context) ->
                             when(client.postForEntity(anyString(), any(), eq(String.class)))
                                 .thenReturn(ResponseEntity.ok(receipt)))) {
                        jwt.when(() -> JwtUtil.validateToken("test")).thenReturn(id);
                        service.verifyAndCompletePurchaseIos("Bearer test", "test");
                    }
                }));
            }
            for (var request : requests) {
                request.get(60, TimeUnit.SECONDS);
            }
        }
        assertEquals(30, users.findById(user.getId()).orElseThrow().getCandy());
        assertTrue(purchases.findByTransactionId(id).orElseThrow().isConsumed());
        assertEquals(before + 1, history.count());
    }
}

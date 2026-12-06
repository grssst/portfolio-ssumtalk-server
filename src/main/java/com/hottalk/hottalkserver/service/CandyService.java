package com.hottalk.hottalkserver.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hottalk.hottalkserver.dto.PurchaseVerifyRequestAndroidDTO;
import com.hottalk.hottalkserver.dto.PurchaseVerifyResponseAndroidDTO;
import com.hottalk.hottalkserver.dto.PurchaseVerifyResponseIosDTO;
import com.hottalk.hottalkserver.dto.RealtimeChatDTO;
import com.hottalk.hottalkserver.model.BalanceHistory;
import com.hottalk.hottalkserver.model.PurchaseTransactionAndroid;
import com.hottalk.hottalkserver.model.PurchaseTransactionIos;
import com.hottalk.hottalkserver.model.User;
import com.hottalk.hottalkserver.repository.BalanceHistoryRepository;
import com.hottalk.hottalkserver.repository.PurchaseTransactionAndroidRepository;
import com.hottalk.hottalkserver.repository.PurchaseTransactionIosRepository;
import com.hottalk.hottalkserver.repository.UserRepository;
import com.hottalk.hottalkserver.repository.StoreOrderRepository;
import com.hottalk.hottalkserver.util.GooglePlayAuthService;
import com.hottalk.hottalkserver.util.JwtUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.LocalDateTime;
import java.time.ZoneId;

@Service
public class CandyService {
    @PersistenceContext
    private EntityManager entityManager;
    private final PurchaseTransactionAndroidRepository transactionAndroidRepository;
    private final PurchaseTransactionIosRepository transactionIosRepository;
    private final StoreOrderRepository orders;
    private final UserRepository userRepository;
    private final BalanceHistoryRepository balanceHistoryRepository;
    private final GooglePlayAuthService googlePlayAuthService;
    private final FcmService fcmService;
    private final String SANDBOX_URL = "https://sandbox.itunes.apple.com/verifyReceipt";
    private final String PRODUCTION_URL = "https://buy.itunes.apple.com/verifyReceipt";

    @Value("${ios.shared-secret}")
    private String iosSharedSecret;

    private void notifyFailedPayment(Long userId) {
        RealtimeChatDTO alert = new RealtimeChatDTO();
        alert.setRoomId("asd");
        alert.setMessageContent("결제 실패 발생 id:" + userId);
        alert.setRecipientId("admin");
        alert.setSenderId("server");
        alert.setMyNickname("결제 실패 발생");
        fcmService.sendToSqsAdmin(alert);
    }

    public CandyService(PurchaseTransactionAndroidRepository transactionAndroidRepository,
                        UserRepository userRepository,
                        BalanceHistoryRepository balanceHistoryRepository,
                        GooglePlayAuthService googlePlayAuthService,
                        PurchaseTransactionIosRepository transactionIos,
                        FcmService fcmService, StoreOrderRepository orders, PlatformTransactionManager manager
    ) {
        this.orders = orders;
        this.manager = manager;
        this.transactionAndroidRepository = transactionAndroidRepository;
        this.userRepository = userRepository;
        this.balanceHistoryRepository = balanceHistoryRepository;
        this.googlePlayAuthService = googlePlayAuthService;
        this.transactionIosRepository = transactionIos;
        this.fcmService = fcmService;
    }

    private final PlatformTransactionManager manager;

    @Value("${store.application-id:com.grsst.MyHotTalk}")
    private String applicationId;

    @Value("${ios.allow-sandbox:false}")
    private boolean allowSandbox;

    private TransactionTemplate paymentTransaction() {
        // 스토어 응답을 받은 뒤에만 DB 연결을 사용하고, 락 대기 중 완료된 거래도 조회
        var tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(Isolation.READ_COMMITTED.value());
        return tx;
    }

    private User lockUser(String externalId) {
        User user = userRepository.findByExternalUserId(externalId).orElseThrow();
        entityManager.refresh(user, LockModeType.PESSIMISTIC_WRITE);
        return user;
    }

    private void changeBalance(User user, Long transaction, int amount, String type) {
        int before = user.getCandy();
        user.setCandy(Math.addExact(before, amount));
        BalanceHistory history = new BalanceHistory();
        history.setUserId(user.getId());
        history.setExternalUserId(user.getExternalUserId());
        history.setChangeType(type);
        history.setAmount(amount);
        history.setBalanceBefore(before);
        history.setBalanceAfter(user.getCandy());
        history.setRelatedTransactionId(transaction);
        balanceHistoryRepository.save(history);
    }

    // 스토어에 회원의 로그인 식별자를 그대로 보내지 않고 앱 전용 UUID로 대조
    public String accountToken(String externalId) {
        String value = applicationId + ":" + externalId;
        return java.util.UUID.nameUUIDFromBytes(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    private boolean matchesAccount(String externalId, String storeAccount) {
        // 계정 정보가 없는 기존 영수증은 저장된 거래 소유자와 중복 지급 여부로 확인
        return storeAccount.isBlank() || accountToken(externalId).equalsIgnoreCase(storeAccount);
    }

    public PurchaseVerifyResponseAndroidDTO verifyAndCompletePurchaseAndroid(PurchaseVerifyRequestAndroidDTO request) {
        if (!applicationId.equals(request.getPackageName()) || getCandyAmount(request.getProductId()) <= 0) {
            throw new IllegalArgumentException("등록되지 않은 앱 또는 상품");
        }
        JsonNode result = WebClient.create("https://androidpublisher.googleapis.com").get()
                .uri("/androidpublisher/v3/applications/{app}/purchases/products/{product}/tokens/{token}",
                        applicationId, request.getProductId(), request.getPurchaseToken())
                .headers(headers -> headers.setBearerAuth(googlePlayAuthService.getAccessToken()))
                .retrieve().bodyToMono(JsonNode.class).block(java.time.Duration.ofSeconds(10));
        if (result == null || !result.path("purchaseState").isInt()) {
            throw new IllegalArgumentException("구매 상태 확인 실패");
        }
        if (result.path("purchaseState").asInt() != 0) notifyFailedPayment(request.getUserId());
        return applyAndroid(request, result);
    }

    PurchaseVerifyResponseAndroidDTO applyAndroid(PurchaseVerifyRequestAndroidDTO request, JsonNode result) {
        String order = result.path("orderId").asText("");
        int state = result.path("purchaseState").asInt(-1);
        int amount = getCandyAmount(request.getProductId());
        return paymentTransaction().execute(status -> {
            User user = lockUser(request.getExternalUserId());
            boolean success = false;
            if (!order.isBlank() && amount > 0 && result.path("quantity").asInt(1) == 1
                    && matchesAccount(user.getExternalUserId(), result.path("obfuscatedExternalAccountId").asText(""))) {
                // 주문 번호는 구글이 검증한 값만 사용
                var guard = orders.acquire("android:" + order);
                if (state == 1) guard.cancel();
                PurchaseTransactionAndroid tx = transactionAndroidRepository.findByOrderId(order);
                // 이전 버전에서 대기 상태로 기록한 주문도 승인 후 한 번 지급
                boolean pending = tx != null && !tx.isVerified() && !tx.isConsumed()
                        && tx.getPurchaseState() == 2 && user.getId().equals(tx.getUserId())
                        && request.getProductId().equals(tx.getProductId())
                        && request.getPurchaseToken().equals(tx.getPurchaseToken());
                if ((tx == null || pending) && state == 0 && !guard.isCancelled()) {
                    if (tx == null) tx = new PurchaseTransactionAndroid();
                    tx.setUserId(user.getId());
                    tx.setExternalUserId(user.getExternalUserId());
                    tx.setProductId(request.getProductId());
                    tx.setOrderId(order);
                    tx.setPurchaseToken(request.getPurchaseToken());
                    tx.setPurchaseTime(LocalDateTime.now(ZoneId.of("Asia/Seoul")));
                    tx.setPurchaseState(0);
                    tx.setVerified(true);
                    tx.setConsumed(true);
                    transactionAndroidRepository.saveAndFlush(tx);
                    changeBalance(user, tx.getId(), amount, "purchase");
                    success = true;
                } else if (tx != null && user.getId().equals(tx.getUserId())
                        && request.getProductId().equals(tx.getProductId())
                        && request.getPurchaseToken().equals(tx.getPurchaseToken()) && tx.isConsumed()) {
                    if (guard.isCancelled()) {
                        tx.setPurchaseState(1);
                        // 잔액 부족 시 회수를 보류하고 다음 검증에서 다시 확인
                        if (user.getCandy() >= amount) {
                            changeBalance(user, tx.getId(), -amount, "refund");
                            tx.setConsumed(false);
                        }
                    }
                    success = state == 0 && tx.getPurchaseState() == 0;
                }
            }
            PurchaseVerifyResponseAndroidDTO response = new PurchaseVerifyResponseAndroidDTO();
            response.setStatus(state);
            response.setUpdatedCandy(user.getCandy());
            response.setSuccess(success);
            return response;
        });
    }

    public PurchaseVerifyResponseIosDTO verifyAndCompletePurchaseIos(String token, String receipt) {
        String externalId = JwtUtil.validateToken(token.replace("Bearer ", ""));
        JsonNode result = callIosReceiptValidationApi(PRODUCTION_URL, receipt);
        if (allowSandbox && result != null && result.path("status").asInt(-1) == 21007) {
            result = callIosReceiptValidationApi(SANDBOX_URL, receipt);
        }
        if (result == null) {
            throw new IllegalStateException("애플 영수증 검증 응답 없음");
        }
        int code = result.path("status").asInt(-1);
        if (code != 0) notifyFailedPayment(userRepository.findByExternalUserId(externalId).orElseThrow().getId());
        JsonNode verified = result.path("receipt");
        return paymentTransaction().execute(status -> {
            User user = lockUser(externalId);
            boolean success = false;
            if (code == 0 && applicationId.equals(verified.path("bundle_id").asText())) {
                for (JsonNode item : verified.path("in_app")) {
                    success |= applyIos(user, item);
                }
            }
            PurchaseVerifyResponseIosDTO response = new PurchaseVerifyResponseIosDTO();
            response.setSuccess(success);
            response.setUpdatedCandy(user.getCandy());
            response.setStatus((long) code);
            return response;
        });
    }

    boolean applyIos(User user, JsonNode item) {
        String id = item.path("transaction_id").asText("");
        String product = item.path("product_id").asText("");
        int amount = getCandyAmount(product);
        if (id.isBlank() || amount <= 0 || item.path("quantity").asInt(1) != 1) return false;
        if (!matchesAccount(user.getExternalUserId(), item.path("app_account_token").asText(""))) return false;
        boolean cancelled = item.hasNonNull("cancellation_date") || item.hasNonNull("cancellation_date_ms");
        // 한 영수증에 과거 거래도 포함되므로 거래별로 지급 및 회수 여부 확인
        var guard = orders.acquire("ios:" + id);
        if (cancelled) guard.cancel();
        cancelled = guard.isCancelled();
        PurchaseTransactionIos tx = transactionIosRepository.findByTransactionId(id).orElse(null);
        if (tx != null) {
            if (!user.getId().equals(tx.getUserId()) || !product.equals(tx.getProductId())) return false;
            if (cancelled) recoverIos(user, tx);
            return tx.getStatus() == 0 && tx.isConsumed();
        }
        if (cancelled) return false;
        tx = new PurchaseTransactionIos();
        tx.setUserId(user.getId());
        tx.setExternalUserId(user.getExternalUserId());
        tx.setProductId(product);
        tx.setTransactionId(id);
        tx.setOriginalTransactionId(item.path("original_transaction_id").asText(null));
        if (item.hasNonNull("purchase_date_ms")) {
            tx.setPurchaseDate(LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(
                    Long.parseLong(item.get("purchase_date_ms").asText())), ZoneId.of("Asia/Seoul")));
        }
        tx.setVerified(true);
        tx.setConsumed(true);
        transactionIosRepository.saveAndFlush(tx);
        changeBalance(user, tx.getId(), amount, "purchase");
        return true;
    }

    private JsonNode callIosReceiptValidationApi(String url, String receipt) {
        try {
            // 요청 Body 구성
            ObjectMapper objectMapper = new ObjectMapper();
            ObjectNode requestJson = objectMapper.createObjectNode();
            requestJson.put("receipt-data", receipt);
            requestJson.put("password", iosSharedSecret);

            // (옵션) 구 버전 트랜잭션 제외
            // requestJson.put("exclude-old-transactions", true);

            // RequestEntity 생성
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            HttpEntity<String> entity = new HttpEntity<>(requestJson.toString(), headers);

            // RestTemplate 이용
            RestTemplate restTemplate = new RestTemplate();
            ResponseEntity<String> responseEntity = restTemplate.postForEntity(url, entity, String.class);

            if (responseEntity.getStatusCode() == HttpStatus.OK) {
                String body = responseEntity.getBody();

                if (body != null) {
                    return objectMapper.readTree(body);
                }
            }
            return null;

        } catch (Exception e) {
            throw new IllegalStateException("애플 영수증 검증 요청 실패", e);
        }
    }

    // 외부 알림은 서명 또는 스토어 API로 검증한 뒤 호출한다.
    public void cancelIos(String id) {
        paymentTransaction().executeWithoutResult(status -> orders.acquire("ios:" + id).cancel());
        transactionIosRepository.findByTransactionId(id).ifPresent(tx ->
            paymentTransaction().executeWithoutResult(status -> {
                User owner = lockUser(tx.getExternalUserId());
                PurchaseTransactionIos current = transactionIosRepository.findByTransactionId(id).orElseThrow();
                recoverIos(owner, current);
            }));
    }

    private void recoverIos(User owner, PurchaseTransactionIos tx) {
        if (!owner.getId().equals(tx.getUserId()) || !tx.isVerified() || !tx.isConsumed()) return;
        tx.setStatus(1);
        int amount = getCandyAmount(tx.getProductId());
        if (amount > 0 && owner.getCandy() >= amount) {
            changeBalance(owner, tx.getId(), -amount, "refund");
            tx.setConsumed(false);
        }
    }

    public void cancelAndroid(String order, String token) {
        paymentTransaction().executeWithoutResult(status -> orders.acquire("android:" + order).cancel());
        var tx = transactionAndroidRepository.findByOrderId(order);
        if (tx == null || !token.equals(tx.getPurchaseToken())) return;
        var request = new PurchaseVerifyRequestAndroidDTO();
        request.setExternalUserId(tx.getExternalUserId());
        request.setProductId(tx.getProductId());
        request.setPurchaseToken(token);
        applyAndroid(request, new ObjectMapper().createObjectNode().put("orderId", order).put("purchaseState", 1));
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelayString = "${store.retry-ms:3600000}")
    public void retryRefunds() {
        for (var tx : transactionIosRepository.findPendingRefunds()) {
            cancelIos(tx.getTransactionId());
        }
        for (var tx : transactionAndroidRepository.findPendingRefunds()) {
            cancelAndroid(tx.getOrderId(), tx.getPurchaseToken());
        }
    }

    private int getCandyAmount(String productId) {
        switch (productId) {
            case "com.grsst.myhottalk.candy_30": return 30;
            case "com.grsst.myhottalk.candy_100": return 100;
            case "com.grsst.myhottalk.candy_300": return 300;
            case "com.grsst.myhottalk.candy_500": return 500;
            case "com.grsst.myhottalk.candy_1000": return 1000;
            case "com.grsst.myhottalk.candy_3000": return 3000;
            default: return 0;
        }
    }

}

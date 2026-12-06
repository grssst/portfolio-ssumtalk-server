package com.hottalk.hottalkserver.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.hottalk.hottalkserver.util.GooglePlayAuthService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import java.time.Duration;

@Service
@ConditionalOnProperty(name="store.google.refunds", havingValue="true")
public class GoogleRefundSync {
    private final CandyService candy;
    private final GooglePlayAuthService auth;
    private final WebClient client;

    public GoogleRefundSync(CandyService candy, GooglePlayAuthService auth,
            @Value("${store.application-id:com.grsst.MyHotTalk}") String app) {
        this.candy = candy;
        this.auth = auth;
        client = WebClient.create("https://androidpublisher.googleapis.com/androidpublisher/v3/applications/"
                + app + "/purchases/voidedpurchases");
    }

    // 기본 조회 기간을 겹쳐 읽어 일시적인 실패를 다음 실행에서 복구한다.
    @Scheduled(fixedDelayString="${store.google.interval-ms:3600000}")
    public void sync() {
        String access = auth.getAccessToken();
        String page = "";
        do {
            String path = page.isEmpty() ? "" : "?token={page}";
            JsonNode result = client.get().uri(path, page).headers(h -> h.setBearerAuth(access))
                    .retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(15));
            if (result == null) throw new IllegalStateException("구글 환불 조회 응답 없음");
            for (JsonNode item : result.path("voidedPurchases")) {
                String id = item.path("orderId").asText("");
                String token = item.path("purchaseToken").asText("");
                if (!id.isBlank() && !token.isBlank()) candy.cancelAndroid(id, token);
            }
            page = result.path("tokenPagination").path("nextPageToken").asText("");
        } while (!page.isEmpty());
    }
}

package com.hottalk.hottalkserver.repository;

import com.hottalk.hottalkserver.model.StoreOrder;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface StoreOrderRepository extends JpaRepository<StoreOrder, String> {
    // 지급 전에 환불이 도착하거나 서로 다른 계정이 동시에 요청해도 같은 주문 행에서 순서를 정한다.
    @Modifying
    @Query(value = "INSERT INTO store_order(order_key,cancelled) VALUES (:key,false) " +
            "ON DUPLICATE KEY UPDATE order_key=order_key", nativeQuery = true)
    void lockOrder(@Param("key") String key);

    default StoreOrder acquire(String key) {
        lockOrder(key);
        return findById(key).orElseThrow();
    }
}

package com.hottalk.hottalkserver.repository;

import com.hottalk.hottalkserver.model.PurchaseTransactionAndroid;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

public interface PurchaseTransactionAndroidRepository extends JpaRepository<PurchaseTransactionAndroid, Long>{

    boolean existsByOrderId(String orderId);

    PurchaseTransactionAndroid findByOrderId(String orderId);

    @org.springframework.data.jpa.repository.Query(value = """
            SELECT t.* FROM purchase_transactions_android t
            JOIN store_order o ON o.order_key = CONCAT('android:', t.order_id)
            WHERE o.cancelled = true AND t.consumed = true AND t.verified = true
            """, nativeQuery = true)
    java.util.List<PurchaseTransactionAndroid> findPendingRefunds();
}

package com.hottalk.hottalkserver.repository;

import com.hottalk.hottalkserver.model.PurchaseTransactionAndroid;
import com.hottalk.hottalkserver.model.PurchaseTransactionIos;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PurchaseTransactionIosRepository extends JpaRepository<PurchaseTransactionIos, Long>{
    java.util.Optional<PurchaseTransactionIos> findByTransactionId(String transactionId);

    @org.springframework.data.jpa.repository.Query(value = """
            SELECT t.* FROM purchase_transactions_ios t
            JOIN store_order o ON o.order_key = CONCAT('ios:', t.transaction_id)
            WHERE o.cancelled = true AND t.consumed = true AND t.verified = true
            """, nativeQuery = true)
    java.util.List<PurchaseTransactionIos> findPendingRefunds();
}

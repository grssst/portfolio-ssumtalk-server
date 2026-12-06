-- 기존에는 영수증의 첫 거래만 저장했기 때문에 캔디 지급 내역과 대조 필요
-- 같은 거래 ID로 여러 건이 저장된 경우 확인
SELECT transaction_id, COUNT(*) AS occurrences
FROM purchase_transactions_ios
GROUP BY transaction_id
HAVING COUNT(*) > 1;

-- 중복 내역 정리 후 같은 거래 ID가 다시 저장되지 않도록 제약조건 추가
ALTER TABLE purchase_transactions_ios
    ADD CONSTRAINT uk_ios_transaction_id UNIQUE (transaction_id);

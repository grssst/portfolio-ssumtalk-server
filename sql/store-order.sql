-- 스토어 구분값과 거래 번호를 묶어 취소가 먼저 도착한 주문도 기록
CREATE TABLE IF NOT EXISTS store_order (
    order_key VARCHAR(270) PRIMARY KEY,
    cancelled BOOLEAN NOT NULL DEFAULT FALSE
) ENGINE=InnoDB;

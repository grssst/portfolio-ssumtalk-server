package com.hottalk.hottalkserver.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.sql.*;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertEquals;

@EnabledIfEnvironmentVariable(named="SSUM_MYSQL_TEST", matches="true")
class PaymentIsolationTest {
    private Connection connect() throws SQLException {
        return DriverManager.getConnection("jdbc:mysql://127.0.0.1:3307/ssumtalk_test?allowPublicKeyRetrieval=true&useSSL=false",
                "ssumtest", "localTestOnly");
    }

    private int count(Statement query, String sql) throws SQLException {
        int count = 0;
        try (ResultSet rows = query.executeQuery(sql)) {
            while (rows.next()) count++;
        }
        return count;
    }

    @Test
    void comparesSnapshotAndLockingReads() throws SQLException {
        String table = "payment_probe_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection first = connect(); Connection second = connect();
             Statement writer = first.createStatement(); Statement reader = second.createStatement()) {
            writer.execute("CREATE TABLE " + table + " (id INT PRIMARY KEY) ENGINE=InnoDB");
            try {
                writer.execute("INSERT INTO " + table + " VALUES (0)");
                second.setAutoCommit(false);
                for (int isolation : new int[]{Connection.TRANSACTION_REPEATABLE_READ, Connection.TRANSACTION_READ_COMMITTED}) {
                    second.setTransactionIsolation(isolation);
                    String order = "SELECT id FROM " + table + " WHERE id=" + isolation;
                    assertEquals(0, count(reader, order));
                    writer.execute("INSERT INTO " + table + " VALUES (" + isolation + ")");
                    // 회원 행을 잠가도 이전 일반 조회가 만든 스냅샷은 그대로인지 확인
                    count(reader, "SELECT id FROM " + table + " WHERE id=0 FOR UPDATE");
                    assertEquals(isolation == Connection.TRANSACTION_REPEATABLE_READ ? 0 : 1, count(reader, order));
                    assertEquals(1, count(reader, order + " FOR UPDATE"));
                    second.commit();
                }
            } finally {
                second.rollback();
                writer.execute("DROP TABLE " + table);
            }
        }
    }
}

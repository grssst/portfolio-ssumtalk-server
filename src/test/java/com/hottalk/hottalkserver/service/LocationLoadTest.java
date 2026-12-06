package com.hottalk.hottalkserver.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "SSUM_MYSQL_TEST", matches = "true")
class LocationLoadTest {
    private Connection connect() throws SQLException {
        return DriverManager.getConnection("jdbc:mysql://127.0.0.1:3307/ssumtalk_test?allowPublicKeyRetrieval=true&useSSL=false",
                "ssumtest", "localTestOnly");
    }

    @Test
    void concurrentSearchReturnsSameRankedUsers() throws Exception {
        String table = "sample_" + UUID.randomUUID().toString().replace("-", "");
        String sql = Files.readString(Path.of("sql/location-benchmark.sql")).replace("location_sample", table);
        String[] statements = sql.split(";");
        String query = statements[2].substring(statements[2].indexOf("SELECT id"));
        try (Connection db = connect(); Statement setup = db.createStatement()) {
            setup.execute(statements[0]);
            try {
                setup.execute(statements[1]);
                List<Integer> expected = search(setup, query);
                assertEquals(100, expected.size());
                measure("scan", query, expected);
                setup.execute("ALTER TABLE " + table + " ADD SPATIAL INDEX idx_location(location)");
                measure("index", query, expected);
            } finally {
                setup.execute("DROP TABLE " + table);
            }
        }
    }

    private List<Integer> search(Statement statement, String query) throws SQLException {
        List<Integer> ids = new ArrayList<>();
        try (ResultSet rows = statement.executeQuery(query)) {
            while (rows.next()) ids.add(rows.getInt(1));
        }
        return ids;
    }

    private void measure(String label, String query, List<Integer> expected) throws Exception {
        List<Long> times = Collections.synchronizedList(new ArrayList<>());
        var ready = new CyclicBarrier(10);
        try (var pool = Executors.newFixedThreadPool(10)) {
            List<Future<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                tasks.add(pool.submit(() -> {
                    try (Connection db = connect(); Statement statement = db.createStatement()) {
                        ready.await(30, TimeUnit.SECONDS);
                        for (int repeat = 0; repeat < 10; repeat++) {
                            long start = System.nanoTime();
                            var actual = search(statement, query);
                            times.add(System.nanoTime() - start);
                            assertEquals(expected, actual);
                        }
                    }
                    return null;
                }));
            }
            for (var task : tasks) task.get(120, TimeUnit.SECONDS);
        }
        Collections.sort(times);
        assertEquals(100, times.size());
        System.out.printf(Locale.ROOT, "%s p50=%.2f ms p95=%.2f ms%n", label,
                times.get(49) / 1e6, times.get(94) / 1e6);
    }
}

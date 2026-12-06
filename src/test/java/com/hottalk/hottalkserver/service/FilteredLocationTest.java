package com.hottalk.hottalkserver.service;

import com.hottalk.hottalkserver.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="SSUM_MYSQL_TEST", matches="true")
class FilteredLocationTest {
    @Test
    void compareDenseAndSparseAreasWithFilters() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String users = "geo_" + suffix;
        String blocks = "blocks_" + suffix;
        try (var source = new SingleConnectionDataSource(
                "jdbc:mysql://127.0.0.1:3307/ssumtalk_test?allowPublicKeyRetrieval=true&useSSL=false",
                "ssumtest", "localTestOnly", true)) {
            var db = new NamedParameterJdbcTemplate(source);
            var sql = db.getJdbcTemplate();
            sql.execute("CREATE TABLE " + users + "(id BIGINT PRIMARY KEY, external_user_id VARCHAR(64), age INT, gender VARCHAR(8), location POINT NOT NULL SRID 4326)");
            try {
                sql.execute("CREATE TABLE " + blocks + "(blocker_external_user_id VARCHAR(64), blocked_external_user_id VARCHAR(64), PRIMARY KEY(blocker_external_user_id,blocked_external_user_id))");
                // 8만 명은 좁은 구역에, 나머지는 넓은 구역에 분포시킨다.
                sql.execute("INSERT INTO " + users + " " + """
                     WITH RECURSIVE n AS (SELECT 0 i UNION ALL SELECT i+1 FROM n WHERE i<999)
                     SELECT id,id,18+MOD(id,45),IF(MOD(id,2)=0,'F','M'),
                       ST_GeomFromText(CONCAT('POINT(',
                         IF(id<80000,37.48+MOD(id,400)/10000,36+MOD(id,200)/200),' ',
                         IF(id<80000,126.98+FLOOR(id/400)/5000,127+FLOOR((id-80000)/200)/100),')'),4326)
                     FROM (SELECT a.i*100+b.i id FROM n a JOIN n b ON b.i<100) sample
                     """);
                sql.execute("INSERT INTO " + blocks + " SELECT 'me',external_user_id FROM " + users + " WHERE MOD(id,101)=0");
                sql.execute("INSERT INTO " + blocks + " SELECT external_user_id,'me' FROM " + users + " WHERE MOD(id,103)=0");
                String statement = query("findUsersWithinBoundingBoxAndGender")
                        .replace("FROM users u", "FROM " + users + " u").replace("reverse_copy", blocks).replace("blocked_users", blocks);
                String original = statement.substring(0, statement.indexOf("AND NOT EXISTS"))
                        + "AND NOT EXISTS (SELECT 1 FROM " + blocks + " bu WHERE "
                        + "(bu.blocker_external_user_id=:externalUserId AND bu.blocked_external_user_id=u.external_user_id) "
                        + "OR (bu.blocked_external_user_id=:externalUserId AND bu.blocker_external_user_id=u.external_user_id)) "
                        + statement.substring(statement.indexOf("AND u.gender"));
                var regions = Map.of("dense","37.5 127","sparse","36.5 127.5");
                Map<String,List<Long>> baseline = new HashMap<>();
                for (String variant : List.of("original","spatial","split")) {
                    String candidate = variant.equals("split") ? statement : original;
                    if (variant.equals("spatial")) sql.execute("ALTER TABLE " + users + " ADD SPATIAL INDEX idx_location(location)");
                    for (var region : regions.entrySet()) {
                        double lat = Double.parseDouble(region.getValue().split(" ")[0]);
                        double lon = Double.parseDouble(region.getValue().split(" ")[1]);
                        for (double width : new double[]{0.005,0.1}) {
                            String key = region.getKey() + "/" + width;
                            String box = String.format(Locale.ROOT,"POLYGON((%f %f,%f %f,%f %f,%f %f,%f %f))",
                                    lat-width,lon-width,lat+width,lon-width,lat+width,lon+width,
                                    lat-width,lon+width,lat-width,lon-width);
                            var params = Map.of("boundingBox",box,"gender","F","ageRange1",20,"ageRange2",35,"externalUserId","me");
                            var times = new ArrayList<Long>();
                            for (int i=0;i<6;i++) {
                                long start = System.nanoTime();
                                var ids = db.query(candidate.replace("37.5 127",region.getValue()),params,(row,j)->row.getLong("id"));
                                if (i>0) times.add(System.nanoTime()-start);
                                baseline.putIfAbsent(key,ids);
                                assertEquals(baseline.get(key),ids);
                            }
                            Collections.sort(times);
                            System.out.printf(Locale.ROOT,"area=%s variant=%s rows=%d median=%.2f ms%n",
                                    key,variant,baseline.get(key).size(),times.get(2)/1e6);
                        }
                    }
                }
            } finally {
                sql.execute("DROP TABLE IF EXISTS " + blocks);
                sql.execute("DROP TABLE " + users);
            }
        }
    }

    // 연결 전용 임시 테이블에 실제 저장소 쿼리를 실행해 기존 회원 데이터와 분리
    private String query(String method) {
        return Arrays.stream(UserRepository.class.getMethods())
                .filter(m -> m.getName().equals(method)).findFirst().orElseThrow()
                .getAnnotation(Query.class).value()
                .replace("blocked_users reverse_block", "reverse_copy reverse_block")
                .replace(":myLocation", "ST_GeomFromText('POINT(37.5 127)',4326)");
    }

    @Test
    void filtersAndPagesAcrossEqualDistances() {
        try (var source = new SingleConnectionDataSource(
                "jdbc:mysql://127.0.0.1:3307/ssumtalk_test?allowPublicKeyRetrieval=true&useSSL=false",
                "ssumtest", "localTestOnly", true)) {
            var db = new NamedParameterJdbcTemplate(source);
            var sql = db.getJdbcTemplate();
            sql.execute("CREATE TEMPORARY TABLE users(id BIGINT PRIMARY KEY, external_user_id VARCHAR(64), age INT, gender VARCHAR(8), location POINT NOT NULL SRID 4326)");
            sql.execute("CREATE TEMPORARY TABLE blocked_users(blocker_external_user_id VARCHAR(64), blocked_external_user_id VARCHAR(64))");
            sql.execute("INSERT INTO blocked_users VALUES ('me','1'),('2','me')");
            sql.execute("""
                INSERT INTO users
                WITH RECURSIVE n AS (SELECT 1 i UNION ALL SELECT i+1 FROM n WHERE i<400)
                SELECT i,i,IF(i=3,60,27),IF(i=4,'M','F'),
                    ST_GeomFromText(IF(i<=204,'POINT(37.501 127)','POINT(37.8 127)'),4326) FROM n
                """);
            sql.execute("CREATE TEMPORARY TABLE reverse_copy AS SELECT * FROM blocked_users");
            String first = query("findUsersWithinBoundingBoxAndGender");
            String next = query("findUsersWithinBoundingBoxAndGenderAndMinDistance")
                    .replace("FROM users cursor_user", "FROM cursor_copy cursor_user");
            // MySQL은 한 쿼리에서 같은 임시 테이블을 두 번 열 수 없음
            sql.execute("CREATE TEMPORARY TABLE cursor_copy AS SELECT id,location FROM users");
            Map<String,Object> params = new HashMap<>();
            params.put("ageRange1",20);
            params.put("ageRange2",35);
            params.put("gender","F");
            params.put("externalUserId","me");
            params.put("boundingBox","POLYGON((37.4 126.9,37.6 126.9,37.6 127.1,37.4 127.1,37.4 126.9))");
            params.put("lastDistance",0);
            var page = db.query(first,params,(row,i)->row.getLong("id"));
            assertEquals(100,page.size());
            assertEquals(5L,page.get(0));
            params.put("lastUserId",page.get(99));
            var second = db.query(next,params,(row,i)->row.getLong("id"));
            assertEquals(100,second.size());
            assertEquals(105L,second.get(0));
            assertEquals(204L,second.get(99));
            params.put("lastUserId",204L);
            assertTrue(db.queryForList(next,params).isEmpty());
            params.put("boundingBox","POLYGON((37 126,38 126,38 128,37 128,37 126))");
            assertEquals(205L,db.query(next,params,(row,i)->row.getLong("id")).get(0));
        }
    }
}

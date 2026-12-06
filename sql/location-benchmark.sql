-- 테스트 DB에서 실행. 같은 좌표와 검색 범위로 인덱스 적용 전후 비교
CREATE TABLE location_sample(id INT PRIMARY KEY, location POINT NOT NULL SRID 4326);
INSERT INTO location_sample
WITH RECURSIVE n AS (SELECT 0 i UNION ALL SELECT i+1 FROM n WHERE i<999)
SELECT a.i*100+b.i, ST_GeomFromText(CONCAT('POINT(',37+a.i/1000,' ',126.505+b.i/100,')'),4326)
FROM n a JOIN n b ON b.i<100;
CREATE TEMPORARY TABLE baseline AS SELECT id, ST_Distance_Sphere(ST_GeomFromText('POINT(37.5 127)',4326),location) AS distance
FROM location_sample
WHERE MBRContains(ST_GeomFromText('POLYGON((37.48 126.98,37.52 126.98,37.52 127.02,37.48 127.02,37.48 126.98))',4326),location)
ORDER BY distance,id LIMIT 100;
EXPLAIN ANALYZE SELECT id, ST_Distance_Sphere(ST_GeomFromText('POINT(37.5 127)',4326),location) AS distance
FROM location_sample
WHERE MBRContains(ST_GeomFromText('POLYGON((37.48 126.98,37.52 126.98,37.52 127.02,37.48 127.02,37.48 126.98))',4326),location)
ORDER BY distance,id LIMIT 100;
EXPLAIN ANALYZE SELECT id, ST_Distance_Sphere(ST_GeomFromText('POINT(37.5 127)',4326),location) AS distance
FROM location_sample
WHERE MBRContains(ST_GeomFromText('POLYGON((37.48 126.98,37.52 126.98,37.52 127.02,37.48 127.02,37.48 126.98))',4326),location)
ORDER BY distance,id LIMIT 100;
EXPLAIN ANALYZE SELECT id, ST_Distance_Sphere(ST_GeomFromText('POINT(37.5 127)',4326),location) AS distance
FROM location_sample
WHERE MBRContains(ST_GeomFromText('POLYGON((37.48 126.98,37.52 126.98,37.52 127.02,37.48 127.02,37.48 126.98))',4326),location)
ORDER BY distance,id LIMIT 100;
EXPLAIN ANALYZE SELECT id, ST_Distance_Sphere(ST_GeomFromText('POINT(37.5 127)',4326),location) AS distance
FROM location_sample
WHERE MBRContains(ST_GeomFromText('POLYGON((37.48 126.98,37.52 126.98,37.52 127.02,37.48 127.02,37.48 126.98))',4326),location)
ORDER BY distance,id LIMIT 100;
EXPLAIN ANALYZE SELECT id, ST_Distance_Sphere(ST_GeomFromText('POINT(37.5 127)',4326),location) AS distance
FROM location_sample
WHERE MBRContains(ST_GeomFromText('POLYGON((37.48 126.98,37.52 126.98,37.52 127.02,37.48 127.02,37.48 126.98))',4326),location)
ORDER BY distance,id LIMIT 100;
ALTER TABLE location_sample ADD SPATIAL INDEX idx_location(location);
ANALYZE TABLE location_sample;
EXPLAIN ANALYZE SELECT id, ST_Distance_Sphere(ST_GeomFromText('POINT(37.5 127)',4326),location) AS distance
FROM location_sample
WHERE MBRContains(ST_GeomFromText('POLYGON((37.48 126.98,37.52 126.98,37.52 127.02,37.48 127.02,37.48 126.98))',4326),location)
ORDER BY distance,id LIMIT 100;
EXPLAIN ANALYZE SELECT id, ST_Distance_Sphere(ST_GeomFromText('POINT(37.5 127)',4326),location) AS distance
FROM location_sample
WHERE MBRContains(ST_GeomFromText('POLYGON((37.48 126.98,37.52 126.98,37.52 127.02,37.48 127.02,37.48 126.98))',4326),location)
ORDER BY distance,id LIMIT 100;
EXPLAIN ANALYZE SELECT id, ST_Distance_Sphere(ST_GeomFromText('POINT(37.5 127)',4326),location) AS distance
FROM location_sample
WHERE MBRContains(ST_GeomFromText('POLYGON((37.48 126.98,37.52 126.98,37.52 127.02,37.48 127.02,37.48 126.98))',4326),location)
ORDER BY distance,id LIMIT 100;
EXPLAIN ANALYZE SELECT id, ST_Distance_Sphere(ST_GeomFromText('POINT(37.5 127)',4326),location) AS distance
FROM location_sample
WHERE MBRContains(ST_GeomFromText('POLYGON((37.48 126.98,37.52 126.98,37.52 127.02,37.48 127.02,37.48 126.98))',4326),location)
ORDER BY distance,id LIMIT 100;
EXPLAIN ANALYZE SELECT id, ST_Distance_Sphere(ST_GeomFromText('POINT(37.5 127)',4326),location) AS distance
FROM location_sample
WHERE MBRContains(ST_GeomFromText('POLYGON((37.48 126.98,37.52 126.98,37.52 127.02,37.48 127.02,37.48 126.98))',4326),location)
ORDER BY distance,id LIMIT 100;
CREATE TEMPORARY TABLE indexed_result AS SELECT id, ST_Distance_Sphere(ST_GeomFromText('POINT(37.5 127)',4326),location) AS distance
FROM location_sample
WHERE MBRContains(ST_GeomFromText('POLYGON((37.48 126.98,37.52 126.98,37.52 127.02,37.48 127.02,37.48 126.98))',4326),location)
ORDER BY distance,id LIMIT 100;
SELECT COUNT(*) AS matching_rows FROM baseline JOIN indexed_result USING(id,distance);
DROP TABLE location_sample;

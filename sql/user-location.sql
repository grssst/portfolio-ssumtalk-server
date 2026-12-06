-- users.location이 NOT NULL SRID 4326이고 동일한 공간 인덱스가 없는 경우 한 번 실행
ALTER TABLE users ADD SPATIAL INDEX idx_users_location(location);

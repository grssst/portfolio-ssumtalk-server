# 썸톡 서비스 종료 후 검증

운영 기간은 2024년 12월부터 2026년 3월까지다. 아래 실험은 종료 후 로컬에서 진행했다.

## 재현

JDK 21과 Docker를 사용한다. 아래 명령은 서버 저장소 루트에서 실행한다. 이미 같은 포트에 테스트 DB와 Redis가 실행 중이면 첫 명령을 생략한다.

```powershell
docker compose -f compose.portfolio.yml up -d --wait
.\gradlew.bat portfolioTest
```

테스트는 로컬 전용 MySQL 3307과 Redis 6381을 사용한다. 결과는 build/reports/tests/portfolioTest/index.html에서 확인한다. Windows에서 프로젝트 경로에 한글이 있으면 Gradle 사용자 폴더의 ssumtalk-build 하위에 결과가 생성된다. 결제 테스트는 실행마다 새 테스트 회원을 생성한다.

## 결제

- IosPurchaseMysqlTest에서 양쪽 스토어 지급, 취소, 잔액 부족, 주문 선점 경쟁과 롤백을 확인한다. 스토어 응답은 모의 데이터다.
- PaymentIsolationTest에서 일반 조회와 잠금 조회를 두 DB 연결로 비교한다.
- 기존 DB에는 sql/store-order.sql을 적용한다. iOS 유일성 제약을 적용하기 전에 기존 영수증과 지급 이력을 대조한다. 과거 버전은 여러 거래 중 첫 거래만 저장했다.
- Apple 서버 알림은 store.apple.notifications=true, store.apple.root에 신뢰할 인증서 경로, store.apple.id에 앱 숫자 ID를 지정하고 /api/purchase/apple/notifications를 등록한다. 운영 서명이 확인된 REFUND를 처리한다.
- Google 취소 목록 조회는 store.google.refunds=true와 API 권한이 있는 계정이 필요하다. 전체 취소된 단일 수량 상품을 대상으로 한다. 부분 환불과 취소 철회는 별도 처리 대상이다.
- 잔액 부족 시 다음 회수 작업까지 보류한다. 실제 스토어 연결과 과거 데이터 이관은 로컬 실험 범위 밖이다.

## 채팅

chat-redis 프로필을 켜면 서버 간 전달을 사용한다. ChatSocketTest는 포트가 다른 두 테스트 서버의 전달을 확인한다. ChatDeliveryTest는 자체 이벤트 중복과 발행 오류를 확인한다. 모바일 복구 테스트는 클라이언트 앱 루트에서 node --test scripts/chatRecovery.test.cjs로 실행한다.

## 위치 검색

기존 DB에는 동일한 인덱스가 있는지 확인한 뒤 sql/user-location.sql을 적용한다. FilteredLocationTest는 합성 좌표 10만 건에서 실제 검색 조건을 비교하고 동일 거리 페이지 경계를 검사한다. LocationLoadTest는 별도 격자 데이터에서 연결 10개로 공간 검색만 측정한다. 두 실험의 수치는 구분해 해석한다.

## 외부 설정

Google Play API는 Application Default Credentials를 사용한다. 로컬에서는 저장소 밖의 인증 파일을 GOOGLE_APPLICATION_CREDENTIALS로 지정한다. 이미지 CDN은 app.cdn-url에 마지막 슬래시 없이 설정한다. 앱과 같은 CDN 주소를 사용한다. 공개본의 인증 필터와 경로별 권한은 전체 서비스 실행 전에 별도 검증이 필요하다.

## 변경된 연동 규약

- 관리자 토큰 발급은 POST /api/admin/verify-otp 본문에 username, password, otpCode를 함께 보낸다. OTP는 앞자리 0을 보존하는 문자열이다. 관리자 앱은 공개 대상에서 제외했다.
- 새 사용자 토큰은 24시간, 관리자 토큰은 1시간 유효하다. 기존 장기 토큰은 이 변경만으로 폐기되지 않는다. 재배포 시 서명 키를 교체하고 다시 로그인한다.
- STOMP CONNECT의 Authorization 헤더에 Bearer 토큰을 보낸다. 기존 앱과 호환되지 않으므로 서버와 앱을 함께 갱신한다. 토큰이 만료되면 다시 로그인해야 한다.
- 계정 식별자가 없는 영수증은 자동 지급하지 않는다. 과거 거래의 소유권과 지급 이력은 별도 대조가 필요하다.
- GitHub Actions에서 push와 pull request마다 전용 MySQL·Redis를 띄워 portfolioTest를 실행하도록 구성했다. 실제 운영 DB나 클라우드 계정은 사용하지 않는다.

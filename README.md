# 썸톡 | Spring Boot 백엔드

주변 사람을 찾고 대화하거나 모임을 만드는 모바일 서비스입니다. 기획, React Native 앱, 서버, AWS 인프라, 스토어 출시와 운영을 혼자 맡았습니다.

| 운영 기간 | 등록 회원 | App Store 누적 다운로드 |
|---|---:|---:|
| 2024.12 – 2026.03 · 종료 | 2,000명 이상 | 약 9,100회 |

[모바일 앱 저장소](https://github.com/grssst/portfolio-ssumtalk-client) · [테스트 재현 및 설정](PORTFOLIO.md) · [테스트 코드](src/test/java/com/hottalk/hottalkserver/service)

## 운영 당시 구조

평소 활동하는 회원은 약 50명이었습니다. 단일 서버에서 채팅을 전달했고, 회원과 결제는 MySQL에, 방별 대화 내역은 DynamoDB에 저장했습니다. 신고가 접수되면 이후 회원이 탈퇴해도 당시 상황을 검토할 수 있도록 신고 시점의 정보를 기록했습니다.

```mermaid
flowchart LR
  App[React Native] -->|HTTP · WebSocket| API[Spring Boot]
  API --> DB[(RDS MySQL)]
  API --> Chat[(DynamoDB)]
  API --> SQS --> Lambda --> Push[푸시 알림]
  API --> S3 --> CloudFront
```

## 서비스 종료 후 검증한 세 가지 문제

아래 수치는 로컬 실험 결과입니다. 스토어 응답은 모의 데이터로 대체했고, MySQL 8.4와 Redis 7은 Docker에서 실행했습니다.

### 1. 회원 행을 잠갔는데 왜 중복 키 오류가 발생했을까?

기존 iOS 코드는 영수증의 첫 거래 ID만 기록하면서 모든 거래에 캔디를 지급했습니다. 거래별로 기록하고 회원 행을 잠근 뒤에도 일부 동시 요청이 이미 저장된 거래를 다시 삽입하려 했습니다.

두 연결에서 조회 순서를 고정해 보니 MySQL의 REPEATABLE READ에서 회원 행을 잠가도 앞선 일반 조회의 스냅샷이 유지됐습니다. 주문을 잠금 조회하는 방법도 확인했습니다. 결제 구간의 일반 조회가 직전 커밋을 읽도록 READ COMMITTED를 선택했습니다.

- 외부 검증 후 회원 행을 잠가 잔액 변경을 순서대로 처리합니다. 스토어와 주문 번호로 같은 주문의 계정 간 경합도 제어합니다.
- 취소가 먼저 도착하면 이후 지급을 차단합니다. 이미 지급한 재화는 한 번 회수하고 부족하면 보류 후 재시도합니다.
- Apple 서명 알림과 Google 취소 목록 조회는 별도 설정으로 활성화합니다. 실제 스토어 연동과 과거 영수증의 소유자 확인에는 추가 검증이 필요합니다.

| 테스트 조건 | 결과 |
|---|---|
| 동일 iOS 거래 100회, 스레드 10개 | 30개 한 번 지급 |
| 서로 다른 Android 주문 100건 | 총 3,000개 적립 |
| 중복 취소, 취소 선도착, 잔액 부족 | 중복 회수와 뒤늦은 지급 차단, 잔액 확보 후 회수 |
| 지급 중 오류 | 주문 저장 롤백 후 재시도 성공 |

[결제 처리](src/main/java/com/hottalk/hottalkserver/service/CandyService.java) · [격리 수준 비교](src/test/java/com/hottalk/hottalkserver/service/PaymentIsolationTest.java) · [지급·환불 테스트](src/test/java/com/hottalk/hottalkserver/service/IosPurchaseMysqlTest.java)

**결제와 차감이 동시에 들어오면 어떻게 될까?**

결제만 잠그면 게시글 보상이나 관리자 차감이 먼저 읽은 잔액을 다시 저장할 수 있습니다. [CandyLedger](src/main/java/com/hottalk/hottalkserver/service/CandyLedger.java)에서 회원 행을 잠그고 잔액과 거래 이력을 한 트랜잭션에 기록하도록 모았습니다. MySQL에서 잔액 50개에 충전 30개와 차감 10개를 동시에 요청해 최종 70개를 확인했습니다. 구매자 식별자가 없거나 일치하지 않으면 자동 지급을 거부합니다. 기존 거래의 환불은 저장된 주문과 구매 토큰을 대조합니다.

### 2. 다른 서버의 채팅방 구독자에게 어떻게 전달할까?

내장 STOMP 브로커는 서버마다 구독 목록이 다릅니다. 대화 원본은 DynamoDB에 남으므로 서버 간 실시간 전달에는 Redis Pub/Sub을 추가했습니다.

```mermaid
flowchart LR
  A[발신 서버] -->|저장| D[(DynamoDB)]
  A -->|발행| R[Redis Pub/Sub]
  R --> B[수신 서버]
  B -->|WebSocket| C[수신 앱]
  C -->|재접속 · 주기적 대조| H[대화 조회 API]
  H --> D
```

발신 서버는 자기 이벤트를 건너뛰고 수신 서버는 저장과 푸시 요청을 반복하지 않습니다. 포트가 다른 Spring 테스트 서버 두 대에서 메시지 100개의 수신 ID를 확인했습니다. 발행 실패 시 로컬 전달도 검사했습니다.

구독 중 누락은 앱이 저장 내역을 다시 읽어 보완합니다. 이 방식에는 주기적인 읽기 비용이 듭니다. 소켓 전달과 앱 병합은 각각 검증했고 실제 기기 푸시는 별도 확인이 필요합니다.

[서버 간 전달](src/main/java/com/hottalk/hottalkserver/service/ChatDelivery.java) · [WebSocket 테스트](src/test/java/com/hottalk/hottalkserver/service/ChatSocketTest.java)

**구독한 뒤 방에서 나가면 어떻게 될까?**

[ChatAccess](src/main/java/com/hottalk/hottalkserver/service/ChatAccess.java)에서 개인방 참여 기록과 모임 회원 여부를 확인합니다. [ChatFrames](src/main/java/com/hottalk/hottalkserver/util/ChatFrames.java)는 연결 토큰으로 발신자를 식별하고 구독 및 전달 권한을 검사합니다. 참여 기록을 제거한 뒤 같은 세션에 메시지가 전달되지 않는지 검사했습니다. 수신자마다 DB를 조회하므로 대규모 방에서는 조회 비용을 측정해야 합니다. 기존 100건 전달 실험은 브로커 전파만 분리한 테스트입니다.

### 3. 공간 인덱스를 추가해도 밀집 지역 검색이 느렸던 이유

운영 당시에는 30km 기준의 사각형에서 후보를 찾고 구면 거리순으로 정렬했습니다. 결과가 100명 미만이면 80km씩 넓혀 최대 510km 기준까지 조회했습니다.

종료 후 합성 회원 10만 명을 밀집·저밀도 구역에 배치했습니다. 넓은 밀집 구역에서는 공간 인덱스만 추가해도 후보가 많았습니다. 양방향 차단을 하나의 OR로 검사하던 부분을 두 개의 NOT EXISTS로 분리해 차단자와 대상의 복합 키를 각각 동등 비교했습니다.

| 검색 조건 | 기존 | 공간 인덱스 추가 | 차단 조건도 분리 |
|---|---:|---:|---:|
| 밀집 · 좁게 | 242.14 ms | 94.66 ms | 15.55 ms |
| 밀집 · 넓게 | 1,492.48 ms | 1,462.35 ms | 191.24 ms |
| 저밀도 · 좁게 | 160.31 ms | 1.26 ms | 1.08 ms |
| 저밀도 · 넓게 | 169.80 ms | 16.61 ms | 4.41 ms |

연령·성별·양방향 차단을 적용했습니다. 위·경도 범위는 각각 ±0.005°와 ±0.1°입니다. 첫 실행을 제외한 5회 중앙값이며 세 방식의 반환 ID와 순서를 대조했습니다. 같은 거리의 회원이 페이지 경계에서 빠지지 않도록 마지막 회원 ID도 사용합니다.

[검색 쿼리](src/main/java/com/hottalk/hottalkserver/repository/UserRepository.java) · [조건별 비교](src/test/java/com/hottalk/hottalkserver/service/FilteredLocationTest.java) · [인덱스 SQL](sql/user-location.sql)

## 인증과 테스트 범위

관리자 API는 관리자 역할을 요구합니다. 토큰 발급에는 비밀번호와 OTP가 함께 필요합니다. Apple 로그인은 공개 키 서명, 발급자, 앱 식별자, 만료와 사용자 일치를 확인합니다. [권한 테스트](src/test/java/com/hottalk/hottalkserver/service/AccessPolicyTest.java)는 모의 요청과 테스트 키를 사용합니다. 실기기, 실제 결제 및 외부 인증 제공자까지 연결한 검증은 남아 있습니다.

## 로컬 검증

로컬에서 서버 22건과 앱 4건이 통과했습니다. 서버 테스트에는 충전·차감 경합, 환불과 차감 경합, 중복 회수 방지, 관리자 접근 거부, 구독 후 참여 권한 상실을 포함했습니다. [자동 검증 설정](.github/workflows/regression.yml)은 서버 테스트를 실행합니다.

JDK 21과 Docker Compose를 준비합니다. 기존에 같은 포트에서 테스트 컨테이너가 실행 중이면 첫 명령을 생략합니다.

```powershell
docker compose -f compose.portfolio.yml up -d --wait
.\gradlew.bat portfolioTest
```

macOS와 Linux에서는 `bash gradlew portfolioTest`를 실행합니다. 테스트는 전용 로컬 DB에 데이터를 생성합니다. 운영용 설정, 인증 파일, 실제 회원 데이터는 공개본에서 제외했습니다. 전체 앱 실행에는 별도 인프라와 인증 설정이 필요합니다.

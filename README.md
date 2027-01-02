# Kassa

결제 연동을 중심에 둔 쇼핑몰
승인이 늦게 끝나도, 웹훅이 안 와도, 취소가 실패해도 주문·재고·결제가 어긋나지 않게

[![backend](https://github.com/musqat/kassa/actions/workflows/backend.yml/badge.svg)](https://github.com/musqat/kassa/actions/workflows/backend.yml)
[![frontend](https://github.com/musqat/kassa/actions/workflows/frontend.yml/badge.svg)](https://github.com/musqat/kassa/actions/workflows/frontend.yml)
[![e2e](https://github.com/musqat/kassa/actions/workflows/e2e.yml/badge.svg)](https://github.com/musqat/kassa/actions/workflows/e2e.yml)

<br>

상품 조회부터 장바구니, 주문과 재고 선점, 토스페이먼츠 결제창 승인과 취소까지 돈다.

배포: https://kassa-phi.vercel.app · 결제는 토스 테스트 모드라 실제로 청구되지 않는다

> 백엔드는 요청이 없으면 멈추고 다음 요청에 다시 켜진다. 첫 화면이 늦거나 실패 화면이 뜨면 잠시 뒤 다시 시도한다.

<br>

## 화면

<details>
<summary><b>회원 — 상품을 담아 주문하고 결제한다</b></summary>

<br>

<img src=".github/screenshots/shop.gif" width="720" alt="상품 목록, 상세, 장바구니, 주문서, 결제, 주문 상세">

</details>

<details>
<summary><b>관리자 — 상품을 등록·판매 종료하고 주문을 배송 처리한다</b></summary>

<br>

<img src=".github/screenshots/admin.gif" width="720" alt="관리자 상품 목록, 상품 등록, 판매 종료, 주문 펼치기, 배송 처리">

</details>

<br>

## 결제가 어긋나지 않게

돈이 오가는 구간은 실패하는 방식이 여러 가지다. 대행사가 거절할 수도 있고, 응답이 아예 안 올 수도 있고,
승인은 됐는데 이쪽 저장이 실패할 수도 있다. 각각 해야 할 일이 다르다.

**승인은 사가로 묶는다.** 대행사 승인과 주문 확정을 한 단계씩 실행하고 `saga_instance`·`saga_step` 에 기록한다.
단계마다 새 트랜잭션으로 커밋해서 중간에 죽어도 어디까지 갔는지 남는다. 단계가 실패하면 그 단계와 앞단계를 역순으로 되돌린다.
되돌리는 도중에 죽으면 복구 스케줄러가 남은 보상을 잇는다.
대행사가 승인한 금액이 주문 금액과 다르면 그 승인도 취소한다.

**멱등키는 대행사를 부르기 전에 저장한다.** 재시도는 같은 키를 보낸다. 대행사가 같은 요청으로 보고 먼저 준 결과를 다시 준다.

**결과가 닿는 길이 넷이다.** 뒤로 갈수록 느리고 확실하다.

| 경로 | 언제 |
|---|---|
| 승인 응답 | 즉시 |
| 웹훅 | 몇 초~몇 분. 본문을 믿지 않고 조회로 다시 확인한다 |
| 결과 확인 스케줄러 | 3분 넘게 결과를 모르는 결제를 대행사에 묻는다. 닫힌 주문에 승인된 결제가 남아 있으면 취소하고, 끝나지 않은 결제 취소는 다시 걸어 마무리한다 |
| 기록 대조 배치 | 다음 날 새벽 4시 30분 뒤. 서버가 멈춰 있었으면 깨어난 뒤. 어긋난 건을 목록으로 남긴다 |

**응답이 없으면 되돌리지 않는다.** 승인 여부를 모르는데 취소를 부르면 멀쩡한 결제가 날아간다. 대행사가 처리 중이라고 답하거나 서버 오류를 줄 때도 같다.
사가를 `RUNNING` 으로 두고, 확인 스케줄러가 결과를 정한 뒤 복구 스케줄러가 이어받는다.
복구와 웹훅은 결제창 토큰이 없어서 승인을 다시 걸지 않고 대행사에 결과를 묻는다. 대행사에 승인이 없으면 주문을 닫는다. 끝내 못 정한 주문은 관리자가 확인 필요 목록에서 닫는다.

**같은 주문의 사가는 한 번에 하나만 돈다.** 사가 행의 실행 임대를 잡은 요청만 단계를 실행하고, 단계에 들어갈 때마다 임대를 확인한다. 겹친 요청은 `202` 로 지금 주문 상태를 받는다.

**한 주문에 승인된 결제는 하나다.** `UNIQUE (order_id) WHERE status = 'PAID'` 로 DB 가 막는다.

**재고는 두 칸으로 나눈다.** 주문할 때 `reserved_stock` 에 선점하고, 결제가 확정되면 `stock` 에서 뺀다.
결제 전에 접은 주문은 선점만 풀고, 결제된 주문을 취소하면 `stock` 을 되돌린다. 재고와 주문 상태를 바꾸는 쪽은 관리자 수정까지 모두 행을 잠그고 읽는다.

<br>

## 구조

<details>
<summary><b>디렉터리</b></summary>

<br>

```
kassa/
├── backend/    Kotlin · Spring Boot 4 · JPA · Flyway
│   └── src/main/kotlin/com/kassa/
│       ├── catalog/       상품
│       ├── user/          회원·인증
│       ├── cart/          장바구니
│       ├── order/         주문·재고
│       ├── payment/       결제
│       │   ├── gateway/     대행사 경계. 토스 구현체와 가짜 구현체
│       │   ├── inbox/       웹훅 수신과 처리
│       │   ├── reconcile/   기록 대조
│       │   └── service/     사전 등록, 결과 확인, 취소
│       ├── saga/          승인 사가와 복구
│       ├── admin/         관리자 상품·주문
│       ├── pricing/       배송비 정책
│       └── common/
│           ├── error/       에러 코드와 ProblemDetail 응답
│           ├── crypto/      개인정보 암호화
│           ├── migration/   저장된 평문을 암호문으로 바꾸는 마이그레이션
│           ├── security/    JWT
│           ├── trace/       요청 추적 아이디
│           ├── config/      CORS
│           └── web/         요청 본문 제한, 필터 예외 응답
├── frontend/   Next.js 16 · Tailwind 4
│   ├── src/
│   │   ├── app/           라우트
│   │   ├── components/    UI
│   │   └── lib/           API 클라이언트, 포맷
│   └── e2e/               브라우저 흐름 테스트
└── load/       k6 주문·결제 부하
```

</details>

**에러 응답** — RFC 9457 `ProblemDetail` 에 자체 코드 `code` 와 `requestId` 를 얹는다.

**요청 본문** — 64KB 까지 읽는다. 넘으면 `413 COMMON_003` 이다.

**개인정보** — 회원 이름, 전화번호, 배송지, 웹훅 본문은 AES-256-GCM 암호문으로 저장한다. 회원을 찾는 데 쓰는 로그인 아이디와 이메일은 평문이다.

**요청 추적** — 요청마다 식별자를 만들어 응답 헤더 `X-Request-Id`, 로그, 에러 응답에 같은 값으로 넣는다.

<details>
<summary><b>API</b></summary>

<br>

전체 목록과 요청·응답 모양은 Swagger UI 에서 본다. 로컬은 http://localhost:8080/swagger-ui.html, 문서 원본은 `/v3/api-docs`.

| 묶음 | 내용 |
|---|---|
| 상품 | 목록, 단건 |
| 회원 | 가입, 아이디 중복확인, 내 정보, 탈퇴 |
| 인증 | 로그인, 이메일 인증·재전송, 아이디 찾기, 비밀번호 재설정 |
| 장바구니 | 담기, 수량 변경, 빼기, 조회 |
| 기본 배송지 | 조회, 저장, 삭제 |
| 주문 | 생성, 목록, 단건, 취소 |
| 결제 | 승인, 웹훅 수신 |
| 관리자 상품 | 목록, 등록, 수정, 재고, 상태, 삭제, 분류 목록 |
| 관리자 주문 | 목록, 단건, 배송 처리, 확인 필요(결과 모르는 결제·멈춘 사가) 목록과 닫기 |

승인 응답은 셋이다. 성공은 `200`, 대행사가 거절하면 `409 PAY_003`, 응답이 없거나 같은 주문을 처리하는 중이면 `202` 로 주문 상태를 돌려준다. 결제 취소나 관리자의 주문 닫기에서 대행사 요청이 실패하면 `503 PAY_005` 다.

```json
{
  "status": 404,
  "title": "Not Found",
  "detail": "상품을 찾을 수 없습니다",
  "instance": "/api/products/99999",
  "code": "CATALOG_001",
  "requestId": "a1b2c3d4"
}
```

</details>

<br>

## 기술 스택

| 영역 | 기술 |
|---|---|
| Backend | Kotlin 2.3 · Spring Boot 4.1 · Spring Data JPA · Flyway |
| Frontend | Next.js 16 · React 19 · TypeScript · Tailwind CSS 4 |
| Data | PostgreSQL 17 |
| 결제 | 토스페이먼츠 |
| Test | JUnit 5 · MockMvc · Testcontainers · Playwright |
| CI | GitHub Actions |

<br>

## 테스트

백엔드 **392 개**, E2E **27 개**. 통합 테스트는 Testcontainers 로 PostgreSQL 17 을 띄운다.

커버리지는 JaCoCo 로 라인 **88%**, 분기 **77%** 다. `./gradlew test` 뒤 `backend/build/reports/jacoco/test/html` 에 리포트가 남는다.

실패 경로를 가짜 게이트웨이로 만든다. 승인 거절, 응답 없음, 금액 불일치, 취소 실패를 골라 둘 수 있어서
보상과 복구가 도는지 테스트에서 확인한다.

실제 토스를 부르는 테스트는 `toss` 태그로 갈라 두고 `./gradlew tossTest` 로만 돌린다.

화면 흐름은 Playwright 로 확인한다. 가입·메일 인증·로그인·비밀번호 재설정, 담기부터 결제·취소까지, 기본 배송지 저장과 자동 입력, 거절·응답 없음·금액 조작 같은 실패 경로,
장바구니 수량 변경·수량 부족·판매 종료 표시, 품절 상품 걸러 보기, 관리자의 상품 등록·재고·판매 종료와 권한 확인까지 브라우저로 돌린다.
계정은 테스트마다 새로 만들어서 DB 를 비우지 않고 반복해서 돌릴 수 있다.

도커와 백엔드를 띄워 두고 `frontend` 에서 `npm run e2e` 로 돌린다. 프런트는 Playwright 가 직접 띄운다.

주문·결제 부하는 k6 로 `load/checkout.js` 를 돌린다. 배포와 같은 CPU 1개·512MB 컨테이너에 가짜 게이트웨이로 띄우고,
회원 20명이 같은 상품을 1분 동안 담기 → 주문 → 승인하게 했다(한 번 잰 값).

| 결제 | 실패 | p95 담기 · 주문 · 승인 | 끝난 뒤 |
|---|---|---|---|
| 2,214건 | 0 | 106ms · 205ms · 604ms | 재고·결제·사가 기록이 결제 수와 맞음, 선점 0 |

CI 는 PR 과 `main` push 마다 백엔드와 프런트를 빌드하고 테스트한다. E2E 도 같이 돈다.

<br>

## 만들며 겪은 것

기능을 다 만든 뒤 실패 경로 E2E 를 늘리다가 정합성 버그 둘을 찾았다. 응답이 끊긴 주문을 회원이 취소할 수 있었고,
거절된 주문을 다시 결제하면 응답은 500 인데 결제는 끝나 있었다. 둘 다 백엔드 테스트는 통과하고 있었다.

- [문제 해결](docs/problem-solving.md) — 겪은 버그와 빈틈을 문제 → 추적 → 원인 → 해결
- [시행착오](docs/trial-and-error.md) — 그럴 거라고 본 것과 직접 재 본 결과가 갈린 것. 맞은 판단도 근거와 함께

<br>

## 로컬에서 실행

<details>
<summary><b>실행 방법</b></summary>

<br>

Docker, JDK 21, Node 20 이상이 필요하다.

```bash
docker compose up -d
```

PostgreSQL 이 호스트 5433, 메일 확인용 Mailpit 이 8025 로 뜬다.

```bash
cd backend
./gradlew bootRun
```

```bash
cd frontend
npm install
npm run dev
```

http://localhost:3000 에서 상품 목록이 나온다. 테스트는 `backend` 에서 `./gradlew test` 이고,
Docker 가 켜져 있어야 한다.

결제는 기본값이 가짜 게이트웨이다. 결제 화면에서 승인 결과를 직접 고른다.
토스로 붙이려면 `PAYMENT_GATEWAY=toss` 와 `TOSS_SECRET_KEY` 를 넣고 띄운다.

</details>

<br>

## 라이선스

[MIT](LICENSE)

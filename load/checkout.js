// 회원 여럿이 동시에 담기 → 주문 → 승인을 되풀이하는 k6 부하. 가짜 게이트웨이로 띄운 백엔드용
// 상품 재고는 예상 결제 수보다 많이 필요
// k6 run -e USERS=20 -e DURATION=1m load/checkout.js
import http from "k6/http";
import { check, fail, sleep } from "k6";

const API = __ENV.API ?? "http://localhost:8080";
const MAIL = __ENV.MAIL ?? "http://localhost:8025";
const PRODUCT_ID = Number(__ENV.PRODUCT_ID ?? 1);
const USERS = Number(__ENV.USERS ?? 20);

export const options = {
  setupTimeout: "5m",
  scenarios: {
    checkout: { executor: "constant-vus", vus: USERS, duration: __ENV.DURATION ?? "1m" },
  },
  thresholds: {
    checks: ["rate==1"],
    "http_req_duration{name:cart}": ["p(95)<2000"],
    "http_req_duration{name:order}": ["p(95)<2000"],
    "http_req_duration{name:confirm}": ["p(95)<2000"],
  },
};

function params(token, name) {
  const headers = { "Content-Type": "application/json" };
  if (token) headers.Authorization = `Bearer ${token}`;
  return { headers, tags: { name } };
}

// 인증 메일의 토큰. 메일함에 올 때까지 대기
function verificationToken(email) {
  for (let i = 0; i < 40; i++) {
    const found = http.get(
      `${MAIL}/api/v1/search?query=${encodeURIComponent(`to:${email}`)}&limit=1`,
      {
        tags: { name: "setup" },
      },
    );
    const id = found.json("messages.0.ID");
    if (id) {
      const message = http.get(`${MAIL}/api/v1/message/${id}`, { tags: { name: "setup" } }).json();
      const token = (message.HTML || message.Text).match(/token=([^"'\s<>&]+)/);
      if (token) return decodeURIComponent(token[1]);
    }
    sleep(0.3);
  }
  fail(`인증 메일이 오지 않았습니다: ${email}`);
}

function signUp(suffix) {
  const user = {
    loginId: `ld${suffix}`,
    email: `ld${suffix}@kassa.local`,
    password: "abcd1234",
    name: "부하",
  };
  http.post(`${API}/api/users`, JSON.stringify(user), params(null, "setup"));
  http.post(
    `${API}/api/auth/email-verification/confirm`,
    JSON.stringify({ token: verificationToken(user.email) }),
    params(null, "setup"),
  );

  const login = http.post(
    `${API}/api/auth/login`,
    JSON.stringify({ loginId: user.loginId, password: user.password }),
    params(null, "setup"),
  );
  return login.json("accessToken");
}

export function setup() {
  const run = Date.now().toString(36).slice(-5);
  const tokens = [];
  for (let i = 0; i < USERS; i++) {
    tokens.push(signUp(`${run}${i}`));
  }
  return { tokens };
}

export default function (data) {
  const token = data.tokens[__VU - 1];

  const cart = http.post(
    `${API}/api/cart/items`,
    JSON.stringify({ productId: PRODUCT_ID, quantity: 1 }),
    params(token, "cart"),
  );
  const order = http.post(
    `${API}/api/orders`,
    JSON.stringify({
      receiver: "부하",
      phone: "010-1234-5678",
      zipcode: "06236",
      addr1: "서울 강남구 테헤란로 1",
    }),
    params(token, "order"),
  );
  const confirm = http.post(
    `${API}/api/payments/confirm`,
    JSON.stringify({ orderNo: order.json("orderNo") }),
    params(token, "confirm"),
  );

  check(null, {
    "담기 2xx": () => cart.status >= 200 && cart.status < 300,
    "주문 201": () => order.status === 201,
    "승인 200 PAID": () => confirm.status === 200 && confirm.json("status") === "PAID",
  });
}

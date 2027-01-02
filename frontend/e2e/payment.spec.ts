import { expect, test } from "@playwright/test";
import { logIn, newAccount, signUpAndVerify, type Account } from "./helpers/account";
import { approveAtGateway, chooseOutcome, orderFirstProduct, resetGateway } from "./helpers/shop";

// 재고가 넉넉한 상품으로 고른다. 머그컵은 재고가 1이라 동시성 테스트용이다
const PRODUCT = "생수 2L 6입";

let account: Account;

test.beforeEach(async ({ page }) => {
  await resetGateway();

  account = newAccount();
  await signUpAndVerify(page, account);
  await logIn(page, account);
});

test("결제하면 주문이 결제 완료가 된다", async ({ page }) => {
  const orderNo = await orderFirstProduct(page, PRODUCT);

  await chooseOutcome(page, "결제하기");

  await page.waitForURL(`/orders/${orderNo}`);
  await expect(page.getByText("결제 완료")).toBeVisible();
  await expect(page.getByText("카드")).toBeVisible();
});

test("대행사가 거절하면 주문이 닫히고, 장바구니에서 다시 주문할 수 있다", async ({ page }) => {
  const orderNo = await orderFirstProduct(page, PRODUCT);

  await chooseOutcome(page, "승인 거절");

  await expect(page.getByText("결제가 거절됐습니다")).toBeVisible();

  // 확정 전에 실패해 장바구니는 비지 않았다
  await page.getByRole("link", { name: "장바구니에서 다시 주문하기" }).click();
  await expect(page.getByText(PRODUCT)).toBeVisible();

  await page.goto(`/orders/${orderNo}`);
  await expect(page.getByText("결제 실패")).toBeVisible();
});

test("결제한 주문을 취소하면 취소됨이 된다", async ({ page }) => {
  const orderNo = await orderFirstProduct(page, PRODUCT);
  await chooseOutcome(page, "결제하기");
  await page.waitForURL(`/orders/${orderNo}`);

  await page.getByRole("button", { name: "결제 취소" }).click();

  await expect(page.getByText("취소됨")).toBeVisible();
  await expect(page.getByRole("heading", { name: "결제 취소" })).toBeVisible();
});

test("응답이 없으면 결제 확인 중으로 보이고 취소할 수 없다", async ({ page }) => {
  const orderNo = await orderFirstProduct(page, PRODUCT);

  await chooseOutcome(page, "응답 없음");

  // 대행사에서는 승인됐을 수 있다. 결과가 정해지기 전에는 주문을 닫지 못한다
  await page.waitForURL(`/orders/${orderNo}`);
  await expect(page.getByText("결제 확인 중")).toBeVisible();
  await expect(page.getByRole("button", { name: "주문 취소" })).toHaveCount(0);
  await expect(page.getByRole("link", { name: "결제하기" })).toHaveCount(0);
});

test("결제 확인 중인 주문 상세는 결과가 정해지면 새로고침 없이 바뀐다", async ({ page }) => {
  const orderNo = await orderFirstProduct(page, PRODUCT);
  await chooseOutcome(page, "응답 없음");
  await page.waitForURL(`/orders/${orderNo}`);
  await expect(page.getByText("결제 확인 중")).toBeVisible();

  const total = await page
    .getByText("결제 금액", { exact: true })
    .locator("xpath=following-sibling::span")
    .innerText();
  await approveAtGateway(orderNo, Number(total.replace(/\D/g, "")));

  await expect(page.getByRole("button", { name: "결제 취소" })).toBeVisible({ timeout: 30_000 });
  await expect(page.getByText("결제 확인 중")).toHaveCount(0);
});

test("결제 확인 중인 주문의 결제 화면에는 결제 버튼이 없다", async ({ page }) => {
  const orderNo = await orderFirstProduct(page, PRODUCT);
  await chooseOutcome(page, "응답 없음");
  await page.waitForURL(`/orders/${orderNo}`);

  await page.goto(`/payments/${orderNo}`);

  await expect(page.getByText("결제 결과를 확인하고 있습니다")).toBeVisible();
  await expect(page.getByRole("button", { name: "토스로 결제하기" })).toHaveCount(0);
});

test("금액이 다르면 승인되지 않고 주문이 닫힌다", async ({ page }) => {
  const orderNo = await orderFirstProduct(page, PRODUCT);

  await chooseOutcome(page, "금액 조작");
  await expect(page.getByText("결제 금액이 맞지 않습니다")).toBeVisible();

  await page.goto(`/orders/${orderNo}`);
  await expect(page.getByText("결제 실패")).toBeVisible();
  await expect(page.getByRole("link", { name: "결제하기" })).toHaveCount(0);
});

test("승인 응답을 받지 못하면 실패가 아니라 확인하지 못했다고 안내한다", async ({ page }) => {
  const url = "/payments/success?orderId=20260101-00000000&paymentKey=key&amount=1000";
  const message = page.getByText("결제 결과를 확인하지 못했습니다");

  await page.route("**/api/payments/confirm", (route) => route.abort());
  await page.goto(url);
  await expect(message).toBeVisible();

  // 서버 오류도 승인 여부를 알 수 없음
  await page.unroute("**/api/payments/confirm");
  await page.route("**/api/payments/confirm", (route) =>
    route.fulfill({ status: 500, headers: { "Access-Control-Allow-Origin": "*" } }),
  );
  await page.goto(url);
  await expect(message).toBeVisible();
});

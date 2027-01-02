import { expect, test } from "@playwright/test";
import { logIn, newAccount, signUpAndVerify } from "./helpers/account";
import { openCheckout, orderFirstProduct, resetGateway } from "./helpers/shop";

const PRODUCT = "생수 2L 6입";

test.beforeEach(async ({ page }) => {
  await resetGateway();

  const account = newAccount();
  await signUpAndVerify(page, account);
  await logIn(page, account);
});

test("첫 주문의 배송지가 기본이 되고, 고친 주소는 고르지 않으면 그 주문에만 쓴다", async ({
  page,
}) => {
  await orderFirstProduct(page, PRODUCT);

  // 결제하지 않아 장바구니에 상품이 남아 있음
  await page.goto("/checkout");
  const address = page.getByLabel("주소", { exact: true });
  await expect(page.getByLabel("받는 사람")).toHaveValue("홍길동");
  await expect(page.getByLabel("연락처")).toHaveValue("010-1234-5678");
  await expect(address).toHaveValue("서울 강남구 테헤란로 1");
  await expect(page.getByLabel("기본 배송지로 저장")).not.toBeChecked();

  await address.fill("부산 해운대구 센텀로 2");
  await page.getByRole("button", { name: "주문하기" }).click();
  await page.waitForURL(/\/payments\//);

  await page.goto("/checkout");
  await expect(address).toHaveValue("서울 강남구 테헤란로 1");
});

test("주문서에서 기본 배송지로 저장을 고르면 다음 주문서에 그 주소가 채워진다", async ({
  page,
}) => {
  await orderFirstProduct(page, PRODUCT);

  await page.goto("/checkout");
  const address = page.getByLabel("주소", { exact: true });
  await address.fill("부산 해운대구 센텀로 2");
  await page.getByLabel("기본 배송지로 저장").check();
  await page.getByRole("button", { name: "주문하기" }).click();
  await page.waitForURL(/\/payments\//);

  await page.goto("/checkout");
  await expect(address).toHaveValue("부산 해운대구 센텀로 2");
});

test("기본 배송지를 불러오지 못해도 빈 칸으로 열어 주문할 수 있다", async ({ page }) => {
  await page.route("**/api/users/me/address", (route) => route.abort());

  const orderNo = await orderFirstProduct(page, PRODUCT);

  await expect(page).toHaveURL(new RegExp(`/payments/${orderNo}`));
});

test("내 정보에서 기본 배송지를 등록하고 고치고 지운다", async ({ page }) => {
  await page.goto("/me");
  await page.getByRole("button", { name: "배송지 등록" }).click();
  await page.getByLabel("받는 사람").fill("김철수");
  await page.getByLabel("연락처").fill("12345");
  await page.getByLabel("우편번호").fill("48058");
  await page.getByLabel("주소", { exact: true }).fill("부산 해운대구 센텀로 2");
  await page.getByRole("button", { name: "배송지 저장" }).click();
  await expect(page.getByText("연락처: 휴대폰 번호 형식이 아닙니다")).toBeVisible();

  await page.getByLabel("연락처").fill("010-9999-8888");
  await page.getByRole("button", { name: "배송지 저장" }).click();
  await expect(page.getByText("김철수 · 010-9999-8888")).toBeVisible();

  await page.getByRole("button", { name: "배송지 수정" }).click();
  await page.getByLabel("상세 주소").fill("5층");
  await page.getByRole("button", { name: "배송지 저장" }).click();
  await expect(page.getByText("5층")).toBeVisible();

  await openCheckout(page, PRODUCT);
  await expect(page.getByLabel("받는 사람")).toHaveValue("김철수");
  await expect(page.getByLabel("상세 주소")).toHaveValue("5층");

  await page.goto("/me");
  await page.getByRole("button", { name: "배송지 삭제" }).click();
  await expect(page.getByText("등록하면 주문서에 채워집니다")).toBeVisible();

  await page.reload();
  await expect(page.getByRole("button", { name: "배송지 등록" })).toBeVisible();
});

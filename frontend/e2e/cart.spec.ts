import { expect, test, type Page } from "@playwright/test";
import { logIn, newAccount, signUpAndVerify } from "./helpers/account";
import { changeStock, createProduct, endSale } from "./helpers/admin";

test.beforeEach(async ({ page }) => {
  const account = newAccount();
  await signUpAndVerify(page, account);
  await logIn(page, account);
});

async function addToCart(page: Page, name: string, quantity: number) {
  await page.goto("/");
  await page.getByRole("link", { name: new RegExp(name) }).click();
  for (let n = 1; n < quantity; n += 1) {
    await page.getByRole("button", { name: "+" }).click();
  }
  await page.getByRole("button", { name: "장바구니 담기" }).click();
  await expect(page.getByText("장바구니에 담았습니다")).toBeVisible();
}

test("담은 뒤 재고가 줄면 장바구니가 알리고 주문을 막는다", async ({ page }) => {
  const name = await createProduct(5);
  await addToCart(page, name, 3);

  await changeStock(name, 2);
  await page.goto("/cart");

  await expect(page.getByText("남은 수량이 모자랍니다. 수량을 줄여 주세요")).toBeVisible();
  await expect(page.getByRole("link", { name: "주문하기" })).toHaveAttribute(
    "aria-disabled",
    "true",
  );

  // DB 를 비우지 않고 돌리니 만든 상품이 회원 목록에 남지 않게 한다
  await endSale(name);
});

test("담은 뒤 판매가 끝나면 장바구니에 표시되고 결제에서 빠진다", async ({ page }) => {
  const name = await createProduct(5);
  await addToCart(page, name, 1);

  await endSale(name);
  await page.goto("/cart");

  await expect(page.getByText("판매가 끝난 상품이라 결제에서 빠집니다")).toBeVisible();
});

test("수량 버튼을 잇달아 누르면 누른 만큼 늘어난다", async ({ page }) => {
  const name = await createProduct(5);
  await addToCart(page, name, 1);
  // 저장이 끝나기 전에 두 번째 클릭이 닿는 상황
  await page.route("**/api/cart/items/*", async (route) => {
    await new Promise((resolve) => setTimeout(resolve, 500));
    await route.continue();
  });
  await page.goto("/cart");

  const row = page.locator("li", { hasText: name });
  await row.getByRole("button", { name: "+" }).dblclick();

  await expect(row.getByText("3", { exact: true })).toBeVisible();
  // 줄 금액은 저장된 수량으로 서버가 계산한 값
  await expect(row.getByText("4,500원")).toBeVisible();
  await endSale(name);
});

import { expect, test } from "@playwright/test";
import { logIn, newAccount, signUpAndVerify } from "./helpers/account";
import { changeStock, createProduct, endSale } from "./helpers/admin";
import { ADMIN_LOGIN_ID, ADMIN_PASSWORD, API_BASE_URL } from "./helpers/env";

const admin = {
  loginId: ADMIN_LOGIN_ID,
  password: ADMIN_PASSWORD,
  email: "",
  name: "",
};

/** 회원이 보는 상품 목록에 그 이름이 있는지 */
async function inPublicList(name: string): Promise<boolean> {
  const products: { name: string }[] = await fetch(`${API_BASE_URL}/api/products`).then((res) =>
    res.json(),
  );
  return products.some((p) => p.name === name);
}

test("관리자가 등록한 상품은 회원 목록에 보이고, 판매 종료하면 빠진다", async ({ page }) => {
  const name = `E2E 상품 ${Math.random().toString(36).slice(2, 7)}`;

  await logIn(page, admin);
  await page.goto("/admin");

  const form = page.locator("form");
  await form.getByPlaceholder("상품 이름").fill(name);
  await form.getByPlaceholder("가격").fill("1500");
  await form.getByPlaceholder("재고").fill("20");
  await form.getByRole("button", { name: "등록" }).click();

  const row = page.locator("li", { hasText: name });
  await expect(row).toBeVisible();
  expect(await inPublicList(name)).toBe(true);

  // 판매 종료는 되돌릴 수 없어 확인 창이 뜬다
  page.once("dialog", (dialog) => dialog.accept());
  await row.locator("select").selectOption("DELETED");

  await expect(row.locator("select")).toHaveValue("DELETED");
  expect(await inPublicList(name)).toBe(false);
});

test("로그인하지 않으면 관리자 화면에서 로그인으로 보낸다", async ({ page }) => {
  await page.goto("/admin");
  await page.waitForURL("/login");
});

test("일반 회원은 관리자 화면에서 홈으로 보낸다", async ({ page }) => {
  const account = newAccount();
  await signUpAndVerify(page, account);
  await logIn(page, account);

  await page.goto("/admin");
  await page.waitForURL("/");
  await expect(page.getByRole("link", { name: "관리자" })).toHaveCount(0);
});

test("재고를 바꾸지 않고 칸에서 나오면 그사이 바뀐 재고를 덮어쓰지 않는다", async ({ page }) => {
  const name = await createProduct(20);
  await logIn(page, admin);
  await page.goto("/admin");
  const stock = page.locator("li", { hasText: name }).locator("input[type=number]");
  await expect(stock).toHaveValue("20");

  // 화면을 띄워 둔 사이 재고가 바뀐 상황
  await changeStock(name, 3);
  const sent: string[] = [];
  page.on("request", (request) => {
    if (request.method() === "PATCH") sent.push(request.url());
  });
  await stock.focus();
  await stock.blur();

  expect(sent).toEqual([]);
  await page.reload();
  await expect(stock).toHaveValue("3");
  await endSale(name);
});

test("관리자 화면을 보는 중에 토큰이 만료되면 로그인으로 보낸다", async ({ page }) => {
  await logIn(page, admin);
  await page.goto("/admin/orders");
  await expect(page.getByRole("heading", { name: "관리자" })).toBeVisible();

  await page.evaluate(() => localStorage.setItem("kassa.expiresAt", "1"));
  await page.getByRole("link", { name: "상품", exact: true }).click();

  await page.waitForURL("/login");
});

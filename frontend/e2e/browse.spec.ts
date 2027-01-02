import { expect, test } from "@playwright/test";
import { createProduct, endSale } from "./helpers/admin";

test("재고가 없는 상품도 품절 상품 빼기에 걸러진다", async ({ page }) => {
  const name = await createProduct(0);

  await page.goto("/");
  const card = page.getByRole("link", { name: new RegExp(name) });
  await expect(card).toBeVisible();

  await page.getByRole("button", { name: "품절 상품 빼기" }).click();
  await expect(card).toHaveCount(0);

  await endSale(name);
});

test("숫자가 아닌 상품 번호는 없는 화면으로 안내한다", async ({ page }) => {
  await page.goto("/products/abc");

  await expect(page.getByText("This page could not be found.")).toBeVisible();
});

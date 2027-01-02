"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useCallback, useEffect, useRef, useState } from "react";
import {
  ApiError,
  changeCartQuantity,
  getCart,
  removeCartItem,
  type Cart,
  type CartItem,
} from "@/lib/api";
import { ProductThumb } from "@/components/ProductThumb";
import { formatPrice } from "@/lib/format";

export default function CartPage() {
  const router = useRouter();
  const [cart, setCart] = useState<Cart | null>(null);
  const [error, setError] = useState<string | null>(null);
  // 수량 저장은 누른 순서대로 하나씩 요청
  const saving = useRef<Promise<unknown>>(Promise.resolve());
  const unsaved = useRef(0);

  const load = useCallback(
    () =>
      getCart()
        .then((loaded) => {
          // 저장이 남았으면 아직 옛 수량이라 화면에 넣지 않음
          if (unsaved.current === 0) setCart(loaded);
        })
        .catch((e) => {
          if (e instanceof ApiError && e.status === 401) {
            router.replace("/login");
            return;
          }
          setError(e instanceof ApiError ? e.message : "불러오기에 실패했습니다");
        }),
    [router],
  );

  useEffect(() => {
    // 화면이 뜬 뒤 한 번 가져온다. 토큰이 브라우저에만 있어 서버에서는 못 부른다
    const timer = setTimeout(load, 0);
    return () => clearTimeout(timer);
  }, [load]);

  async function change(itemId: number, quantity: number) {
    setError(null);
    // 화면의 수량을 먼저 변경. 저장을 기다리지 않고 잇달아 눌러도 누른 만큼 반영
    setCart(
      (prev) =>
        prev && {
          ...prev,
          items: prev.items.map((item) => (item.itemId === itemId ? { ...item, quantity } : item)),
        },
    );

    unsaved.current += 1;
    saving.current = saving.current
      .then(() => changeCartQuantity(itemId, quantity))
      .catch((e) => setError(e instanceof ApiError ? e.message : "수량 변경에 실패했습니다"));
    await saving.current;
    unsaved.current -= 1;

    if (unsaved.current === 0) await load();
  }

  async function remove(itemId: number) {
    setError(null);
    await removeCartItem(itemId).catch((e) => {
      // 이미 없는 줄은 뺀 것과 같음
      if (e instanceof ApiError && e.status === 404) return;
      setError(e instanceof ApiError ? e.message : "빼기에 실패했습니다");
    });
    await load();
  }

  if (cart === null) {
    return (
      <main className="mx-auto w-full max-w-[720px] px-5 py-14">
        <p className="text-muted text-sm">{error ?? "불러오는 중입니다"}</p>
      </main>
    );
  }

  return (
    <main className="mx-auto flex w-full max-w-[720px] flex-col gap-6 px-5 py-10 lg:py-14">
      <h1 className="text-lg font-bold tracking-[0.08em]">장바구니</h1>

      {cart.items.length === 0 ? (
        <div className="border-line flex flex-col items-start gap-4 rounded-[var(--radius-card)] border bg-white px-6 py-10 shadow-[var(--shadow-card)]">
          <p className="text-muted text-sm">담은 상품이 없습니다</p>
          <Link href="/" className="text-xs underline">
            상품 보러 가기
          </Link>
        </div>
      ) : (
        <>
          <ul className="flex flex-col gap-3">
            {cart.items.map((item) => (
              <CartRow key={item.itemId} item={item} onChange={change} onRemove={remove} />
            ))}
          </ul>

          {error && <p className="text-danger text-xs">{error}</p>}

          <section className="border-line flex flex-col gap-3 rounded-[var(--radius-card)] border bg-white px-6 py-6 text-sm shadow-[var(--shadow-card)]">
            <div className="flex justify-between">
              <span className="text-muted">상품 금액</span>
              <span>{formatPrice(cart.itemAmount)}</span>
            </div>
            <div className="flex justify-between">
              <span className="text-muted">배송비</span>
              <span>{formatPrice(cart.shippingFee)}</span>
            </div>
            {cart.freeShippingRemaining > 0 && (
              <p className="text-subtle text-xs">
                {formatPrice(cart.freeShippingRemaining)} 더 담으면 무료배송입니다
              </p>
            )}
            <div className="border-line mt-1 flex justify-between border-t border-dashed pt-3 font-bold">
              <span>결제 예정 금액</span>
              <span>{formatPrice(cart.totalAmount)}</span>
            </div>
          </section>

          {cart.items.some((item) => item.stockShort) && (
            <p className="text-danger text-xs">
              남은 수량보다 많이 담은 상품이 있어 주문할 수 없습니다
            </p>
          )}

          <Link
            href="/checkout"
            // 수량이 모자란 줄이 있으면 주문 전체가 막힌다. 먼저 줄이게 한다
            aria-disabled={
              !cart.items.some((item) => item.orderable) ||
              cart.items.some((item) => item.stockShort)
            }
            className="bg-ink flex h-12 items-center justify-center rounded-[var(--radius-field)] text-sm text-white aria-disabled:pointer-events-none aria-disabled:opacity-40"
          >
            주문하기
          </Link>
        </>
      )}
    </main>
  );
}

type RowProps = {
  item: CartItem;
  onChange: (itemId: number, quantity: number) => void;
  onRemove: (itemId: number) => void;
};

function CartRow({ item, onChange, onRemove }: RowProps) {
  return (
    <li
      className={`border-line flex items-center gap-4 rounded-[var(--radius-card)] border bg-white px-4 py-4 shadow-[var(--shadow-card)] ${
        item.orderable ? "" : "opacity-60"
      }`}
    >
      <div className="bg-surface text-subtle relative flex size-16 shrink-0 items-center justify-center overflow-hidden rounded-[var(--radius-field)] text-[10px]">
        <ProductThumb src={item.thumbnailUrl} alt={item.name} sizes="64px" />
      </div>

      <div className="flex flex-1 flex-col gap-1">
        <Link href={`/products/${item.productId}`} className="text-sm">
          {item.name}
        </Link>
        <span className="text-muted text-xs">{formatPrice(item.price)}</span>
        {!item.orderable && (
          <span className="text-subtle text-xs">
            {item.status === "DELETED" ? "판매가 끝난 상품이라" : "품절되어"} 결제에서 빠집니다
          </span>
        )}
        {item.stockShort && (
          <span className="text-danger text-xs">남은 수량이 모자랍니다. 수량을 줄여 주세요</span>
        )}
      </div>

      <div className="flex flex-col items-end gap-2">
        <div className="border-line-strong flex h-9 items-center rounded-[var(--radius-field)] border">
          <button
            type="button"
            className="text-muted h-full w-8"
            onClick={() => onChange(item.itemId, item.quantity - 1)}
            disabled={item.quantity <= 1}
          >
            −
          </button>
          <span className="w-7 text-center text-sm">{item.quantity}</span>
          <button
            type="button"
            className="text-muted h-full w-8"
            onClick={() => onChange(item.itemId, item.quantity + 1)}
            disabled={item.quantity >= 99}
          >
            +
          </button>
        </div>
        <span className="text-sm font-bold">{formatPrice(item.lineAmount)}</span>
      </div>

      <button
        type="button"
        onClick={() => onRemove(item.itemId)}
        className="text-subtle self-start text-xs"
        aria-label="삭제"
      >
        ✕
      </button>
    </li>
  );
}

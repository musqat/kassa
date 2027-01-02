"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useCallback, useEffect, useState } from "react";
import { AddressFields, EMPTY_ADDRESS } from "@/components/form/AddressFields";
import { FormError, SubmitButton } from "@/components/form/Field";
import { ApiError, getAddress, getCart, placeOrder, type Cart } from "@/lib/api";
import { formatPrice } from "@/lib/format";

// 못 불러오면 null. 빈 칸으로 열어 주문은 할 수 있게 함
async function loadDefaultAddress() {
  try {
    return await getAddress();
  } catch (e) {
    if (e instanceof ApiError && e.status === 401) throw e;
    return null;
  }
}

export default function CheckoutPage() {
  const router = useRouter();
  const [cart, setCart] = useState<Cart | null>(null);
  const [address, setAddress] = useState(EMPTY_ADDRESS);
  const [hasDefault, setHasDefault] = useState(false);
  const [saveAsDefault, setSaveAsDefault] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  const load = useCallback(
    () =>
      Promise.all([getCart(), loadDefaultAddress()])
        .then(([loaded, saved]) => {
          if (saved) setAddress(saved);
          setHasDefault(Boolean(saved));
          setSaveAsDefault(saved === undefined);
          setCart(loaded);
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
    const timer = setTimeout(load, 0);
    return () => clearTimeout(timer);
  }, [load]);

  async function handleSubmit(event: React.FormEvent) {
    event.preventDefault();
    setError(null);
    setPending(true);

    try {
      const { orderNo, payable } = await placeOrder({ ...address, saveAddress: saveAsDefault });

      // 금액 사전 등록이 실패하면 결제창을 열 수 없다. 주문은 남고 만료 스케줄러가 정리한다
      router.push(payable ? `/payments/${orderNo}` : `/orders/${orderNo}`);
    } catch (e) {
      if (e instanceof ApiError && e.status === 401) {
        router.replace("/login");
        return;
      }
      setError(e instanceof ApiError ? e.message : "주문에 실패했습니다");
    } finally {
      setPending(false);
    }
  }

  if (cart === null) {
    return (
      <main className="mx-auto w-full max-w-[560px] px-5 py-14">
        <p className="text-muted text-sm">{error ?? "불러오는 중입니다"}</p>
      </main>
    );
  }

  // 결제에서 빠지는 줄은 주문서에도 넣지 않는다
  const orderable = cart.items.filter((item) => item.orderable);

  if (orderable.length === 0) {
    return (
      <main className="mx-auto flex w-full max-w-[560px] flex-col items-start gap-4 px-5 py-14">
        <h1 className="text-lg font-bold tracking-[0.08em]">주문서</h1>
        <p className="text-muted text-sm">주문할 상품이 없습니다</p>
        <Link href="/cart" className="text-xs underline">
          장바구니로
        </Link>
      </main>
    );
  }

  return (
    <main className="mx-auto flex w-full max-w-[560px] flex-col gap-5 px-5 py-14">
      <h1 className="text-lg font-bold tracking-[0.08em]">주문서</h1>

      <section className="border-line flex flex-col gap-3 rounded-[var(--radius-card)] border bg-white px-6 py-6 shadow-[var(--shadow-card)]">
        <h2 className="text-sm font-bold">주문 상품</h2>
        <ul className="flex flex-col gap-2 text-sm">
          {orderable.map((item) => (
            <li key={item.itemId} className="flex justify-between">
              <span>
                {item.name} × {item.quantity}
              </span>
              <span>{formatPrice(item.lineAmount)}</span>
            </li>
          ))}
        </ul>

        <div className="border-line mt-2 flex flex-col gap-2 border-t pt-3 text-sm">
          <div className="flex justify-between">
            <span className="text-muted">상품 금액</span>
            <span>{formatPrice(cart.itemAmount)}</span>
          </div>
          <div className="flex justify-between">
            <span className="text-muted">배송비</span>
            <span>{formatPrice(cart.shippingFee)}</span>
          </div>
          <div className="border-line flex justify-between border-t border-dashed pt-2 font-bold">
            <span>결제 예정 금액</span>
            <span>{formatPrice(cart.totalAmount)}</span>
          </div>
        </div>
      </section>

      <form
        className="border-line flex flex-col gap-4 rounded-[var(--radius-card)] border bg-white px-6 py-6 shadow-[var(--shadow-card)]"
        onSubmit={handleSubmit}
      >
        <h2 className="text-sm font-bold">배송지</h2>
        <AddressFields value={address} onChange={setAddress} />
        <label className="flex items-center gap-2 text-sm">
          <input
            type="checkbox"
            checked={saveAsDefault}
            onChange={(event) => setSaveAsDefault(event.target.checked)}
          />
          기본 배송지로 저장
        </label>
        {hasDefault && !saveAsDefault && (
          <p className="text-subtle text-xs">고친 배송지는 이번 주문에만 씁니다</p>
        )}

        <FormError message={error} />
        <SubmitButton disabled={pending}>주문하기</SubmitButton>
      </form>

      <Link href="/cart" className="text-muted px-1 text-xs underline">
        장바구니로 돌아가기
      </Link>
    </main>
  );
}

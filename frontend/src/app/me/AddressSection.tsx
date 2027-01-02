"use client";

import { useEffect, useState } from "react";
import { AddressFields, EMPTY_ADDRESS } from "@/components/form/AddressFields";
import { FormError, SubmitButton } from "@/components/form/Field";
import { ApiError, deleteAddress, getAddress, saveAddress, type Address } from "@/lib/api";

const CARD =
  "border-line flex flex-col gap-4 rounded-[var(--radius-card)] border bg-white px-6 py-7 shadow-[var(--shadow-card)]";

/** 내 정보의 기본 배송지. 등록 · 수정 · 삭제 */
export function AddressSection() {
  const [loading, setLoading] = useState(true);
  const [saved, setSaved] = useState<Address | null>(null);
  // null 이면 입력 칸을 닫은 상태
  const [form, setForm] = useState<Address | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  useEffect(() => {
    getAddress()
      .then((address) => {
        setSaved(address ?? null);
        setLoading(false);
      })
      .catch((e) => setError(e instanceof ApiError ? e.message : "불러오기에 실패했습니다"));
  }, []);

  async function run(action: () => Promise<void>, next: Address | null) {
    setError(null);
    setPending(true);

    try {
      await action();
      setSaved(next);
      setForm(null);
    } catch (e) {
      setError(e instanceof ApiError ? e.message : "변경에 실패했습니다");
    } finally {
      setPending(false);
    }
  }

  if (form !== null) {
    return (
      <form
        className={CARD}
        onSubmit={(event) => {
          event.preventDefault();
          run(() => saveAddress(form), form);
        }}
      >
        <h2 className="text-sm font-bold">기본 배송지</h2>
        <AddressFields value={form} onChange={setForm} />
        <FormError message={error} />
        <SubmitButton disabled={pending}>배송지 저장</SubmitButton>
        <button
          type="button"
          onClick={() => {
            setError(null);
            setForm(null);
          }}
          className="text-muted text-xs underline"
        >
          그만두기
        </button>
      </form>
    );
  }

  return (
    <section className={CARD}>
      <h2 className="text-sm font-bold">기본 배송지</h2>
      {saved !== null && (
        <p className="text-sm leading-relaxed">
          {saved.receiver} · {saved.phone}
          <br />({saved.zipcode}) {saved.addr1} {saved.addr2}
        </p>
      )}
      {!loading && saved === null && (
        <p className="text-muted text-xs">등록하면 주문서에 채워집니다</p>
      )}
      <FormError message={error} />
      {!loading && (
        <div className="flex gap-4 text-xs">
          <button
            type="button"
            onClick={() => setForm(saved ?? EMPTY_ADDRESS)}
            className="underline"
          >
            {saved === null ? "배송지 등록" : "배송지 수정"}
          </button>
          {saved !== null && (
            <button
              type="button"
              disabled={pending}
              onClick={() => run(deleteAddress, null)}
              className="text-muted underline disabled:opacity-40"
            >
              배송지 삭제
            </button>
          )}
        </div>
      )}
    </section>
  );
}

"use client";

import Link from "next/link";
import { useState } from "react";
import { AuthCard } from "@/components/form/AuthCard";
import { Field, FormError, SubmitButton } from "@/components/form/Field";
import { ApiError } from "@/lib/api";

type Props = {
  title: string;
  hint: string;
  // 가입 여부가 드러나지 않게 결과를 하나로 둔다
  doneMessage: string;
  submitLabel: string;
  action: (email: string) => Promise<void>;
};

export function EmailRequestForm({ title, hint, doneMessage, submitLabel, action }: Props) {
  const [email, setEmail] = useState("");
  const [done, setDone] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function handleSubmit(event: React.FormEvent) {
    event.preventDefault();
    setError(null);
    setPending(true);
    try {
      await action(email);
      setDone(true);
    } catch (e) {
      setError(e instanceof ApiError ? e.message : "잠시 뒤 다시 시도해 주세요");
    } finally {
      setPending(false);
    }
  }

  return (
    <main className="mx-auto flex w-full max-w-[380px] flex-col gap-6 px-5 py-14">
      <AuthCard title={title}>
        {done ? (
          <p className="text-muted text-sm leading-relaxed">{doneMessage}</p>
        ) : (
          <form className="flex flex-col gap-5" onSubmit={handleSubmit}>
            <Field
              label="이메일"
              type="email"
              value={email}
              onChange={setEmail}
              hint={hint}
              autoComplete="email"
            />
            <FormError message={error} />
            <SubmitButton disabled={pending}>{submitLabel}</SubmitButton>
          </form>
        )}
      </AuthCard>

      <Link href="/login" className="text-muted px-1 text-xs underline">
        로그인으로
      </Link>
    </main>
  );
}

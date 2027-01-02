import { Field } from "@/components/form/Field";
import type { Address } from "@/lib/api";

export const EMPTY_ADDRESS: Address = {
  receiver: "",
  phone: "",
  zipcode: "",
  addr1: "",
  addr2: "",
};

/** 배송지 입력 칸 묶음 */
export function AddressFields({
  value,
  onChange,
}: {
  value: Address;
  onChange: (value: Address) => void;
}) {
  const set = (name: keyof Address) => (text: string) => onChange({ ...value, [name]: text });

  return (
    <>
      <Field
        label="받는 사람"
        value={value.receiver}
        onChange={set("receiver")}
        autoComplete="name"
      />
      <Field
        label="연락처"
        value={value.phone}
        onChange={set("phone")}
        placeholder="010-1234-5678"
        autoComplete="tel"
      />
      <Field
        label="우편번호"
        value={value.zipcode}
        onChange={set("zipcode")}
        placeholder="06236"
        autoComplete="postal-code"
      />
      <Field
        label="주소"
        value={value.addr1}
        onChange={set("addr1")}
        autoComplete="street-address"
      />
      <Field label="상세 주소" value={value.addr2 ?? ""} onChange={set("addr2")} />
    </>
  );
}

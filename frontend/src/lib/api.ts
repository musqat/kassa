import { clearToken, getToken } from "@/lib/auth";

const BASE_URL = process.env.NEXT_PUBLIC_API_BASE_URL ?? "http://localhost:8080";

export type ProductStatus = "ON_SALE" | "SOLD_OUT" | "HIDDEN" | "DELETED";

// 백엔드 ProductResponse 와 같은 모양
export type Product = {
  id: number;
  categoryId: number;
  name: string;
  price: number;
  status: ProductStatus;
  thumbnailUrl: string | null;
  soldOut: boolean;
};

export type TokenResponse = {
  accessToken: string;
  expiresIn: number;
};

export type User = {
  id: number;
  loginId: string;
  email: string;
  name: string;
};

// 백엔드 CartResponse 와 같은 모양
export type CartItem = {
  itemId: number;
  productId: number;
  name: string;
  thumbnailUrl: string | null;
  price: number;
  quantity: number;
  lineAmount: number;
  orderable: boolean;
  status: ProductStatus;
  stockShort: boolean;
};

export type Cart = {
  items: CartItem[];
  itemAmount: number;
  shippingFee: number;
  totalAmount: number;
  freeShippingRemaining: number;
};

export type OrderStatus = "PENDING" | "PAID" | "SHIPPED" | "FAILED" | "CANCELED";

export type OrderItem = {
  productId: number;
  name: string;
  price: number;
  quantity: number;
  lineAmount: number;
};

export type Order = {
  orderNo: string;
  status: OrderStatus;
  itemAmount: number;
  shippingFee: number;
  totalAmount: number;
  items: OrderItem[];
  receiver: string;
  phone: string;
  zipcode: string;
  addr1: string;
  addr2: string | null;
  createdAt: string;
  paidAt: string | null;
  // 결제 수단은 상세에서만 온다. 목록에서는 null
  method: string | null;
  // 승인 결과를 모르는 중. 상세에서만 온다
  paymentInProgress: boolean;
};

export type PlaceOrderResult = {
  orderNo: string;
  totalAmount: number;
  // 금액 사전 등록에 실패하면 결제창을 열 수 없다
  payable: boolean;
};

export type ConfirmPaymentResult = {
  orderNo: string;
  status: OrderStatus;
};

// 가짜 게이트웨이가 다음 승인을 어떻게 끝낼지
export type FakeOutcome = "SUCCESS" | "FAIL" | "TIMEOUT";

// 배송지. 주문과 기본 배송지가 같은 모양
export type Address = {
  receiver: string;
  phone: string;
  zipcode: string;
  addr1: string;
  addr2: string | null;
};

export type PlaceOrderInput = Address & {
  // 기본 배송지로도 저장
  saveAddress: boolean;
};

// 백엔드 ProblemDetail 에서 쓰는 필드
type Problem = {
  status: number;
  detail: string;
  code?: string;
  requestId?: string;
};

export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string | undefined,
    readonly requestId: string | undefined,
    message: string,
  ) {
    super(message);
  }
}

// 입력 오류 안내에 쓰는 칸 이름
const FIELD_LABELS: Record<string, string> = {
  loginId: "아이디",
  email: "이메일",
  password: "비밀번호",
  currentPassword: "지금 비밀번호",
  newPassword: "새 비밀번호",
  name: "이름",
  receiver: "받는 사람",
  phone: "연락처",
  zipcode: "우편번호",
  addr1: "주소",
  addr2: "상세 주소",
  quantity: "수량",
  price: "가격",
  stock: "재고",
  thumbnailUrl: "이미지 주소",
};

// "phone: 형식이 아닙니다" 를 "연락처: 형식이 아닙니다" 로 바꿈
function withFieldLabels(detail: string): string {
  return detail.replace(/([a-zA-Z0-9]+): /g, (all, field) =>
    Object.hasOwn(FIELD_LABELS, field) ? `${FIELD_LABELS[field]}: ` : all,
  );
}

type Options = {
  method?: "GET" | "POST" | "PUT" | "PATCH" | "DELETE";
  body?: unknown;
  // 토큰이 필요한 요청. 서버 컴포넌트에서는 못 쓴다
  auth?: boolean;
};

async function request<T>(path: string, options: Options = {}): Promise<T> {
  const { method = "GET", body, auth = false } = options;
  const headers: Record<string, string> = {};
  if (body !== undefined) {
    headers["Content-Type"] = "application/json";
  }
  if (auth) {
    const token = getToken();
    if (token !== null) {
      headers["Authorization"] = `Bearer ${token}`;
    }
  }
  const res = await fetch(`${BASE_URL}${path}`, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });

  if (res.ok) {
    // 202·204 는 본문이 없다. 빈 본문에 res.json() 을 부르면 예외가 난다
    const text = await res.text();
    return (text === "" ? undefined : JSON.parse(text)) as T;
  }

  const problem = (await res.json().catch(() => null)) as Problem | null;
  if (res.status === 401) {
    clearToken();
  }

  throw new ApiError(
    res.status,
    problem?.code,
    problem?.requestId,
    problem?.detail ? withFieldLabels(problem.detail) : "잠시 뒤 다시 시도해 주세요",
  );
}

export function getProducts(categoryId?: number): Promise<Product[]> {
  const query = categoryId ? `?categoryId=${categoryId}` : "";
  return request<Product[]>(`/api/products${query}`);
}

export function getProduct(id: number): Promise<Product> {
  return request<Product>(`/api/products/${id}`);
}

export function signUp(input: {
  loginId: string;
  email: string;
  password: string;
  name: string;
}): Promise<void> {
  return request<void>("/api/users", { method: "POST", body: input });
}

export function checkLoginId(loginId: string): Promise<{ available: boolean }> {
  return request<{ available: boolean }>(
    `/api/users/login-id-check?loginId=${encodeURIComponent(loginId)}`,
  );
}

export function login(loginId: string, password: string): Promise<TokenResponse> {
  return request<TokenResponse>("/api/auth/login", {
    method: "POST",
    body: { loginId, password },
  });
}

export function getMe(): Promise<User> {
  return request<User>("/api/users/me", { auth: true });
}

export function resendVerification(email: string): Promise<void> {
  return request<void>("/api/auth/email-verification", { method: "POST", body: { email } });
}

export function confirmVerification(token: string): Promise<void> {
  return request<void>("/api/auth/email-verification/confirm", {
    method: "POST",
    body: { token },
  });
}

export function findLoginId(email: string): Promise<void> {
  return request<void>("/api/auth/login-id/find", { method: "POST", body: { email } });
}

export function requestPasswordReset(email: string): Promise<void> {
  return request<void>("/api/auth/password-reset", { method: "POST", body: { email } });
}

export function resetPassword(token: string, newPassword: string): Promise<void> {
  return request<void>("/api/auth/password-reset/confirm", {
    method: "POST",
    body: { token, newPassword },
  });
}

export function changeName(name: string): Promise<void> {
  return request<void>("/api/users/me", { method: "PATCH", body: { name }, auth: true });
}

export function changePassword(currentPassword: string, newPassword: string): Promise<void> {
  return request<void>("/api/users/me/password", {
    method: "PATCH",
    body: { currentPassword, newPassword },
    auth: true,
  });
}

export function withdraw(password: string): Promise<void> {
  return request<void>("/api/users/me", { method: "DELETE", body: { password }, auth: true });
}

// 저장한 기본 배송지. 없으면 undefined
export function getAddress(): Promise<Address | undefined> {
  return request<Address | undefined>("/api/users/me/address", { auth: true });
}

export function saveAddress(input: Address): Promise<void> {
  return request<void>("/api/users/me/address", { method: "PUT", body: input, auth: true });
}

export function deleteAddress(): Promise<void> {
  return request<void>("/api/users/me/address", { method: "DELETE", auth: true });
}

export function getCart(): Promise<Cart> {
  return request<Cart>("/api/cart", { auth: true });
}

export function addCartItem(productId: number, quantity: number): Promise<void> {
  return request<void>("/api/cart/items", {
    method: "POST",
    body: { productId, quantity },
    auth: true,
  });
}

export function changeCartQuantity(itemId: number, quantity: number): Promise<void> {
  return request<void>(`/api/cart/items/${itemId}`, {
    method: "PATCH",
    body: { quantity },
    auth: true,
  });
}

export function removeCartItem(itemId: number): Promise<void> {
  return request<void>(`/api/cart/items/${itemId}`, { method: "DELETE", auth: true });
}

export function placeOrder(input: PlaceOrderInput): Promise<PlaceOrderResult> {
  return request("/api/orders", { method: "POST", body: input, auth: true });
}

export function getOrders(): Promise<Order[]> {
  return request<Order[]>("/api/orders", { auth: true });
}

export function getOrder(orderNo: string): Promise<Order> {
  return request<Order>(`/api/orders/${orderNo}`, { auth: true });
}

export function cancelOrder(orderNo: string): Promise<void> {
  return request<void>(`/api/orders/${orderNo}/cancel`, { method: "POST", auth: true });
}

// 대행사 승인을 걸고 주문을 확정한다. approvalToken 은 결제창이 돌려준 값
export function confirmPayment(
  orderNo: string,
  approvalToken?: string,
): Promise<ConfirmPaymentResult> {
  return request("/api/payments/confirm", {
    method: "POST",
    body: { orderNo, approvalToken },
    auth: true,
  });
}

// 승인 요청의 오류 안내. 응답이 없거나 서버 오류면 승인됐는지 알 수 없음
export function confirmErrorMessage(e: unknown): string {
  return e instanceof ApiError && e.status < 500
    ? e.message
    : "결제 결과를 확인하지 못했습니다. 주문 내역에서 결제 상태를 확인해 주세요";
}

// 아래 셋은 가짜 게이트웨이 스위치다. 로컬에서만 열려 있다
export function setFakeOutcome(outcome: FakeOutcome): Promise<void> {
  return request<void>(`/api/admin/fake-gateway/outcome?outcome=${outcome}`, { method: "POST" });
}

export function setFakeAmount(amount: number): Promise<void> {
  return request<void>(`/api/admin/fake-gateway/amount?amount=${amount}`, { method: "POST" });
}

export function resetFakeGateway(): Promise<void> {
  return request<void>("/api/admin/fake-gateway/reset", { method: "POST" });
}

// 관리자 API. 서버가 ADMIN 권한을 확인한다

export type AdminProduct = {
  id: number;
  categoryId: number;
  categoryName: string;
  name: string;
  price: number;
  status: ProductStatus;
  thumbnailUrl: string | null;
  stock: number;
  reservedStock: number;
};

export type Category = {
  id: number;
  name: string;
};

export type ProductInput = {
  categoryId: number;
  name: string;
  price: number;
  thumbnailUrl: string | null;
};

export type AdminOrder = {
  orderNo: string;
  status: OrderStatus;
  loginId: string | null;
  receiver: string;
  totalAmount: number;
  createdAt: string;
  paidAt: string | null;
  shippedAt: string | null;
  closedAt: string | null;
};

export type AdminOrderDetail = {
  order: AdminOrder;
  items: OrderItem[];
  // 배송에 쓰라고 가리지 않은 값이 온다
  phone: string;
  zipcode: string;
  addr1: string;
  addr2: string | null;
  method: string | null;
};

export function getAdminProducts(): Promise<AdminProduct[]> {
  return request<AdminProduct[]>("/api/admin/products", { auth: true });
}

export function getCategories(): Promise<Category[]> {
  return request<Category[]>("/api/admin/categories", { auth: true });
}

export function createProduct(input: ProductInput & { stock: number }): Promise<AdminProduct> {
  return request("/api/admin/products", { method: "POST", body: input, auth: true });
}

export function editProduct(id: number, input: ProductInput): Promise<AdminProduct> {
  return request(`/api/admin/products/${id}`, { method: "PATCH", body: input, auth: true });
}

export function changeStock(id: number, stock: number): Promise<AdminProduct> {
  return request(`/api/admin/products/${id}/stock`, {
    method: "PATCH",
    body: { stock },
    auth: true,
  });
}

export function changeProductStatus(id: number, status: ProductStatus): Promise<AdminProduct> {
  return request(`/api/admin/products/${id}/status`, {
    method: "PATCH",
    body: { status },
    auth: true,
  });
}

export function deleteProduct(id: number): Promise<void> {
  return request<void>(`/api/admin/products/${id}`, { method: "DELETE", auth: true });
}

export function getAdminOrders(): Promise<AdminOrder[]> {
  return request<AdminOrder[]>("/api/admin/orders", { auth: true });
}

// 스케줄러가 끝내지 못한 주문
export type AdminAttention = {
  orderNo: string;
  reason: "PAYMENT_UNKNOWN" | "SAGA_STOPPED";
  since: string;
};

export function getAdminAttention(): Promise<AdminAttention[]> {
  return request<AdminAttention[]>("/api/admin/attention", { auth: true });
}

export function closeAttention(orderNo: string): Promise<void> {
  return request<void>(`/api/admin/attention/${orderNo}/close`, { method: "POST", auth: true });
}

export function getAdminOrder(orderNo: string): Promise<AdminOrderDetail> {
  return request<AdminOrderDetail>(`/api/admin/orders/${orderNo}`, { auth: true });
}

export function shipOrder(orderNo: string): Promise<AdminOrder> {
  return request(`/api/admin/orders/${orderNo}/ship`, { method: "PATCH", auth: true });
}

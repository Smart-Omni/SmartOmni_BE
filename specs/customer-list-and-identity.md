# Danh sách, chi tiết khách hàng và cơ chế định danh khách hàng

> Trạng thái: **Đang code** · Ngày: 2026-12-10
> Phạm vi: `SmartOmni_Platform` (BE + migration), `SmartOmni_FE`
> Liên quan: [customer-global-account.md](customer-global-account.md), [customer-loyalty-tiers.md](customer-loyalty-tiers.md)

## Tóm tắt

**Mục tiêu:** biến người mua ẩn danh trên Shopee/TikTok thành khách hàng của riêng shop, để shop biết họ là ai và bớt phụ thuộc vào sàn.

1. **Màn "Khách hàng" cho tenant admin và manager**
   - Danh sách khách đã tích điểm: mã thành viên, tên, email, SĐT, điểm, hạng, số đơn, tổng chi tiêu. Có ô tìm kiếm.
   - Chi tiết: hồ sơ khách, các đơn đã tích điểm trên từng sàn, voucher đã nhận.
2. **Cơ chế định danh khách hàng**
   - Xác minh email bằng OTP, bắt buộc trước khi tích điểm hoặc đổi voucher, kể cả với khách cũ.
   - Mã thành viên dạng chữ, riêng theo từng shop.
   - Khách đồng ý chia sẻ thì shop thấy đủ SĐT và email, chưa đồng ý thì bị che.
3. **Thẻ QR trên gói hàng:** khách quét, đăng ký, xác minh email, nhập mã đơn để nhận điểm, rồi xuất hiện trong danh sách của shop.

**Không làm lần này:** OTP qua SMS/Zalo, app mobile, QR mã thành viên.

---

## Bối cảnh

Nhận xét cần đáp ứng: "Bổ sung danh sách, chi tiết khách hàng và cơ chế định danh khách hàng".

- Tenant admin và manager chưa có màn xem khách. Màn yêu cầu voucher chỉ hiện `customerId`.
- Khách mua trên sàn không phải là khách của shop: sàn giữ thông tin, SĐT Shopee được lưu ở dạng che (`ShopeePiiMasker`). Shop muốn giảm lệ thuộc sàn phải có định danh riêng.
- Định danh hiện tại yếu: email và SĐT do khách tự khai, không xác minh.

Kết quả mong muốn: biến người mua ẩn danh trên sàn thành khách có định danh của shop, và shop xem được hồ sơ của họ.

```
Gói hàng có thẻ QR → trang đăng ký của shop → xác minh email bằng OTP
→ nhập mã đơn sàn → nhận điểm, đơn sàn gắn với khách → shop thấy khách trong danh sách
```

## Cơ chế định danh (đã chốt)

| Lớp | Cách làm | Vai trò |
|---|---|---|
| Định danh gốc | `users.id`, email duy nhất toàn hệ thống, **xác minh bằng OTP** | Chứng minh khách là thật |
| Định danh tại shop | **Mã thành viên** riêng theo từng shop, chỉ dạng chữ (không QR) | Khách đọc hoặc đưa mã cho shop tra cứu |
| Thông tin liên hệ | SĐT chuẩn hóa dạng `+84…`, ghi rõ "tự khai" | Liên hệ, tìm kiếm; không dùng để xác thực |
| Liên kết với sàn | Đơn Shopee/TikTok khách đã claim (`loyalty_claims → orders`) | Gom lịch sử mua nhiều sàn về một khách |
| Quyền riêng tư | Khách **đồng ý chia sẻ theo từng shop**, rút lại được | Chưa đồng ý thì SĐT/email bị che |

## Backend (`SmartOmni_Platform`, nhánh mới từ `develop`)

### 1. Migration `V39__customer_identity.sql`
- `users.email_verified_at timestamptz NULL`. Khách cũ để NULL, phải xác minh trước lần claim tiếp theo.
- `customer_shop_memberships`:
  - `member_code varchar NOT NULL`, mặc định sinh ngẫu nhiên từ `gen_random_uuid()` (tự điền cho dòng cũ), `UNIQUE (tenant_id, member_code)`.
  - `contact_consent_at timestamptz NULL`, kèm `GRANT UPDATE (contact_consent_at)`.
- Không cần policy RLS mới: shop đã đọc được khách của mình qua `customer_member_read` (V37).
- Sửa `CustomerMembershipRepository.join` thành `ON CONFLICT (tenant_id, customer_id)`, để trùng `member_code` không bị bỏ qua âm thầm.

### 2. Auth-service: xác minh email
- `POST /api/v1/users/me/email-verification` gửi mã, `POST .../email-verification/confirm` nhận `{ code }`. Path này đã được route, và token chưa chọn shop cũng gọi được.
- OTP 6 số, lưu dạng băm trong Redis: hết hạn 10 phút, sai tối đa 5 lần, gửi lại sau 60 giây, tối đa 5 lần/giờ.
- Thêm hàm gửi mã vào `EmailService`/`EmailServiceImpl` (dùng lại SMTP Gmail).
- `UserProfileResponse` thêm `emailVerified`. Chuẩn hóa SĐT của CUSTOMER khi đăng ký và sửa hồ sơ.

### 3. Order-service: khách hàng
- Chặn `POST /loyalty/claims` và `/me/reward-requests` khi email chưa xác minh: 403 `EMAIL_NOT_VERIFIED`. Kiểm tra cạnh `LoyaltyCustomerService.isActiveShopCustomer`.
- `PUT /api/v1/loyalty/me/consent { granted }`; `GET /loyalty/me` trả thêm `memberCode`, `contactConsent`.
- `LoyaltyMemberService` mới, thêm endpoint vào `LoyaltyController` cho `TENANT_ADMIN`, `MANAGER`, `ADMIN`:
  - `GET /api/v1/loyalty/customers?q=&earned=true&page=&size=`: mã thành viên, họ tên, email, SĐT, đã xác minh, điểm, hạng, số đơn, tổng chi tiêu, lần tích điểm cuối. Mặc định chỉ khách **đã tích điểm**; `earned=false` lấy mọi thành viên.
  - `GET /api/v1/loyalty/customers/{id}`: thông tin trên, ngày tham gia, các đơn đã tích điểm (sàn, mã đơn, số tiền, điểm, ngày), voucher, chi tiêu theo sàn. Khách không thuộc shop trả 404.
- Mọi truy vấn lọc rõ `tenant_id`, ngoài RLS. Hạng dùng lại logic của `LoyaltyCustomerService.getMyProfile`/`LoyaltyTierService`.
- **Che dữ liệu ở server** khi chưa đồng ý (`l***@gmail.com`, `+84****123`). Ô tìm kiếm không khớp email/SĐT của khách đó, để không dò ngược được.

## Frontend (`SmartOmni_FE`, nhánh mới từ `develop`)

1. **Màn khách hàng** `features/integration/ApiMerchantCustomers.jsx`, route `/merchant/customers`, cho cả tenant admin và manager. Thêm vào nhóm loyalty trong `ApiPortal.jsx`.
   - Dùng lại `VoucherWorkspace`, `VoucherToolbar`, `WorkspaceFilter`, `useApiResource` theo mẫu `MerchantVoucherRequests.jsx`. Phân trang và tìm kiếm ở server.
   - Thẻ số liệu: tổng thành viên, đã tích điểm, đã đồng ý chia sẻ.
   - Chi tiết mở qua `?customer=<id>`: hồ sơ, đơn đã tích điểm, voucher.
2. **Thẻ QR đóng gói**: nút "In thẻ QR" mở bản in có tên shop, lời mời tích điểm và QR tới trang đăng ký khách trên subdomain shop. Dùng thư viện `qrcode` có sẵn và `services/api/host.js`.
3. **Phía khách**: `ApiRegisterCustomer.jsx` thêm ô đồng ý chia sẻ (không tick sẵn, không bắt buộc). `ApiCustomerLoyalty.jsx` thêm mã thành viên dạng chữ, hộp nhập OTP khi gặp `EMAIL_NOT_VERIFIED`, và công tắc đồng ý.
4. i18n `vi`/`en`; hàm API trong `services/api/loyalty.js`, `users.js`.

## Phase và commit

Mỗi phase xong, test đạt thì commit một lần. Nhánh BE `feature/order-customer-identity`, FE `feature/loyalty-customer-list`, đều tách từ `develop`.

| Phase | Repo | Nội dung | Commit |
|---|---|---|---|
| 0 | BE | Spec này | `docs(specs): plan customer list and identity` |
| 1 | BE | V39, entity, kiểm tra schema | `feat(db): add email verification, member code and contact consent` |
| 2 | BE | OTP email, chuẩn hóa SĐT, bỏ khách khỏi `GET /users` | `feat(auth): verify customer email with otp` |
| 3 | BE | Chặn claim khi chưa xác minh, đồng ý chia sẻ, API khách hàng | `feat(order): customer list, detail and contact consent` |
| 4 | FE | Màn khách hàng, thẻ QR gói hàng | `feat(loyalty): merchant customer list and package qr card` |
| 5 | FE | OTP, mã thành viên, đồng ý chia sẻ | `feat(loyalty): customer email verification and consent` |

`GET /api/v1/users` đang trả đủ email/SĐT khách cho tenant admin, làm mất tác dụng của việc che dữ liệu. Phase 2 bỏ khách khỏi danh sách này với người gọi thuộc shop; màn "Khách hàng" thay thế. Super admin không đổi.

Phase 5 gọi `PUT /loyalty/me/consent` ngay sau khi đăng ký nếu khách tick đồng ý.

## Thứ tự deploy và ngoài phạm vi

PR BE trước, PR FE sau, lên sát nhau: BE lên trước thì khách chưa có ô nhập OTP sẽ không claim được.

Ngoài phạm vi: OTP qua SMS/Zalo, app mobile, gộp tài khoản. Mobile cần bổ sung màn OTP, nếu không khách mobile sẽ bị chặn claim.
Hướng mở rộng khi trình bày: lưu mã người mua của sàn (Shopee `buyer_user_id`) để tự nhận ra khách ở đơn sau.

Hạn chế còn lại: claim chưa kiểm tra người nhập mã có đúng là người mua không (quyết định cũ ở `specs/customer-loyalty-tiers.md`).

## Kiểm tra

- Đọc lại quy tắc local/live trước khi sửa. Không thêm biến env hay prefix nginx; xác nhận chưa nhánh nào dùng số V39.
- BE: `mvn -pl smartomni-service-auth,smartomni-service-order,smartomni-migration-tests -am test`. Test cần có: OTP đúng/sai/hết hạn/quá lượt; claim khi chưa xác minh; che dữ liệu và tìm kiếm khi chưa đồng ý; shop A không thấy khách shop B; customer gọi `/customers` bị 403; migration trên dữ liệu cũ.
- FE: `npm run lint`, `npm run test:api` (thêm spec cho màn khách hàng, OTP), `VITE_BASE_DOMAIN=smartomni.ap.vn npm run build`.
- Thủ công ở local Docker: quét QR → đăng ký → OTP → claim đơn → đăng nhập tenant admin rồi manager, thấy khách trong danh sách và chi tiết; tắt đồng ý thì SĐT/email bị che.

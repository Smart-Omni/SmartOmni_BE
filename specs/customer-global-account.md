# Kế hoạch: Tài khoản khách hàng dùng chung mọi shop

> Trạng thái: **Đã code BE (PR 1) và FE web (PR 2), chưa commit, chưa test thủ công ở local Docker** · Ngày: 2026-12-03
> - BE: branch `feature/auth-customer-global-account` (`SmartOmni_Platform`). V37, auth, common, order kèm test; `mvn -pl smartomni-migration-tests -am test` đạt.
> - FE: branch `feature/auth-customer-global-account` (`SmartOmni_FE`, tách từ `develop`). Build prod đạt.
> - Bổ sung ngoài kế hoạch: shop không tạo/sửa/khóa được tài khoản khách (`CUSTOMER_GLOBAL_ACCOUNT`, `CUSTOMER_SELF_REGISTER`); màn quản lý user hiển thị khách ở chế độ chỉ xem; policy đọc `tenants` cho khách theo membership; `StaffInvitationServiceImpl` dùng chung kho refresh token (trước đây ghi nhầm prefix `auth:refresh:` nên refresh token cấp khi chấp nhận lời mời không dùng được).
> Phạm vi: `SmartOmni_Platform` (BE + migration), `SmartOmni_FE`. Mobile tách riêng: [customer-global-account-mobile.md](customer-global-account-mobile.md)
> Quyết định (2026-12-03):
> - Chọn tài khoản khách dùng chung mọi shop, không dùng phương án mỗi shop một tài khoản.
> - Đây là thay đổi **một chiều**: không có kế hoạch quay về mô hình "khách thuộc một shop".

## 1. Mục tiêu

- Một khách (role `CUSTOMER`) có **một tài khoản duy nhất** theo email, không thuộc shop nào.
- Khách đăng nhập được ở **subdomain của bất kỳ shop nào** (web) hoặc chọn shop bất kỳ (mobile).
- Thứ duy nhất gắn với shop là **dữ liệu loyalty**: điểm, claim, ledger, yêu cầu đổi thưởng, voucher, thông báo.
- Nhân viên (`TENANT_ADMIN`, `ADMIN`, `MANAGER`) **giữ nguyên** mô hình gắn cứng một tenant.

## 2. Hiện trạng (vì sao chưa làm được)

| Chỗ | Hành vi hiện tại | File |
|---|---|---|
| Đăng ký | Customer được gán `users.tenant_id` theo subdomain hoặc `tenantId` | `AuthServiceImpl.java:88-138` |
| Đăng nhập | `user.tenantId ≠ tenant của subdomain` thì trả `INVALID_TENANT` | `AuthServiceImpl.java:222-226`, `238-242` |
| JWT | `tenant_id` trong token lấy từ `user.getTenantId()` | `AuthServiceImpl.java:265`, `333` |
| Refresh | Dựng lại tenant từ `user.getTenantId()` | `AuthServiceImpl.java:318-333` |
| Phân giải shop khi login | `/api/v1/auth/**` **bỏ qua** `SubdomainContextFilter` (`PublicEndpointPaths.isBypassedForTenantFilters`), và FE `login()` **không gửi** `subdomain` (`SmartOmni_FE/src/services/api/auth.js:11`). Kết quả: lúc login và refresh, BE không biết khách đang ở shop nào, tenant chỉ đến từ `user.tenantId`. Riêng **register** thì `AuthController` đã tự lấy subdomain từ host (`AuthController.java:54-67`) | `PublicEndpointPaths.java:22-50` |
| Refresh token | **Một refresh token cho mỗi user** (`REDIS_PREFIX_USER_REFRESH + userId`): đăng nhập shop B sẽ thu hồi phiên shop A | `AuthServiceImpl.java:430-446` |
| FK loyalty | `(tenant_id, customer_id) → users(tenant_id, id)` trên 6 bảng | `V23` |
| Trigger claim | Yêu cầu `u.tenant_id = NEW.tenant_id` | `V23` `loyalty_check_claim_eligibility()` |
| RLS `users` | `tenant_isolation`: `tenant_id = app_current_tenant_id()`, kèm **FORCE RLS**. Dòng có `tenant_id NULL` bị ẩn trong mọi request có tenant | `V5:72-77` |
| Java loyalty | `SELECT role FROM users WHERE tenant_id = ? AND id = ?` | `LoyaltyCustomerService.java:52`, `LoyaltyRewardService.java:66` |
| Mobile | Đã có UI nhiều shop (C-00: `CustomerShopsScreen`, `myShopsProvider`), nhưng **đang chạy mock**: BE chưa có API | `SmartOmni_Mobile/lib/features/customer_shop/*`, `docs/API_CONTRACT.md` mục 3 (L6) |

Những phần **không cần đổi**:
- Các bảng loyalty đã có cột `tenant_id`, và RLS của chúng (`tenant_id = app_current_tenant_id()`) vẫn đúng nếu `app.tenant_id` là shop đang truy cập.
- `uq_users_tenant_id (tenant_id, id)` vô hại khi `tenant_id` NULL, nên giữ lại.
- `hasCurrentAccess` / `UserAccessState` đọc Redis theo `userId`, không phụ thuộc tenant.
- Nginx đã ghi đè `X-Tenant-Subdomain` bằng `$subdomain` và xóa `X-Tenant-Id` (`nginx/default.conf:24-27`), nên client không giả mạo tenant được qua header.

## 3. Quyết định thiết kế

### 3.1 Token theo phiên shop (khuyến nghị)

JWT của customer mang `tenant_id` và `subdomain` của **shop đang truy cập**, không phải của user.

- Phù hợp quy tắc "tenant lấy từ JWT/subdomain, không tin header client".
- Giữ nguyên các cơ chế đang dựa vào tenant trong JWT: GUC RLS (`RlsJpaDialect`), kiểm tra khóa tenant trong `JwtAuthenticationFilter`, `LoyaltyController.requireTenantId()`.
- Web: `localStorage` tách theo origin, nên mỗi subdomain vốn đã cần một phiên riêng. Khách đăng nhập lại bằng cùng email và mật khẩu.
- Mobile: có endpoint **switch-shop** cấp lại token cho shop khác, không cần nhập lại mật khẩu.

Phương án loại bỏ: token không có tenant, tenant lấy từ subdomain ở mỗi request. Mobile không có subdomain, nên sẽ phải tin header client. Kiểm tra khóa tenant cũng bị bỏ qua.

### 3.2 Bảng thành viên `customer_shop_memberships`

Bảng `(tenant_id, customer_id, joined_at)` ghi nhận "khách đã từng vào shop này". Đây **không phải ràng buộc**: bản ghi tự tạo khi khách đăng nhập hoặc switch sang shop. Bảng phục vụ:
- FK cho các bảng loyalty: điểm chỉ tồn tại cho cặp (shop, khách) hợp lệ.
- Shop admin xem danh sách khách của mình (hiện đang lọc theo `users.tenant_id`, sẽ rỗng sau migration).
- API mobile `GET` danh sách shop của khách.
- Điều kiện hiển thị dòng `users` của khách dưới RLS (mục 4.1, bước 4).

## 4. Các bước triển khai

### 4.1 DB: migration `V37__customer_global_account.sql`

Không sửa migration đã apply. Chạy với `SET LOCAL app.user_role = 'super_admin';` và theo đúng thứ tự:

1. **Tạo `customer_shop_memberships`**
   ```sql
   CREATE TABLE customer_shop_memberships (
     tenant_id   bigint NOT NULL REFERENCES tenants(id),
     customer_id bigint NOT NULL REFERENCES users(id),
     joined_at   timestamptz NOT NULL DEFAULT now(),
     PRIMARY KEY (tenant_id, customer_id)
   );
   CREATE INDEX idx_csm_customer ON customer_shop_memberships (customer_id);
   ```
   Bật ENABLE và FORCE RLS, thêm policy `tenant_isolation` giống các bảng loyalty. Thêm policy để khách đọc **các membership của chính mình** qua `app.auth_user_id`, phục vụ API danh sách shop. GRANT `SELECT, INSERT` cho `smartomni_app`.
2. **Backfill membership**:
   - từ `users WHERE role = 'customer' AND tenant_id IS NOT NULL`;
   - `UNION` cặp `(tenant_id, customer_id)` có trong 6 bảng loyalty, phòng dữ liệu lệch;
   - `ON CONFLICT DO NOTHING`.
3. **Đổi FK của 6 bảng** `loyalty_claims`, `loyalty_point_accounts`, `loyalty_voucher_issuances`, `loyalty_point_ledger`, `loyalty_reward_requests`, `loyalty_notification_events`:
   `DROP CONSTRAINT fk_..._customer`, rồi `ADD FOREIGN KEY (tenant_id, customer_id) REFERENCES customer_shop_memberships (tenant_id, customer_id)`.
   Trước khi viết, grep lại `REFERENCES users (tenant_id, id)` trên toàn bộ migration để không sót bảng. Hiện chỉ có trong V23.
4. **RLS `users`**: thêm policy chỉ cho đọc
   ```sql
   CREATE POLICY customer_member_read ON users FOR SELECT USING (
     role = 'customer' AND tenant_id IS NULL AND EXISTS (
       SELECT 1 FROM customer_shop_memberships m
        WHERE m.customer_id = users.id AND m.tenant_id = app_current_tenant_id()));
   ```
   Policy này không tham chiếu ngược `users`, nên không đệ quy. Kết quả: shop chỉ thấy khách đã là thành viên của mình. Không mở quyền UPDATE.
5. **Sửa trigger `loyalty_check_claim_eligibility()`**: bỏ `u.tenant_id = NEW.tenant_id`, chỉ giữ `u.id = NEW.customer_id AND role = 'customer' AND status = 'active'`. Dòng user đọc được nhờ policy ở bước 4. Lưu ý trigger BEFORE INSERT chạy **trước** khi FK được kiểm tra, nên FK không bảo đảm membership có sẵn. Bảo đảm đến từ việc login/switch-shop luôn tạo membership, cộng với phép join membership trong Java (mục 4.4.1). Nếu thiếu membership, trigger không thấy dòng user và từ chối claim, tức là fail-closed.
   Lưu ý: `users` có **FORCE RLS**, nên `SECURITY DEFINER` không vượt được RLS. Phải dựa vào policy, không dựa vào owner.
   Rà các function khác có `FROM users u` kèm điều kiện tenant (V8, V29). Các hàm đó hiện dành cho staff hoặc campaign, nên giữ nguyên.
6. **Chuyển khách hiện có thành tài khoản toàn cục**: `UPDATE users SET tenant_id = NULL WHERE role = 'customer';`.
   Email đã UNIQUE toàn hệ thống, nên **không cần gộp tài khoản**.
7. Cập nhật `scripts/db/verify-schema.sql` và `smartomni-migration-tests` (`DatabaseMigrationTest`): thêm assert cho bảng mới, FK mới, policy mới.

### 4.2 Auth service

0. **Xác định shop đích cho login, register, refresh, switch-shop.** Hiện tại BE không nhận được thông tin này (xem bảng mục 2). Thứ tự ưu tiên:
   1. header `X-Tenant-Subdomain`: tin được vì nginx luôn ghi đè bằng `$subdomain` lấy từ host;
   2. `subdomain` trong body: FE gửi từ `tenantSubdomainFromHost()`, dùng khi chạy local không qua nginx và cho mobile;
   3. `tenantId` trong body.

   Đọc header trực tiếp trong `AuthController` hoặc `AuthServiceImpl` bằng `SubdomainContextFilter.extractSubdomain(request)` / `parseSubdomainFromHost`, **không** bỏ auth path khỏi danh sách bypass vì sẽ ảnh hưởng onboarding. Với staff, kết quả vẫn được đối chiếu với `user.tenantId` như hiện tại, nên giá trị client gửi không mở thêm quyền.
1. **Đăng ký** (`register`, role CUSTOMER):
   - Luôn lưu `tenant_id = NULL`.
   - Nếu có subdomain hoặc `tenantId`: kiểm tra shop tồn tại và chưa khóa, tạo membership, cấp token cho shop đó.
   - Nếu không có (mobile đăng ký trần): cấp token **không có tenant**. Khách chỉ gọi được API hồ sơ và danh sách shop cho tới khi chọn shop.
   - Email đã tồn tại vẫn trả `EMAIL_ALREADY_EXISTS`. FE/mobile hiển thị "Email đã có tài khoản SmartOmni, hãy đăng nhập". Không tự đăng nhập, để tránh dò tài khoản.
2. **Đăng nhập**:
   - Customer: bỏ so `user.tenantId`, đã có sẵn vì nhánh kiểm tra bị bỏ qua khi `tenantId` NULL. Shop đích lấy từ subdomain hoặc `request.tenantId`; kiểm tra khóa; upsert membership.
   - `generateToken(..., resolvedTenantId, resolvedSubdomain, ...)` dùng **tenant đã phân giải**, không dùng `user.getTenantId()`.
   - `UserInfo.tenantId` trả về tenant của phiên.
   - Staff giữ nguyên logic hiện tại.
3. **Refresh token gắn phiên shop**:
   - Giá trị Redis đổi từ `userId` sang `userId:tenantId` (tenant rỗng nếu không có).
   - **Token cũ** (giá trị chỉ có `userId`, phát hành trước V37): chọn tenant theo thứ tự (a) shop của request theo bước 0; (b) nếu khách có **đúng một** membership thì dùng membership đó; (c) nếu không được thì cấp token không tenant. Sau backfill, mọi khách hiện có đều có đúng một membership, nên phiên cũ chuyển tiếp mà không bị đăng xuất.
   - Key danh sách theo user đổi thành `REDIS_PREFIX_USER_REFRESH + userId + ":" + tenantId` cho customer, để **đăng nhập shop B không thu hồi phiên shop A**. Staff giữ một phiên như cũ.
   - `refreshToken()`: lấy tenant từ giá trị Redis; kiểm tra lại khóa tenant và membership.
   - `logout`, đổi mật khẩu, `revokeAll`: xóa **mọi** refresh token của user. Dùng pattern key, hoặc thêm một Redis set `auth:user_refresh_set:<userId>`.
4. **Endpoint mới `POST /api/v1/auth/switch-shop`** `{ subdomain }`: chỉ cho `ROLE_CUSTOMER` có access token hợp lệ.
   - Kiểm tra shop tồn tại và chưa khóa, upsert membership.
   - Trả `AuthResponse` mới (access và refresh) cho shop đó.
   - Dùng cho mobile khi "tham gia" hoặc "chuyển" shop.
   - Đường dẫn nằm dưới `/api/v1/auth/**`, đã được route, nên không cần thêm prefix nginx.
5. `evictTenantSessions`: không cần đổi. Khách toàn cục không bị liệt kê theo tenant, nhưng token của họ mang tenant bị khóa và bị chặn bởi cờ Redis `auth:tenant_locked:<id>` trong `JwtAuthenticationFilter`.
6. `UserServiceImpl` (danh sách user của tenant, khoảng dòng 190): khi lọc role CUSTOMER thì join `customer_shop_memberships` thay vì `users.tenant_id`. Cần kiểm tra màn quản lý khách trên FE admin.
   Đã grep `smartomni-service-tenant`, `-ai`, `-jobs` và các repository JPA: chưa thấy chỗ nào khác đếm hoặc liệt kê khách theo `users.tenant_id`. `UserRepository.findByTenantId` chỉ dùng trong `evictTenantSessions` (xem bước 5 ở trên). Grep lại trước khi merge.

### 4.3 Common / bảo mật

1. `JwtAuthenticationFilter`: với `ROLE_CUSTOMER`, nếu request có subdomain (do `SubdomainContextFilter` phân giải từ host) **khác** `subdomain` trong JWT thì trả 401 `TENANT_MISMATCH`, để FE buộc đăng nhập lại ở shop đó.
   Hiện JWT ghi đè tenant đã phân giải từ host, nên an toàn, nhưng sẽ hiển thị nhầm dữ liệu shop khác.
2. Customer token không có tenant (sau đăng ký trần): chặn tất cả API dữ liệu tenant, tương tự cách đang chặn `MANAGER_NO_TENANT`. Chỉ cho `/api/v1/auth/**`, `/api/v1/users/me` và API danh sách shop.

### 4.4 Order service (loyalty)

1. `LoyaltyCustomerService.java:52` và `LoyaltyRewardService.java:66` đổi thành
   `SELECT u.role::text FROM users u JOIN customer_shop_memberships m ON m.customer_id = u.id AND m.tenant_id = ? WHERE u.id = ? AND u.status = 'active'`.
   Khách chưa là thành viên shop thì 403.
2. **API mới `GET /api/v1/loyalty/me/shops`**: danh sách shop của khách `[{ tenantId, subdomain, name, logoUrl, tier, points }]`.
   - Đây là truy vấn **liên tenant**: đọc membership theo `customer_id`, nên cần policy "đọc membership của chính mình" ở mục 4.1 bước 1, set `app.auth_user_id`, và join `loyalty_point_accounts` của từng tenant.
   - `loyalty_point_accounts` đang bị RLS theo tenant. Có hai cách: thêm policy đọc theo `customer_id = app.auth_user_id`, hoặc tính điểm bằng truy vấn với GUC super_admin **giới hạn chặt** theo `customer_id`. Khuyến nghị cách thứ nhất.
   - Đặt dưới `/api/v1/loyalty/**` (đã route) để không phải thêm prefix vào `nginx/default.conf` và `deploy/nginx-smartomni.ap.vn.conf`.
3. Tests: cập nhật `LoyaltyCustomerServiceTest`, thêm test "khách shop A claim ở shop B", và test "khách chưa membership → 403".

### 4.5 Frontend web (`SmartOmni_FE`)

0. `services/api/auth.js`: `login()` và `register()` gửi kèm `subdomain: tenantSubdomainFromHost(location.hostname)` khi đang ở subdomain shop.
1. `ApiRegisterCustomer.jsx`: bỏ bắt buộc mã shop khi đang ở subdomain. Bắt lỗi `EMAIL_ALREADY_EXISTS` và gợi ý đăng nhập.
2. Trang đăng nhập trên subdomain: thêm i18n cho `TENANT_MISMATCH` và `TENANT_LOCKED` (`locales/vi|en/auth.js`). Bỏ thông điệp "Tài khoản không thuộc cửa hàng" với customer.
3. Admin: màn danh sách khách (nếu có) dùng dữ liệu theo membership.
4. Trước PR: `VITE_BASE_DOMAIN=smartomni.ap.vn npm run build`.

### 4.6 Mobile (`SmartOmni_Mobile`)

**Ngoài phạm vi kế hoạch này.** Phần mobile làm riêng, chi tiết trong [customer-global-account-mobile.md](customer-global-account-mobile.md).

BE (PR 1) phải cung cấp đủ những gì mobile cần:
- `POST /api/v1/auth/switch-shop` trả `AuthResponse`, với lỗi `STORE_NOT_FOUND` / `TENANT_LOCKED`;
- `GET /api/v1/loyalty/me/shops` gọi được với token không có tenant, trả `tenantId, subdomain, name, logoUrl, tier, points`;
- login và register nhận `subdomain` tùy chọn trong body.

### 4.7 FE web: nối API đăng ký Manager

Phần này **độc lập** với tài khoản khách dùng chung: không phụ thuộc V37, có thể làm và merge trước.

> **Trạng thái: đã code** (2026-12-03). Commit `f550694` trên branch `feature/manager-register-api` của `SmartOmni_FE`, đã push lên origin, chưa merge.
> - Đã làm các bước 1–5 bên dưới. Ngoài ra, ở trang `/merchant/invitations` có thêm dòng "đang chờ lời mời" khi chưa có lời mời nào. `ApiPortal` không gọi kiểm tra gói Pro khi manager chưa có shop (tránh lỗi `MANAGER_NO_TENANT`).
> - Bước 7 (build prod): **đạt** (2026-12-03). Lệnh `VITE_BASE_DOMAIN=smartomni.ap.vn npm run build` trên branch này, 2396 module, không lỗi, không cảnh báo.
> - Còn lại: bước 6 (test thủ công).

**Hiện trạng (đã kiểm tra 2026-12-03):**
- **BE đã có, không cần viết thêm.**
  - `POST /api/v1/auth/register` nhận `role: "MANAGER"` (`AuthServiceImpl.resolveSelfRegisterRole`) và tạo MANAGER với `tenant_id = NULL`. Nhánh phân giải shop chỉ chạy cho CUSTOMER.
  - Response là `AuthResponse` đầy đủ token.
  - MANAGER chưa thuộc shop gọi API dữ liệu shop sẽ bị chặn `MANAGER_NO_TENANT` (`JwtAuthenticationFilter`), trừ các path cho phép.
  - Chấp nhận lời mời: `POST /api/v1/users/me/invitations/{id}/accept`, trả token mới có tenant.
- **FE phần sau đăng ký đã có:**
  - `AuthForm.destination()` đưa `TENANT_MANAGER` chưa có `tenantId` tới `/merchant/invitations`.
  - `ApiPortal` cho manager chưa có shop vào `/merchant/invitations` và `/merchant/profile`.
  - `invitationsApi.accept` lưu phiên mới rồi chuyển tới `/merchant/shops`.
- **Chỗ thiếu duy nhất:** ở API mode, route `/auth/register/manager` render `ApiUnavailablePage` (`SmartOmni_FE/src/app/router/index.jsx:31`). `ManagerRegisterPage.jsx` chỉ là form mock: submit xong hiện màn "chờ lời mời" mà không gọi API.

**Việc cần làm (repo `SmartOmni_FE`):**
1. `features/auth/pages/ManagerRegisterPage.jsx`: khi `apiMode`, `submit` gọi
   ```js
   authApi.register({ full_name, email: email.trim().toLowerCase(), password, role: 'MANAGER' })
   ```
   - **Không** gửi `subdomain` hay `tenant_id`.
   - Kiểm tra `password === confirmPassword` và độ dài ≥ 6 ở client, khớp `@Size(min = 6)` của BE.
   - Có `busy` state để chặn submit hai lần.
   - Thành công: `saveApiSession` đã chạy trong `authApi.register`, account sẽ là `TENANT_MANAGER` với `tenantId` null. Chuyển tới `/merchant/invitations` (`replace: true`).
   - Màn "3 bước chờ lời mời" hiện có: chuyển thành thông báo hoặc banner ở trang `/merchant/invitations` khi chưa có lời mời nào, hoặc bỏ đi.
2. Lỗi:
   - `EMAIL_ALREADY_EXISTS` (409): "Email đã có tài khoản, hãy đăng nhập", kèm link `/auth/login` truyền sẵn email qua `state`.
   - Lỗi validate (400): hiện message BE.
   - Lỗi khác: thông báo chung.
   
   Thêm key vào `shared/i18n/locales/vi/auth.js` và `en/auth.js` (nhóm `managerRegister`).
3. Ở API mode, ẩn `GoogleContinue`: BE chưa hỗ trợ đăng nhập Google.
4. `app/router/index.jsx:31`: luôn render `ManagerRegisterPage`, bỏ nhánh `ApiUnavailablePage`.
5. Kiểm tra `RegisterPage.jsx`: lựa chọn `manager` dẫn đúng tới `/auth/register/manager` ở API mode.
6. Kiểm tra thủ công ở local Docker, theo đúng thứ tự:
   1. Đăng ký manager → vào `/merchant/invitations`, không bị lỗi `MANAGER_NO_TENANT` ở trang này.
   2. Đăng nhập bằng tài khoản owner → gửi lời mời tới email manager.
   3. Đăng nhập lại bằng manager → chấp nhận lời mời → vào `/merchant/shops` với tenant của shop.
   4. Đăng ký trùng email → hiện thông báo lỗi đúng.
7. Trước PR: `VITE_BASE_DOMAIN=smartomni.ap.vn npm run build`.

Lưu ý liên quan tài khoản khách dùng chung: email UNIQUE toàn hệ thống, nên email đã dùng cho tài khoản khách thì **không** đăng ký manager được, và ngược lại. Hiện giữ nguyên quy tắc này.

## 5. Thứ tự làm và PR

Tính năng nhiều shop **bật ngay khi deploy**: không dùng feature flag hai giai đoạn, không thêm cột dự phòng `legacy_tenant_id`.

1. PR 1, BE: V37, auth, common, order, kèm tests. Access token cũ vẫn mang đúng tenant cũ nên vẫn dùng được. Refresh token cũ được chuyển tiếp theo quy tắc ở mục 4.2.3, nên không cần thu hồi hàng loạt.
2. PR 2, FE web: gửi `subdomain` khi login/register là **bắt buộc** cho môi trường local không có nginx. Trên prod, header từ nginx đã đủ.
   - Nối API đăng ký Manager (mục 4.7) không phụ thuộc PR 1. Có thể tách thành **PR FE riêng, làm trước**.
3. Mobile: không thuộc kế hoạch này, xem [customer-global-account-mobile.md](customer-global-account-mobile.md). Làm sau khi PR 1 đã deploy.

Checklist trước PR (theo quy tắc local/live): `docker compose config -q` (local và overlay prod), `mvn -B -DskipTests clean package`, chạy migration test, không có biến env mới. Kế hoạch này **không thêm env**.

### 5.1 Vì không quay lại được: test kỹ và sửa tiến

Sau khi V37 chạy trên prod, **không revert PR 1**: code cũ chạy trên dữ liệu mới (`users.tenant_id = NULL`) sẽ làm hỏng login và loyalty của khách. Lỗi phát sinh được xử lý bằng **sửa tiến**: commit fix hoặc migration `V38+`.

Trước khi merge PR 1 vào `main` (CD tự deploy lên VPS), test ở local Docker:
1. Migration test (`smartomni-migration-tests`) chạy V37 trên dữ liệu có sẵn khách, claim, điểm, yêu cầu đổi thưởng.
2. Khách shop A đăng nhập shop B → có membership `(B, khách)` và claim được ở B. Điểm A và B tách biệt.
3. Cô lập dữ liệu: token shop A không đọc được điểm, claim, voucher của shop B. Shop B chỉ thấy khách đã là thành viên của B.
4. Refresh token phát hành trước V37 vẫn refresh được và giữ đúng shop cũ.
5. Staff (`TENANT_ADMIN`, `MANAGER`) đăng nhập và làm việc như cũ, vẫn bị chặn ở shop khác.
6. Khóa shop → khách đang ở shop đó bị chặn (`TENANT_LOCKED`), ở shop khác vẫn dùng bình thường.

Khi deploy lên prod:
1. **Backup DB ngay trước deploy**: `pg_dump` trên VPS, lưu ngoài volume Postgres. Backup này chỉ dùng khi bản thân V37 lỗi giữa chừng. Đã có khách dùng nhiều shop thì không restore nữa.
2. Theo dõi log `smartomni-service-auth` và `smartomni-service-order` trong giờ đầu sau deploy: lỗi `INVALID_TENANT`, `TENANT_MISMATCH`, lỗi FK loyalty.

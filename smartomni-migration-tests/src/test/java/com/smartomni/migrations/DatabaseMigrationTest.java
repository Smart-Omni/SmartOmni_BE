package com.smartomni.migrations;

import com.smartomni.auth.dto.AuthResponse;
import com.smartomni.auth.dto.LoginRequest;
import com.smartomni.auth.service.AuthService;
import com.smartomni.catalog.entity.Product;
import com.smartomni.common.exception.BusinessException;
import com.smartomni.common.persistence.RlsSession;
import com.smartomni.common.security.JwtTokenProvider;
import com.smartomni.common.tenant.SubdomainContextFilter;
import com.smartomni.common.tenant.TenantContext;
import com.smartomni.common.tenant.TenantPlanResolver;
import com.smartomni.common.tenant.TenantProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import com.smartomni.inventory.entity.InventoryOutboxEvent;
import com.smartomni.order.entity.Order;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class DatabaseMigrationTest {

    private static EmbeddedPostgres postgres;
    private static final String TEST_PASSWORD = "temporary-test-password";
    private static final List<String> MIGRATIONS = List.of(
            "V1__create_enums.sql",
            "V2__create_tables.sql",
            "V3__create_foreign_keys_and_indexes.sql",
            "V4__create_rls_functions_and_grants.sql",
            "V5__enable_rls_policies.sql",
            "V6__scope_authentication_and_background_access.sql",
            "V7__create_order_loyalty.sql",
            "V8__loyalty_milestone_rewards.sql",
            "V9__add_user_roles.sql",
            "V10__tiktok_shop_connection.sql",
            "V11__tiktok_catalog_mapping.sql",
            "V12__add_on_hold_to_order_status.sql",
            "V13__add_image_url_to_product_and_order_items.sql",
            "V14__add_return_evidences_and_reject_reason.sql",
            "V15__shopee_connection.sql",
            "V16__add_user_profile_fields.sql");

    @BeforeAll
    static void startPostgres() throws Exception {
        Files.createDirectories(Path.of(System.getProperty("java.io.tmpdir")));
        postgres = EmbeddedPostgres.builder().setPort(0).start();
        try (Connection connection = postgres.getPostgresDatabase().getConnection()) {
            execute(connection, "CREATE ROLE smartomni_migrator LOGIN PASSWORD '" + TEST_PASSWORD
                    + "' NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS");
            execute(connection, "CREATE ROLE smartomni_app LOGIN PASSWORD '" + TEST_PASSWORD
                    + "' NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS");
        }
    }

    @AfterAll
    static void stopPostgres() throws Exception {
        TenantContext.clear();
        if (postgres != null) {
            postgres.close();
        }
    }

    private String newDatabase() throws Exception {
        String name = "test_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = postgres.getPostgresDatabase().getConnection()) {
            execute(connection, "CREATE DATABASE " + name);
        }
        String url = "jdbc:postgresql://localhost:" + postgres.getPort() + "/" + name;
        try (Connection connection = connect(url, "postgres")) {
            execute(connection, "ALTER SCHEMA public OWNER TO smartomni_migrator");
            execute(connection, "REVOKE CREATE ON SCHEMA public FROM PUBLIC");
            execute(connection, "GRANT USAGE ON SCHEMA public TO smartomni_app");
        }
        return url;
    }

    private static Connection connect(String url, String role) throws Exception {
        return DriverManager.getConnection(url, role, role.equals("postgres") ? "postgres" : TEST_PASSWORD);
    }

    private static Flyway flyway(String url) {
        return Flyway.configure().dataSource(url, "smartomni_migrator", TEST_PASSWORD)
                .defaultSchema("public").locations("classpath:db/migration")
                .baselineOnMigrate(false).cleanDisabled(true).load();
    }

    private static void execute(Connection connection, String sql) throws Exception {
        try (var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static long count(Connection connection, String sql) throws Exception {
        try (var statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            assertTrue(result.next());
            return result.getLong(1);
        }
    }

    private static String resource(String path) throws Exception {
        return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    }

    private static ConfigurableApplicationContext boot(String url) {
        return new SpringApplicationBuilder(MigrationTestApplication.class).web(WebApplicationType.NONE).run(
                "--spring.config.location=optional:classpath:/migration-test.yml",
                "--spring.datasource.url=" + url,
                "--spring.datasource.username=smartomni_app",
                "--spring.datasource.password=" + TEST_PASSWORD,
                "--spring.datasource.hikari.maximum-pool-size=5",
                "--spring.flyway.url=" + url,
                "--spring.flyway.user=smartomni_migrator",
                "--spring.flyway.password=" + TEST_PASSWORD,
                "--spring.flyway.default-schema=public",
                "--spring.flyway.baseline-on-migrate=false",
                "--spring.flyway.clean-disabled=true",
                "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.jpa.open-in-view=false",
                "--spring.sql.init.mode=never",
                "--smartomni.jwt.secret=temporary_test_signing_key_at_least_32_bytes",
                "--logging.level.root=WARN");
    }

    @Test
    void concurrentServiceMigrationsCreateOneCompleteSchemaAndRestartIsNoOp() throws Exception {
        String url = newDatabase();
        var executor = Executors.newFixedThreadPool(7);
        CountDownLatch ready = new CountDownLatch(7);
        CountDownLatch start = new CountDownLatch(1);
        try {
            var futures = new ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 0; i < 7; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return flyway(url).migrate().migrationsExecuted;
                }));
            }
            assertTrue(ready.await(30, java.util.concurrent.TimeUnit.SECONDS));
            start.countDown();
            int applied = 0;
            for (var future : futures) {
                applied += future.get(60, java.util.concurrent.TimeUnit.SECONDS);
            }
            assertEquals(MigrationCatalog.count(), applied);
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
        assertEquals(0, flyway(url).migrate().migrationsExecuted);
        try (Connection admin = connect(url, "postgres")) {
            // Floors catch dropped objects; tables/enums added by later migrations need no test edit.
            assertTrue(count(admin,
                    "SELECT count(*) FROM pg_tables WHERE schemaname='public' AND tablename <> 'flyway_schema_history'") >= 62);
            // Every application table must have forced RLS.
            assertEquals(0, count(admin,
                    "SELECT count(*) FROM pg_class WHERE relnamespace='public'::regnamespace AND relkind='r' "
                            + "AND relname <> 'flyway_schema_history' AND NOT (relrowsecurity AND relforcerowsecurity)"));
            assertTrue(count(admin,
                    "SELECT count(*) FROM pg_type WHERE typnamespace='public'::regnamespace AND typtype='e'") >= 24);
            assertTrue(count(admin,
                    "SELECT count(*) FROM pg_constraint WHERE connamespace='public'::regnamespace AND contype='f'") > 50);
            assertEquals(MigrationCatalog.count(), count(admin, "SELECT count(*) FROM flyway_schema_history WHERE success"));
            assertEquals(1, count(admin, "SELECT count(*) FROM information_schema.columns WHERE table_name='product_skus' AND column_name='cost_price' AND is_nullable='YES'"));
            assertEquals(5, count(admin,
                    "SELECT count(*) FROM pg_class WHERE relname IN ('sales_calendar_decisions','ai_planning_configs','ai_advisor_snapshots','ai_conversations','ai_messages') AND relrowsecurity AND relforcerowsecurity"));
            assertEquals(1, count(admin, "SELECT count(*) FROM information_schema.columns WHERE table_name='users' AND column_name='token_version' AND is_nullable='NO'"));
            assertEquals(1, count(admin, "SELECT count(*) FROM pg_class WHERE relname='tiktok_sync_checkpoints' AND relrowsecurity AND relforcerowsecurity"));
            assertEquals(2, count(admin, "SELECT count(*) FROM information_schema.columns WHERE table_name='orders' AND column_name IN ('platform_updated_at','reconciliation_reason')"));
            assertEquals(4, count(admin, "SELECT count(*) FROM information_schema.columns WHERE table_name='orders' AND is_nullable='YES' AND data_type='timestamp with time zone' AND column_name IN ('platform_rts_at','platform_collected_at','platform_delivered_at','platform_cancelled_at')"));
            assertEquals(2, count(admin, "SELECT count(*) FROM information_schema.columns WHERE table_name='returns_refunds' AND column_name IN ('marketplace_status','marketplace_updated_at')"));
            assertEquals(2, count(admin, "SELECT count(*) FROM information_schema.columns WHERE table_name='loyalty_reward_campaigns' AND column_name IN ('min_order_amount','max_discount_amount')"));
            execute(admin, Files.readString(Path.of("..", "scripts", "db", "verify-schema.sql")));
        }
        try (Connection app = connect(url, "smartomni_app")) {
            assertEquals(0, count(app,
                    "SELECT count(*) FROM pg_roles WHERE rolname=current_user AND (rolsuper OR rolbypassrls)"));
            assertThrows(Exception.class, () -> execute(app, "SELECT * FROM flyway_schema_history"));
            assertThrows(Exception.class, () -> execute(app, "CREATE TABLE forbidden(id bigint)"));
        }
    }

    @Test
    void bootMigratesBeforeValidatingEntitiesFromAllSevenServicesAndEnumsRoundTrip() throws Exception {
        String url = newDatabase();
        try (var context = boot(url); var scope = TenantContext.openScope(null, "SUPER_ADMIN", null)) {
            TransactionTemplate transactions = context.getBean(TransactionTemplate.class);
            EntityManager em = SharedEntityManagerCreator
                    .createSharedEntityManager(context.getBean(EntityManagerFactory.class));
            try (Connection admin = connect(url, "postgres")) {
                execute(admin, "INSERT INTO tenants (name,subdomain) VALUES ('A','a')");
                execute(admin, "INSERT INTO products (tenant_id,name) VALUES (1,'Seed')");
                execute(admin, "INSERT INTO product_skus (tenant_id,product_id,sku_code) VALUES (1,1,'SKU')");
            }
            transactions.executeWithoutResult(status -> {
                Product product = new Product();
                product.setTenantId(1L);
                product.setName("Enum round trip");
                product.setStatus(Product.ProductStatus.HIDDEN);
                em.persist(product);
                Order order = new Order();
                order.setTenantId(1L);
                order.setPlatform(Order.Platform.SHOPEE);
                order.setStatus(Order.OrderStatus.TO_SHIP);
                order.setSource(Order.OrderSource.WEBHOOK);
                em.persist(order);
                InventoryOutboxEvent event = new InventoryOutboxEvent();
                event.setTenantId(1L);
                event.setSkuId(1L);
                event.setPlatform(InventoryOutboxEvent.Platform.SHOPEE);
                event.setStatus(InventoryOutboxEvent.OutboxStatus.PENDING);
                em.persist(event);
                em.flush();
                em.clear();
                assertEquals(Product.ProductStatus.HIDDEN, em.find(Product.class, product.getId()).getStatus());
                assertEquals(Order.OrderStatus.TO_SHIP, em.find(Order.class, order.getId()).getStatus());
                assertEquals(InventoryOutboxEvent.Platform.SHOPEE,
                        em.find(InventoryOutboxEvent.class, event.getId()).getPlatform());
            });
        }
        try (Connection admin = connect(url, "postgres")) {
            assertEquals(1, count(admin, "SELECT count(*) FROM orders WHERE status='to_ship' AND platform='shopee'"));
        }
    }

    @Test
    void tenantContextIsTransactionLocalAndCannotReadOrWriteAnotherTenant() throws Exception {
        String url = newDatabase();
        try (var context = boot(url)) {
            try (Connection admin = connect(url, "postgres")) {
                execute(admin, "INSERT INTO tenants (name,subdomain) VALUES ('A','a'),('B','b')");
                execute(admin, "INSERT INTO products (tenant_id,name) VALUES (1,'A'),(2,'B')");
            }
            EntityManager em = SharedEntityManagerCreator
                    .createSharedEntityManager(context.getBean(EntityManagerFactory.class));
            TransactionTemplate transactions = context.getBean(TransactionTemplate.class);
            for (long tenant : List.of(1L, 2L)) {
                try (var scope = TenantContext.openScope(tenant, "MANAGER", null)) {
                    transactions.executeWithoutResult(status -> {
                        assertEquals(1, em.createQuery("from Product", Product.class).getResultList().size());
                        assertNull(em.find(Product.class, tenant == 1 ? 2L : 1L));
                    });
                }
            }
            try (var scope = TenantContext.openScope(1L, "MANAGER", null)) {
                assertThrows(RuntimeException.class, () -> transactions.executeWithoutResult(status -> {
                    em.createNativeQuery("insert into products (tenant_id,name) values (2,'Forbidden')")
                            .executeUpdate();
                }));
            }
            transactions.executeWithoutResult(status -> {
                assertTrue(em.createQuery("from Product", Product.class).getResultList().isEmpty());
                assertEquals("",
                        em.createNativeQuery("select current_setting('app.tenant_id', true)").getSingleResult());
            });
        }
    }

    @Test
    void authenticationAndPasswordResetWorkWithoutSuperAdminContext() throws Exception {
        String url = newDatabase();
        try (var context = boot(url)) {
            String hash = context.getBean(PasswordEncoder.class).encode("original-password");
            try (Connection admin = connect(url, "postgres")) {
                execute(admin, "INSERT INTO tenants(name,subdomain) VALUES ('A','a')");
                try (var statement = admin.prepareStatement(
                        "INSERT INTO users(tenant_id,email,password_hash,role) VALUES (1,'admin@example.test',?,'admin')")) {
                    statement.setString(1, hash);
                    statement.executeUpdate();
                }
            }
            AuthService auth = context.getBean(AuthService.class);
            LoginRequest request = new LoginRequest();
            request.setEmail("admin@example.test");
            request.setPassword("original-password");
            assertNotNull(auth.login(request));
            assertNull(TenantContext.getCurrentRole());
            auth.forgotPassword(request.getEmail());
            String token;
            try (Connection admin = connect(url, "postgres");
                    var statement = admin.createStatement();
                    var result = statement.executeQuery("SELECT token FROM password_reset_tokens")) {
                assertTrue(result.next());
                token = result.getString(1);
            }
            auth.resetPassword(token, "new-password");
            assertThrows(RuntimeException.class, () -> auth.resetPassword(token, "reused-token"));
            request.setPassword("new-password");
            assertNotNull(auth.login(request));
            String superToken = context.getBean(JwtTokenProvider.class).generateToken(99L, "SUPER_ADMIN", null);
            assertNull(context.getBean(JwtTokenProvider.class).getTenantId(superToken));
        }
    }

    @Test
    void failedLoginAttemptsPersistedDespiteLoginException() throws Exception {
        String url = newDatabase();
        try (var context = boot(url)) {
            String hash = context.getBean(PasswordEncoder.class).encode("correct-password");
            try (Connection admin = connect(url, "postgres")) {
                execute(admin, "INSERT INTO tenants(name,subdomain) VALUES ('Store','store')");
                try (var statement = admin.prepareStatement(
                        "INSERT INTO users(tenant_id,email,password_hash,role,failed_login_attempts) VALUES (1,'user@store.test',?,'admin',0)")) {
                    statement.setString(1, hash);
                    statement.executeUpdate();
                }
            }
            AuthService auth = context.getBean(AuthService.class);
            LoginRequest wrongRequest = new LoginRequest();
            wrongRequest.setEmail("user@store.test");
            wrongRequest.setPassword("wrong-password");

            // Lần 1: Nhập sai mật khẩu -> ném BusinessException
            assertThrows(BusinessException.class, () -> auth.login(wrongRequest));

            // Kiểm tra DB: failed_login_attempts vẫn được commit là 1 dù login() bị
            // rollback
            try (Connection admin = connect(url, "postgres")) {
                assertEquals(1, count(admin, "SELECT failed_login_attempts FROM users WHERE email='user@store.test'"));
            }

            // Nhập sai thêm 4 lần (tổng cộng 5 lần)
            for (int i = 2; i <= 5; i++) {
                assertThrows(BusinessException.class, () -> auth.login(wrongRequest));
            }

            // Kiểm tra DB: đạt 5 lần và locked_until đã được set
            try (Connection admin = connect(url, "postgres")) {
                assertEquals(5, count(admin, "SELECT failed_login_attempts FROM users WHERE email='user@store.test'"));
                assertEquals(1, count(admin,
                        "SELECT count(*) FROM users WHERE email='user@store.test' AND locked_until > now()"));
            }

            // Lần 6: Tài khoản bị khóa -> ném BusinessException ACCOUNT_TEMP_LOCKED
            var ex = assertThrows(BusinessException.class, () -> auth.login(wrongRequest));
            assertEquals("ACCOUNT_TEMP_LOCKED", ex.getErrorCode());
        }
    }

    @Test
    void tenantLookupWithSubdomainWorksUnderRlsAndChecksStatus() throws Exception {
        String url = newDatabase();
        try (var context = boot(url)) {
            String hash = context.getBean(PasswordEncoder.class).encode("password123");
            try (Connection admin = connect(url, "postgres")) {
                execute(admin, "INSERT INTO tenants(name,subdomain,status) VALUES ('Shop Sub','shopsub','active')");
                try (var statement = admin.prepareStatement(
                        "INSERT INTO users(tenant_id,email,password_hash,role) VALUES (1,'owner@shopsub.test',?,'admin')")) {
                    statement.setString(1, hash);
                    statement.executeUpdate();
                }
            }
            AuthService auth = context.getBean(AuthService.class);
            LoginRequest request = new LoginRequest();
            request.setEmail("owner@shopsub.test");
            request.setPassword("password123");
            request.setSubdomain("shopsub");

            // Đăng nhập thành công với subdomain mà không bị RLS chặn
            var response = auth.login(request);
            assertNotNull(response);
            assertEquals("shopsub", response.getUserInfo().getSubdomain());

            // Khóa tenant trong database
            try (Connection admin = connect(url, "postgres")) {
                execute(admin,
                        "UPDATE tenants SET status='locked', locked_reason='Overdue billing' WHERE subdomain='shopsub'");
            }

            // Đăng nhập lại với subdomain -> Phát hiện tenant bị khóa và throw
            // TENANT_LOCKED
            var ex = assertThrows(BusinessException.class, () -> auth.login(request));
            assertEquals("TENANT_LOCKED", ex.getErrorCode());
        }
    }

    @Test
    void backgroundWorkersHaveOnlyTheirExplicitCapabilities() throws Exception {
        String url = newDatabase();
        flyway(url).migrate();
        try (Connection admin = connect(url, "postgres")) {
            execute(admin, "INSERT INTO tenants(name,subdomain) VALUES ('A','a')");
            execute(admin, "INSERT INTO products(tenant_id,name) VALUES (1,'A')");
            execute(admin, "INSERT INTO product_skus(tenant_id,product_id,sku_code) VALUES (1,1,'SKU')");
            execute(admin, "INSERT INTO inventory_outbox_events(tenant_id,sku_id,status) VALUES (1,1,'pending')");
        }
        try (Connection app = connect(url, "smartomni_app")) {
            app.setAutoCommit(false);
            RlsSession.set(app, "app.user_role", "outbox_worker");
            assertEquals(1, count(app, "SELECT count(*) FROM inventory_outbox_events"));
            assertEquals(0, count(app, "SELECT count(*) FROM products"));
            execute(app, "UPDATE inventory_outbox_events SET status='sent'");
            app.commit();
            assertEquals(0, count(app, "SELECT count(*) FROM inventory_outbox_events"));
            app.rollback();
        }
    }

    @Test
    void loyaltyClaimsEarnFromOrderTotalAndRewardsDoNotSpendPoints() throws Exception {
        String url = newDatabase();
        flyway(url).migrate();
        try (Connection admin = connect(url, "postgres")) {
            execute(admin, "INSERT INTO tenants(name,subdomain) VALUES ('A','a'),('B','b')");
            execute(admin,
                    "INSERT INTO marketplace_connections(tenant_id,platform,shop_id) VALUES (1,'shopee','shop-a'),(1,'storefront','web')");
            execute(admin,
                    "INSERT INTO users(tenant_id,email,password_hash,role) VALUES "
                            + "(NULL,'one@example.test','test-hash','customer'),"
                            + "(NULL,'two@example.test','test-hash','customer'),"
                            + "(1,'manager@example.test','test-hash','manager')");
            // V37: customers are global accounts; loyalty rows need a shop membership.
            execute(admin, "INSERT INTO customer_shop_memberships(tenant_id,customer_id) VALUES (1,1),(2,2)");
            execute(admin,
                    "INSERT INTO orders(tenant_id,connection_id,platform,platform_order_id,status,total_amount,completed_at,eligible_for_points_at) VALUES "
                            + "(1,1,'shopee','pending','pending',500999,now()-interval '10 days',now()-interval '1 day'),"
                            + "(1,1,'shopee','too-soon','completed',500999,now()-interval '1 day',now()+interval '1 day'),"
                            + "(1,1,'shopee','eligible','completed',500999,now()-interval '10 days',now()-interval '1 day'),"
                            + "(1,1,'shopee','other','completed',500999,now()-interval '10 days',now()-interval '1 day')");
            execute(admin,
                    "INSERT INTO loyalty_reward_campaigns(tenant_id,connection_id,created_by,name,discount_percent,required_points,quantity,provisioning_mode,status,starts_at,ends_at) VALUES "
                            + "(1,1,3,'Silver 10%',10,500,1,'import','active',now()-interval '1 day',now()+interval '30 days')");
            assertThrows(Exception.class, () -> execute(admin,
                    "INSERT INTO loyalty_voucher_codes(tenant_id,connection_id,code,points_cost,expires_at) VALUES (1,2,'WEB',10,now()+interval '1 day')"));
        }
        try (Connection app = connect(url, "smartomni_app")) {
            app.setAutoCommit(false);
            RlsSession.set(app, "app.tenant_id", "1");
            RlsSession.set(app, "app.user_role", "manager");
            assertThrows(Exception.class, () -> execute(app,
                    "INSERT INTO loyalty_claims(tenant_id,order_id,customer_id,points_awarded) VALUES (1,1,1,100)"));
            app.rollback();

            RlsSession.set(app, "app.tenant_id", "1");
            RlsSession.set(app, "app.user_role", "manager");
            assertThrows(Exception.class, () -> execute(app,
                    "INSERT INTO loyalty_claims(tenant_id,order_id,customer_id,points_awarded) VALUES (1,2,1,100)"));
            app.rollback();

            RlsSession.set(app, "app.tenant_id", "1");
            RlsSession.set(app, "app.user_role", "manager");
            execute(app, "INSERT INTO loyalty_claims(tenant_id,order_id,customer_id,points_awarded) VALUES (1,3,1,1)");
            assertEquals(500, count(app, "SELECT total_points FROM loyalty_point_accounts WHERE customer_id=1"));
            assertEquals(500, count(app, "SELECT points_awarded FROM loyalty_claims WHERE order_id=3"));
            assertEquals(1,
                    count(app, "SELECT count(*) FROM loyalty_point_accounts WHERE customer_id=1 AND tier='silver'"));
            assertEquals(1, count(app, "SELECT count(*) FROM loyalty_point_ledger WHERE reason='earn'"));
            app.commit();

            RlsSession.set(app, "app.tenant_id", "1");
            RlsSession.set(app, "app.user_role", "manager");
            assertThrows(Exception.class, () -> execute(app,
                    "INSERT INTO loyalty_claims(tenant_id,order_id,customer_id,points_awarded) VALUES (1,3,1,100)"));
            app.rollback();

            RlsSession.set(app, "app.tenant_id", "1");
            RlsSession.set(app, "app.user_role", "manager");
            assertThrows(Exception.class, () -> execute(app,
                    "INSERT INTO loyalty_claims(tenant_id,order_id,customer_id,points_awarded) VALUES (1,4,2,100)"));
            app.rollback();

            RlsSession.set(app, "app.tenant_id", "1");
            RlsSession.set(app, "app.user_role", "manager");
            execute(app, "INSERT INTO loyalty_reward_requests(tenant_id,campaign_id,customer_id) VALUES (1,1,1)");
            assertEquals(500, count(app, "SELECT total_points FROM loyalty_point_accounts WHERE customer_id=1"));
            assertEquals(1, count(app, "SELECT reserved_count FROM loyalty_reward_campaigns WHERE id=1"));
            app.commit();

            RlsSession.set(app, "app.tenant_id", "1");
            RlsSession.set(app, "app.user_role", "manager");
            assertThrows(Exception.class, () -> execute(app,
                    "INSERT INTO loyalty_reward_requests(tenant_id,campaign_id,customer_id) VALUES (1,1,2)"));
            app.rollback();

            RlsSession.set(app, "app.tenant_id", "1");
            RlsSession.set(app, "app.user_role", "manager");
            execute(app,
                    "UPDATE loyalty_reward_requests SET status='issued',code='SHOP-10',issued_at=now() WHERE tenant_id=1 AND id=1");
            assertEquals(500, count(app, "SELECT total_points FROM loyalty_point_accounts WHERE customer_id=1"));
            assertEquals(1, count(app,
                    "SELECT count(*) FROM loyalty_reward_requests WHERE status='issued' AND code='SHOP-10'"));
            assertEquals(0, count(app, "SELECT count(*) FROM users WHERE tenant_id=2"));
            long claimId = count(app, "SELECT id FROM loyalty_claims WHERE order_id=3");
            execute(app,
                    "INSERT INTO loyalty_point_ledger(tenant_id,customer_id,claim_id,reason,points_delta) VALUES (1,1,"
                            + claimId + ",'reverse',-500)");
            assertEquals(0, count(app, "SELECT total_points FROM loyalty_point_accounts WHERE customer_id=1"));
            assertEquals(1,
                    count(app, "SELECT count(*) FROM loyalty_point_accounts WHERE customer_id=1 AND tier='standard'"));
            app.commit();
            RlsSession.set(app, "app.tenant_id", "1");
            RlsSession.set(app, "app.user_role", "manager");
            assertThrows(Exception.class, () -> execute(app,
                    "INSERT INTO loyalty_point_ledger(tenant_id,customer_id,claim_id,reason,points_delta) VALUES (1,1,"
                            + claimId + ",'reverse',-500)"));
            app.rollback();
        }
    }

    @Test
    void v21AndV26KeepManagerDataWithoutLosingRows() throws Exception {
        String url = newDatabase();
        Flyway v20 = Flyway.configure().dataSource(url, "smartomni_migrator", TEST_PASSWORD)
                .defaultSchema("public").locations("classpath:db/migration").target("20")
                .baselineOnMigrate(false).cleanDisabled(true).load();
        assertEquals(20, v20.migrate().migrationsExecuted);
        long usersBefore;
        long historyBefore;
        long invitationsBefore;
        try (Connection admin = connect(url, "postgres")) {
            assertEquals(1, count(admin, "SELECT count(*) FROM pg_enum e JOIN pg_type t ON t.oid=e.enumtypid "
                    + "WHERE t.typname='user_role' AND e.enumlabel='manager'"));
            execute(admin, "INSERT INTO tenants(name,subdomain) VALUES ('A','a'),('B','b')");
            execute(admin, "INSERT INTO marketplace_connections(tenant_id,platform,shop_id) VALUES (1,'shopee','shop-a')");
            execute(admin, "INSERT INTO users(tenant_id,email,password_hash,role) VALUES "
                    + "(1,'manager@a.test','h','manager'),(1,'admin@a.test','h','admin'),"
                    + "(1,'tadmin@a.test','h','tenant_admin'),(2,'manager@b.test','h','manager'),(1,'staff@a.test','h','staff')");
            execute(admin, "INSERT INTO staff_invitations(tenant_id,invited_email,role,status,invited_by,expires_at) VALUES "
                    + "(1,'m1@a.test','MANAGER','PENDING',2,now()+interval '3 days'),"
                    + "(1,'m2@a.test','MANAGER','ACCEPTED',2,now()+interval '3 days'),"
                    + "(1,'s1@a.test','MANAGER','PENDING',2,now()+interval '3 days')");
            execute(admin, "INSERT INTO orders(tenant_id,connection_id,platform,platform_order_id,status,total_amount) "
                    + "VALUES (1,1,'shopee','o1','pending',1000)");
            execute(admin, "INSERT INTO order_status_history(order_id,tenant_id,status,source,changed_by) VALUES "
                    + "(1,1,'pending','manager',1),(1,1,'to_ship','manager',1),"
                    + "(1,1,'shipped','marketplace_webhook',NULL),(1,1,'completed','system',NULL)");
            execute(admin, "INSERT INTO loyalty_reward_campaigns(tenant_id,connection_id,created_by,name,discount_percent,"
                    + "required_points,quantity,provisioning_mode,status,starts_at,ends_at) VALUES "
                    + "(1,1,1,'Created by manager',10,500,1,'import','active',now(),now()+interval '30 days')");
            assertEquals(2, count(admin, "SELECT count(*) FROM users WHERE role='manager'"));
            usersBefore = count(admin, "SELECT count(*) FROM users");
            historyBefore = count(admin, "SELECT count(*) FROM order_status_history");
            invitationsBefore = count(admin, "SELECT count(*) FROM staff_invitations");
        }

        assertEquals(MigrationCatalog.countAfter("20"), flyway(url).migrate().migrationsExecuted);

        try (Connection admin = connect(url, "postgres")) {
            assertEquals(usersBefore, count(admin, "SELECT count(*) FROM users"));
            assertEquals(historyBefore, count(admin, "SELECT count(*) FROM order_status_history"));
            assertEquals(invitationsBefore, count(admin, "SELECT count(*) FROM manager_invitations"));
            assertEquals(MigrationCatalog.count(), count(admin, "SELECT count(*) FROM flyway_schema_history WHERE success"));
            assertEquals("manager", string(admin, "SELECT role::text FROM users WHERE email='manager@a.test'"));
            assertEquals("manager", string(admin, "SELECT role::text FROM users WHERE email='manager@b.test'"));
            assertEquals(3, count(admin, "SELECT count(*) FROM users WHERE role='manager'"));
            assertEquals(1, count(admin, "SELECT count(*) FROM users WHERE role='admin'"));
            assertEquals(1, count(admin, "SELECT count(*) FROM users WHERE role='tenant_admin'"));
            assertEquals(3, count(admin, "SELECT count(*) FROM manager_invitations WHERE role='MANAGER'"));
            assertEquals(1, count(admin, "SELECT count(*) FROM manager_invitations WHERE invited_email='m1@a.test' AND status='PENDING'"));
            assertEquals(1, count(admin, "SELECT count(*) FROM manager_invitations WHERE invited_email='m2@a.test' AND status='ACCEPTED'"));
            assertEquals(2, count(admin, "SELECT count(*) FROM order_status_history WHERE source='manager'"));
            assertEquals(1, count(admin, "SELECT count(*) FROM order_status_history WHERE source='marketplace_webhook'"));
            assertEquals(1, count(admin, "SELECT count(*) FROM order_status_history WHERE source='system'"));
            assertEquals(1, count(admin, "SELECT count(*) FROM order_status_history "
                    + "WHERE status='to_ship' AND tenant_id=1 AND order_id=1 AND changed_by=1"));
            assertEquals(0, count(admin, "SELECT count(*) FROM pg_type WHERE typname IN ('user_role_old','order_change_source_old')"));
            assertEquals("super_admin,admin,tenant_admin,customer,manager", string(admin,
                    "SELECT string_agg(e.enumlabel::text, ',' ORDER BY e.enumsortorder) FROM pg_enum e "
                            + "JOIN pg_type t ON t.oid=e.enumtypid WHERE t.typname='user_role'"));
            assertEquals("manager,marketplace_webhook,system", string(admin,
                    "SELECT string_agg(e.enumlabel::text, ',' ORDER BY e.enumsortorder) FROM pg_enum e "
                            + "JOIN pg_type t ON t.oid=e.enumtypid WHERE t.typname='order_change_source'"));
            assertThrows(Exception.class, () -> execute(admin,
                    "INSERT INTO users(tenant_id,email,password_hash,role) VALUES (1,'x@a.test','h','staff')"));
            assertThrows(Exception.class, () -> execute(admin,
                    "INSERT INTO manager_invitations(tenant_id,invited_email,role,invited_by,expires_at) "
                            + "VALUES (1,'x@a.test','STAFF',2,now()+interval '1 day')"));
            assertEquals(62, count(admin, "SELECT count(*) FROM pg_class WHERE relnamespace='public'::regnamespace "
                    + "AND relkind='r' AND relrowsecurity AND relforcerowsecurity"));
            execute(admin, Files.readString(Path.of("..", "scripts", "db", "verify-schema.sql")));
        }
        try (Connection app = connect(url, "smartomni_app")) {
            app.setAutoCommit(false);
            RlsSession.set(app, "app.tenant_id", "1");
            RlsSession.set(app, "app.user_role", "manager");
            assertEquals(4, count(app, "SELECT count(*) FROM users"));
            assertEquals(0, count(app, "SELECT count(*) FROM users WHERE tenant_id=2"));
            // The campaign trigger accepts a manager creator and still rejects other roles.
            execute(app, "INSERT INTO loyalty_reward_campaigns(tenant_id,connection_id,created_by,name,discount_percent,"
                    + "required_points,quantity,provisioning_mode,status,starts_at,ends_at) VALUES "
                    + "(1,1,1,'Created by manager',10,500,1,'import','active',now(),now()+interval '30 days')");
            app.rollback();
            RlsSession.set(app, "app.tenant_id", "1");
            RlsSession.set(app, "app.user_role", "manager");
            assertThrows(Exception.class, () -> execute(app, "INSERT INTO loyalty_reward_campaigns(tenant_id,connection_id,"
                    + "created_by,name,discount_percent,required_points,quantity,provisioning_mode,status,starts_at,ends_at) VALUES "
                    + "(1,1,4,'Created by other tenant user',10,500,1,'import','active',now(),now()+interval '30 days')"));
            app.rollback();
        }
        try (var context = boot(url)) {
            assertNotNull(context.getBean(EntityManagerFactory.class));
        }
    }

    private static String string(Connection connection, String sql) throws Exception {
        try (var statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            assertTrue(result.next());
            return result.getString(1);
        }
    }

    @Test
    void databaseWithUnmanagedTablesIsRejectedInsteadOfAutomaticallyBaselined() throws Exception {
        String url = newDatabase();
        try (Connection migration = connect(url, "smartomni_migrator")) {
            execute(migration, "CREATE TABLE existing_data (id bigint)");
        }
        assertThrows(FlywayException.class, () -> flyway(url).migrate());
        assertThrows(RuntimeException.class, () -> boot(url));
    }

    @Test
    void failedMigrationRollsBackItsDdlAndKeepsExistingData() throws Exception {
        String url = newDatabase();
        flyway(url).migrate();
        Path location = Files.createTempDirectory("failed-migration-");
        Files.writeString(location.resolve("V99__broken.sql"),
                "CREATE TABLE should_rollback(id bigint); SELECT nonexistent_function();");
        Flyway invalid = Flyway.configure().dataSource(url, "smartomni_migrator", TEST_PASSWORD)
                .locations("classpath:db/migration", "filesystem:" + location).load();
        assertThrows(FlywayException.class, invalid::migrate);
        try (Connection admin = connect(url, "postgres")) {
            assertEquals(0, count(admin, "SELECT count(*) FROM pg_tables WHERE tablename='should_rollback'"));
            assertEquals(MigrationCatalog.count(), count(admin, "SELECT count(*) FROM flyway_schema_history WHERE success"));
        }
    }

    @Test
    void originalSqlSchemaCanBeUpgradedAndExplicitlyBaselinedWithoutLosingData() throws Exception {
        String url = newDatabase();
        try (Connection admin = connect(url, "postgres")) {
            execute(admin, resource("db/migration/" + MIGRATIONS.get(0)));
            execute(admin, resource("legacy/02_tables.sql"));
            execute(admin, resource("db/migration/" + MIGRATIONS.get(2)));
            execute(admin, resource("db/migration/" + MIGRATIONS.get(3))
                    .replace("RETURNS bigint", "RETURNS integer").replace(")::bigint", ")::integer"));
            execute(admin, resource("db/migration/" + MIGRATIONS.get(4)));
            execute(admin, "INSERT INTO tenants(name,subdomain) VALUES ('Legacy','legacy')");
            execute(admin, "INSERT INTO products(tenant_id,name) VALUES (1,'Keep this product')");
            execute(admin, "INSERT INTO product_skus(tenant_id,product_id,sku_code) VALUES (1,1,'KEEP')");
            execute(admin, Files.readString(Path.of("..", "scripts", "db", "upgrade-legacy-schema.sql")));
            execute(admin, Files.readString(Path.of("..", "scripts", "db", "verify-schema.sql")));
            assertEquals(1, count(admin, "SELECT count(*) FROM products WHERE name='Keep this product'"));
        }
        Flyway baseline = Flyway.configure().dataSource(url, "smartomni_migrator", TEST_PASSWORD)
                .defaultSchema("public").baselineVersion("5").load();
        baseline.baseline();
        assertEquals(MigrationCatalog.countAfter("5"), flyway(url).migrate().migrationsExecuted);
        try (var context = boot(url)) {
            assertNotNull(context.getBean(EntityManagerFactory.class));
        }
        try (Connection admin = connect(url, "postgres")) {
            assertEquals(1, count(admin, "SELECT count(*) FROM product_skus WHERE sku_code='KEEP'"));
            execute(admin, "INSERT INTO tenants(name,subdomain) VALUES ('After','after')");
            assertEquals(2, count(admin, "SELECT max(id) FROM tenants"));
        }
    }

    @Test
    void editingAnAppliedMigrationIsRejectedByChecksumValidation() throws Exception {
        String url = newDatabase();
        flyway(url).migrate();
        Path directory = Files.createTempDirectory("migration-checksum-");
        Path script = directory.resolve("V99__add_marker.sql");
        Files.writeString(script, "CREATE TABLE migration_marker(id bigint);");
        Flyway extended = Flyway.configure().dataSource(url, "smartomni_migrator", TEST_PASSWORD)
                .locations("classpath:db/migration", "filesystem:" + directory).load();
        assertEquals(1, extended.migrate().migrationsExecuted);
        Files.writeString(script, "CREATE TABLE migration_marker(id bigint, changed boolean);");
        assertThrows(FlywayException.class, extended::validate);
    }

    @Test
    void legacyUpgradeRefusesNullTenantDataAndRollsBackAllChanges() throws Exception {
        String url = newDatabase();
        try (Connection admin = connect(url, "postgres")) {
            execute(admin, resource("db/migration/" + MIGRATIONS.get(0)));
            execute(admin, resource("legacy/02_tables.sql"));
            execute(admin, resource("db/migration/" + MIGRATIONS.get(2)));
            execute(admin, resource("db/migration/" + MIGRATIONS.get(3))
                    .replace("RETURNS bigint", "RETURNS integer").replace(")::bigint", ")::integer"));
            execute(admin, resource("db/migration/" + MIGRATIONS.get(4)));
            execute(admin, "INSERT INTO products(tenant_id,name) VALUES (NULL,'Needs reconciliation')");
            String upgrade = Files.readString(Path.of("..", "scripts", "db", "upgrade-legacy-schema.sql"));
            assertThrows(Exception.class, () -> execute(admin, upgrade));
            execute(admin, "ROLLBACK");
            assertEquals(1, count(admin, "SELECT count(*) FROM products WHERE tenant_id IS NULL"));
            assertEquals(1, count(admin,
                    "SELECT count(*) FROM information_schema.columns WHERE table_schema='public' AND table_name='products' AND column_name='id' AND data_type='integer'"));
        }
    }

    @Test
    void subdomainContextFilterResolvesTenantPlanAndEnforcesPostgresRls() throws Exception {
        String url = newDatabase();
        try (var context = boot(url)) {
            try (Connection admin = connect(url, "postgres")) {
                execute(admin, "INSERT INTO subscription_plans(name, max_marketplace_connections, max_skus) "
                        + "VALUES ('FREE', 1, 100), ('PRO', 10, 10000) ON CONFLICT (name) DO NOTHING");
                execute(admin, "INSERT INTO tenants(name, subdomain, plan_id, status) VALUES "
                        + "('ABC Store', 'abc', (SELECT id FROM subscription_plans WHERE name = 'PRO'), 'active'), "
                        + "('Free Shop', 'free-shop', (SELECT id FROM subscription_plans WHERE name = 'FREE'), 'active')");
                execute(admin, "INSERT INTO products(tenant_id, name) VALUES (1, 'Pro Exclusive'), (2, 'Free Item')");
            }

            DataSource dataSource = context.getBean(DataSource.class);
            TransactionTemplate transactions = context.getBean(TransactionTemplate.class);
            EntityManager em = SharedEntityManagerCreator.createSharedEntityManager(
                    context.getBean(EntityManagerFactory.class));
            SubdomainContextFilter filter = new SubdomainContextFilter(
                    new TenantProperties(),
                    new TenantPlanResolver(dataSource));

            assertSubdomainFilterScope(filter, transactions, em, "abc.lvh.me:8085", "abc", 1L, "PRO", "Pro Exclusive");
            assertSubdomainFilterScope(filter, transactions, em, "free-shop.localhost:8085", "free-shop", 2L, "FREE", "Free Item");
            assertSubdomainFilterScope(filter, transactions, em, "abc.smartomni.vn", "abc", 1L, "PRO", "Pro Exclusive");
        }
    }

    private static void assertSubdomainFilterScope(SubdomainContextFilter filter,
                                                   TransactionTemplate transactions,
                                                   EntityManager em,
                                                   String hostHeader,
                                                   String expectedSubdomain,
                                                   Long expectedTenantId,
                                                   String expectedPlan,
                                                   String expectedProductName) throws Exception {
        TenantContext.clear();
        HttpServletRequest request = (HttpServletRequest) Proxy.newProxyInstance(
                DatabaseMigrationTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getHeader" -> "Host".equalsIgnoreCase((String) args[0]) ? hostHeader : null;
                    case "getServerName" -> hostHeader.split(":")[0];
                    case "getRequestURI", "getServletPath" -> "/api/v1/products";
                    case "getMethod" -> "GET";
                    case "getDispatcherType" -> jakarta.servlet.DispatcherType.REQUEST;
                    default -> {
                        Class<?> rt = method.getReturnType();
                        if (rt == boolean.class) yield false;
                        if (rt == int.class) yield 0;
                        if (rt == long.class) yield 0L;
                        yield null;
                    }
                });
        HttpServletResponse response = (HttpServletResponse) Proxy.newProxyInstance(
                DatabaseMigrationTest.class.getClassLoader(),
                new Class<?>[]{HttpServletResponse.class},
                (proxy, method, args) -> method.getReturnType() == boolean.class ? false : null);

        List<String> visibleProducts = new ArrayList<>();
        filter.doFilter(request, response, (req, res) -> {
            assertEquals(expectedSubdomain, TenantContext.getCurrentSubdomain());
            assertEquals(expectedTenantId, TenantContext.getTenantId());
            assertEquals(expectedPlan, TenantContext.getSubscriptionPlan());

            transactions.executeWithoutResult(status -> {
                List<Product> products = em.createQuery("from Product", Product.class).getResultList();
                products.forEach(p -> visibleProducts.add(p.getName()));
            });
        });

        assertEquals(List.of(expectedProductName), visibleProducts);
        assertNull(TenantContext.getTenantId());
        assertNull(TenantContext.getSubscriptionPlan());
        assertNull(TenantContext.getCurrentSubdomain());
    }

    @Test
    void v18SeedsSubscriptionPlansAndAllowsPublicActiveTenantSelect() throws Exception {
        String url = newDatabase();
        try (var context = boot(url)) {
            try (Connection admin = connect(url, "postgres")) {
                assertEquals(2, count(admin, "SELECT count(*) FROM subscription_plans WHERE name IN ('FREE', 'PRO')"));
                assertEquals(1, count(admin,
                        "SELECT count(*) FROM plan_feature_flags f JOIN subscription_plans p ON p.id = f.plan_id "
                                + "WHERE p.name = 'FREE' AND f.feature_key = 'ai_features' AND f.enabled = false"));
                assertEquals(1, count(admin,
                        "SELECT count(*) FROM plan_feature_flags f JOIN subscription_plans p ON p.id = f.plan_id "
                                + "WHERE p.name = 'PRO' AND f.feature_key = 'ai_features' AND f.enabled = true"));

                execute(admin, "INSERT INTO tenants(name, subdomain, plan_id, status) VALUES "
                        + "('Public Active Shop', 'public-active', (SELECT id FROM subscription_plans WHERE name = 'FREE'), 'active'), "
                        + "('Locked Shop', 'locked-shop', (SELECT id FROM subscription_plans WHERE name = 'FREE'), 'locked')");
            }

            try (Connection app = connect(url, "smartomni_app")) {
                assertEquals(1, count(app, "SELECT count(*) FROM tenants WHERE subdomain = 'public-active'"));
                assertEquals(0, count(app, "SELECT count(*) FROM tenants WHERE subdomain = 'locked-shop'"));
            }
        }
    }

    @Test
    void managerInvitationFlowEnforcesRlsAndIssuesTenantBoundToken() throws Exception {
        String url = newDatabase();
        try (var context = boot(url)) {
            long tenantId;
            long adminId;
            try (Connection admin = connect(url, "postgres")) {
                execute(admin, "INSERT INTO tenants(name, subdomain, plan_id, status) VALUES "
                        + "('Invite Shop', 'invite-shop', (SELECT id FROM subscription_plans WHERE name = 'FREE'), 'active')");
                tenantId = count(admin, "SELECT id FROM tenants WHERE subdomain = 'invite-shop'");
                execute(admin, "INSERT INTO users(tenant_id, email, password_hash, full_name, role, status) VALUES "
                        + "(" + tenantId + ", 'owner@invite-shop.vn', 'hash', 'Owner', 'tenant_admin', 'active')");
                adminId = count(admin, "SELECT id FROM users WHERE email = 'owner@invite-shop.vn'");
            }

            AuthService authService = context.getBean(AuthService.class);
            var managerInvitationService = context.getBean(com.smartomni.auth.service.ManagerInvitationService.class);
            JwtTokenProvider jwt = context.getBean(JwtTokenProvider.class);

            var registerReq = com.smartomni.auth.dto.RegisterRequest.builder()
                    .email("newmanager@smartomni.vn")
                    .password("Password123@")
                    .fullName("New Manager")
                    .role("MANAGER")
                    .build();
            AuthResponse regRes = authService.register(registerReq);
            assertEquals("MANAGER", regRes.getUserInfo().getRole());
            assertNull(regRes.getUserInfo().getTenantId());

            var loginRes = authService.login(com.smartomni.auth.dto.LoginRequest.builder()
                    .email("newmanager@smartomni.vn")
                    .password("Password123@")
                    .build());
            assertEquals("MANAGER", loginRes.getUserInfo().getRole());
            assertNull(loginRes.getUserInfo().getTenantId());
            assertNull(jwt.getTenantId(loginRes.getAccessToken()));

            var invitation = managerInvitationService.createInvitation(
                    adminId,
                    tenantId,
                    new com.smartomni.auth.dto.CreateManagerInvitationRequest("newmanager@smartomni.vn", "MANAGER"));
            assertEquals("PENDING", invitation.getStatus());
            assertEquals("invite-shop", invitation.getSubdomain());

            var myInvitations = managerInvitationService.listMyInvitations(regRes.getUserInfo().getId());
            assertEquals(1, myInvitations.size());

            AuthResponse accepted = managerInvitationService.acceptInvitation(
                    regRes.getUserInfo().getId(),
                    invitation.getId());
            assertEquals(tenantId, accepted.getUserInfo().getTenantId());
            assertEquals("invite-shop", accepted.getUserInfo().getSubdomain());
            assertEquals("MANAGER", accepted.getUserInfo().getRole());
            assertEquals(tenantId, jwt.getTenantId(accepted.getAccessToken()));
        }
    }

    @Test
    void v34SalesCalendarAndAiAdvisorTablesEnforceTenantRlsIsolation() throws Exception {
        String url = newDatabase();
        flyway(url).migrate();
        try (Connection admin = connect(url, "postgres")) {
            execute(admin, "INSERT INTO tenants(name,subdomain) VALUES ('Shop A','shop-a'),('Shop B','shop-b')");
            execute(admin, "INSERT INTO sales_calendar_decisions(tenant_id,template_key,event_year,event_name,platform,start_date,end_date,decision) VALUES "
                    + "(1,'2026-double-12',2026,'Ngày đôi 12.12','BOTH','2026-12-12','2026-12-12','JOIN'),"
                    + "(2,'2026-double-12',2026,'Ngày đôi 12.12','BOTH','2026-12-12','2026-12-12','SKIP')");
            execute(admin, "INSERT INTO ai_planning_configs(tenant_id,lead_time_days,safety_stock_days,moq) VALUES (1,5,2,6),(2,10,4,12)");
            execute(admin, "INSERT INTO ai_advisor_snapshots(tenant_id,period_days) VALUES (1,7),(2,30)");
            execute(admin, "INSERT INTO ai_conversations(tenant_id,user_id,title) VALUES (1,10,'Chat A'),(2,20,'Chat B')");
            execute(admin, "INSERT INTO ai_messages(tenant_id,conversation_id,role,content) VALUES (1,1,'user','Hi A'),(2,2,'user','Hi B')");
        }
        try (Connection app = connect(url, "smartomni_app")) {
            app.setAutoCommit(false);
            RlsSession.set(app, "app.tenant_id", "1");
            RlsSession.set(app, "app.user_role", "tenant_admin");
            assertEquals(1, count(app, "SELECT count(*) FROM sales_calendar_decisions"));
            assertEquals("JOIN", string(app, "SELECT decision FROM sales_calendar_decisions"));
            assertEquals(1, count(app, "SELECT count(*) FROM ai_planning_configs"));
            assertEquals(1, count(app, "SELECT count(*) FROM ai_advisor_snapshots"));
            assertEquals(1, count(app, "SELECT count(*) FROM ai_conversations"));
            assertEquals(1, count(app, "SELECT count(*) FROM ai_messages"));
            assertThrows(Exception.class, () -> execute(app,
                    "INSERT INTO ai_conversations(tenant_id,user_id,title) VALUES (2,10,'Cross tenant')"));
            app.rollback();
        }
    }

    @Test
    void v37MakesCustomersGlobalAndKeepsLoyaltyPerShop() throws Exception {
        String url = newDatabase();
        Flyway.configure().dataSource(url, "smartomni_migrator", TEST_PASSWORD)
                .defaultSchema("public").target("36").load().migrate();
        try (Connection admin = connect(url, "postgres")) {
            execute(admin, "INSERT INTO tenants(name,subdomain) VALUES ('Shop A','shop-a'),('Shop B','shop-b')");
            execute(admin, "INSERT INTO marketplace_connections(tenant_id,platform,shop_id) VALUES (1,'shopee','a'),(2,'shopee','b')");
            execute(admin, "INSERT INTO users(tenant_id,email,password_hash,role) VALUES "
                    + "(1,'cust@a.test','h','customer'),(1,'admin@a.test','h','tenant_admin'),"
                    + "(2,'admin@b.test','h','tenant_admin'),(2,'other@b.test','h','customer')");
            execute(admin, "INSERT INTO orders(tenant_id,connection_id,platform,platform_order_id,status,total_amount,completed_at,eligible_for_points_at) VALUES "
                    + "(1,1,'shopee','a-1','completed',300000,now()-interval '20 days',now()-interval '5 days'),"
                    + "(2,2,'shopee','b-1','completed',700000,now()-interval '20 days',now()-interval '5 days')");
            execute(admin, "SET app.user_role = 'super_admin'");
            execute(admin, "INSERT INTO loyalty_claims(tenant_id,order_id,customer_id,points_awarded) VALUES (1,1,1,300)");
        }

        assertEquals(MigrationCatalog.countAfter("36"), flyway(url).migrate().migrationsExecuted);

        try (Connection admin = connect(url, "postgres")) {
            assertEquals(0, count(admin, "SELECT count(*) FROM users WHERE role='customer' AND tenant_id IS NOT NULL"));
            assertEquals(2, count(admin, "SELECT count(*) FROM users WHERE role='tenant_admin' AND tenant_id IS NOT NULL"));
            assertEquals(1, count(admin, "SELECT count(*) FROM customer_shop_memberships WHERE tenant_id=1 AND customer_id=1"));
            assertEquals(1, count(admin, "SELECT count(*) FROM customer_shop_memberships WHERE tenant_id=2 AND customer_id=4"));
            assertEquals(300, count(admin, "SELECT total_points FROM loyalty_point_accounts WHERE tenant_id=1 AND customer_id=1"));
            execute(admin, Files.readString(Path.of("..", "scripts", "db", "verify-schema.sql")));
        }

        try (Connection app = connect(url, "smartomni_app")) {
            app.setAutoCommit(false);
            // Shop B sees its own managers and member customers, never shop A's customer before they join.
            RlsSession.set(app, "app.tenant_id", "2");
            RlsSession.set(app, "app.user_role", "customer");
            assertEquals(0, count(app, "SELECT count(*) FROM users WHERE id=1"));
            assertEquals(1, count(app, "SELECT count(*) FROM users WHERE id=4"));
            // Without membership the claim is rejected (trigger cannot see the user, FK has no parent).
            assertThrows(Exception.class, () -> execute(app,
                    "INSERT INTO loyalty_claims(tenant_id,order_id,customer_id,points_awarded) VALUES (2,2,1,1)"));
            app.rollback();

            // The customer joins shop B (login / switch-shop) and can now earn there, separately from shop A.
            RlsSession.set(app, "app.tenant_id", "2");
            RlsSession.set(app, "app.user_role", "customer");
            execute(app, "INSERT INTO customer_shop_memberships(tenant_id,customer_id) VALUES (2,1)");
            execute(app, "INSERT INTO loyalty_claims(tenant_id,order_id,customer_id,points_awarded) VALUES (2,2,1,1)");
            assertEquals(700, count(app, "SELECT total_points FROM loyalty_point_accounts WHERE customer_id=1"));
            assertEquals(1, count(app, "SELECT count(*) FROM users WHERE id=1"));
            // A shop cannot update a global customer account.
            assertEquals(0, count(app, "WITH u AS (UPDATE users SET full_name='x' WHERE id=1 RETURNING 1) SELECT count(*) FROM u"));
            // A shop cannot add a membership for another shop.
            assertThrows(Exception.class, () -> execute(app,
                    "INSERT INTO customer_shop_memberships(tenant_id,customer_id) VALUES (1,4)"));
            app.rollback();

            // Customer-wide reads (no tenant): own memberships, member shops and own point accounts only.
            RlsSession.set(app, "app.tenant_id", "");
            RlsSession.set(app, "app.user_role", "customer");
            RlsSession.set(app, "app.auth_user_id", "1");
            execute(app, "SELECT 1");
            assertEquals(1, count(app, "SELECT count(*) FROM customer_shop_memberships"));
            assertEquals(1, count(app, "SELECT count(*) FROM tenants t JOIN customer_shop_memberships m ON m.tenant_id = t.id"));
            assertEquals(1, count(app, "SELECT count(*) FROM loyalty_point_accounts"));
            assertEquals(0, count(app, "SELECT count(*) FROM loyalty_claims"));
            app.rollback();
        }
    }

    @Test
    void v39AddsMemberCodesAndLetsTheShopSessionUpdateOnlyConsent() throws Exception {
        String url = newDatabase();
        Flyway.configure().dataSource(url, "smartomni_migrator", TEST_PASSWORD)
                .defaultSchema("public").target("38").load().migrate();
        try (Connection admin = connect(url, "postgres")) {
            execute(admin, "INSERT INTO tenants(name,subdomain) VALUES ('Shop A','shop-a'),('Shop B','shop-b')");
            execute(admin, "INSERT INTO users(email,password_hash,role) VALUES ('c1@x.test','h','customer'),('c2@x.test','h','customer')");
            execute(admin, "INSERT INTO customer_shop_memberships(tenant_id,customer_id) VALUES (1,1),(1,2),(2,1)");
        }
        flyway(url).migrate();
        try (Connection admin = connect(url, "postgres")) {
            assertEquals(3, count(admin, "SELECT count(DISTINCT member_code) FROM customer_shop_memberships WHERE length(member_code)=10"));
            assertEquals(0, count(admin, "SELECT count(*) FROM customer_shop_memberships WHERE contact_consent_at IS NOT NULL"));
            assertEquals(0, count(admin, "SELECT count(*) FROM users WHERE email_verified_at IS NOT NULL"));
            execute(admin, Files.readString(Path.of("..", "scripts", "db", "verify-schema.sql")));
        }
        try (Connection app = connect(url, "smartomni_app")) {
            app.setAutoCommit(false);
            RlsSession.set(app, "app.tenant_id", "1");
            RlsSession.set(app, "app.user_role", "customer");
            // RLS keeps the update inside the current shop.
            assertEquals(1, count(app, "WITH u AS (UPDATE customer_shop_memberships SET contact_consent_at = now() "
                    + "WHERE customer_id = 1 RETURNING 1) SELECT count(*) FROM u"));
            assertThrows(Exception.class, () -> execute(app, "UPDATE customer_shop_memberships SET member_code = 'X'"));
            app.rollback();
        }
    }

    @Test
    void v36BackfillsSkuCostPriceUnderRlsAndRejectsNegativeValues() throws Exception {
        String url = newDatabase();
        Flyway.configure().dataSource(url, "smartomni_migrator", TEST_PASSWORD)
                .defaultSchema("public").target("35").load().migrate();
        try (Connection admin = connect(url, "postgres")) {
            execute(admin, "INSERT INTO tenants(name,subdomain) VALUES ('Shop Cost','shop-cost')");
            execute(admin, "INSERT INTO products(tenant_id,name) VALUES (1,'Áo sơ mi')");
            execute(admin, "INSERT INTO product_skus(tenant_id,product_id,sku_code,base_price) VALUES (1,1,'SKU-COST-1',250000)");
            execute(admin, "INSERT INTO ai_planning_configs(tenant_id,sku_id,lead_time_days,safety_stock_days,moq,cost_price) "
                    + "VALUES (1,NULL,7,3,1,99999),(1,1,7,3,1,125000)");
        }
        assertEquals(1, Flyway.configure().dataSource(url, "smartomni_migrator", TEST_PASSWORD)
                .defaultSchema("public").target("36").load().migrate().migrationsExecuted);
        try (Connection app = connect(url, "smartomni_app")) {
            app.setAutoCommit(false);
            RlsSession.set(app, "app.tenant_id", "1");
            RlsSession.set(app, "app.user_role", "tenant_admin");
            assertEquals("125000.00", string(app, "SELECT cost_price::text FROM product_skus WHERE sku_code='SKU-COST-1'"));
            assertThrows(Exception.class, () -> execute(app,
                    "UPDATE product_skus SET cost_price = -1 WHERE sku_code='SKU-COST-1'"));
            app.rollback();
        }
    }

    @Test
    void v41ExtendsAiModelVersionsAndEnforcesTenantRlsOnForecasts() throws Exception {
        String url = newDatabase();
        Flyway.configure().dataSource(url, "smartomni_migrator", TEST_PASSWORD)
                .defaultSchema("public").target("40").load().migrate();
        assertEquals(1, Flyway.configure().dataSource(url, "smartomni_migrator", TEST_PASSWORD)
                .defaultSchema("public").target("41").load().migrate().migrationsExecuted);

        try (Connection admin = connect(url, "postgres")) {
            execute(admin, Files.readString(Path.of("..", "scripts", "db", "verify-schema.sql")));
            assertEquals(1, count(admin,
                    "SELECT count(*) FROM pg_indexes WHERE schemaname = 'public' "
                            + "AND indexname = 'idx_demand_forecasts_tenant_version_sku_date'"));
            execute(admin, "INSERT INTO tenants(name,subdomain) VALUES ('Shop A','shop-ai-a'),('Shop B','shop-ai-b')");
            execute(admin, "INSERT INTO products(tenant_id,name) VALUES (1,'Áo A'),(2,'Áo B')");
            execute(admin, "INSERT INTO product_skus(tenant_id,product_id,sku_code,base_price) VALUES (1,1,'SKU-A1',200000),(2,2,'SKU-B1',220000)");
            execute(admin, "INSERT INTO ai_model_versions(tenant_id,model_type,version_number,algorithm,rmse,mae,wape,"
                    + "baseline_rmse,baseline_mae,baseline_wape,training_rows,sku_count,history_days,rollback_reason,"
                    + "feature_importance_json,backtest_summary_json,status) VALUES "
                    + "(1,'demand_forecasting','hgb-v1','HIST_GBDT_GLOBAL',1.4200,0.9500,18.5000,2.1500,1.5800,28.9000,"
                    + "5400,62,90,NULL,'[{\"feature\":\"rolling_mean_7\",\"importance\":0.42}]'::jsonb,"
                    + "'[{\"date\":\"2026-12-01\",\"actual\":40,\"predicted\":38,\"baseline\":30}]'::jsonb,'active'),"
                    + "(2,'demand_forecasting','hgb-v1','HIST_GBDT_GLOBAL',2.4000,1.7500,31.2000,2.1500,1.5800,28.9000,"
                    + "1200,15,45,'WORSE_THAN_BASELINE','[]'::jsonb,'[]'::jsonb,'rolled_back')");
            execute(admin, "INSERT INTO demand_forecasts(tenant_id,sku_id,model_version_id,forecast_date,predicted_quantity,recommended_reorder_qty) "
                    + "VALUES (1,1,1,'2026-12-16',5,15),(2,2,2,'2026-12-16',3,10)");
        }

        try (Connection app = connect(url, "smartomni_app")) {
            app.setAutoCommit(false);
            RlsSession.set(app, "app.tenant_id", "1");
            RlsSession.set(app, "app.user_role", "tenant_admin");
            assertEquals(1, count(app, "SELECT count(*) FROM ai_model_versions"));
            assertEquals("HIST_GBDT_GLOBAL", string(app, "SELECT algorithm FROM ai_model_versions WHERE id = 1"));
            assertEquals("18.5000", string(app, "SELECT wape::text FROM ai_model_versions WHERE id = 1"));
            assertEquals(1, count(app, "SELECT count(*) FROM demand_forecasts"));
            assertEquals(0, count(app, "SELECT count(*) FROM demand_forecasts WHERE tenant_id = 2"));
            assertThrows(Exception.class, () -> execute(app,
                    "INSERT INTO demand_forecasts(tenant_id,sku_id,model_version_id,forecast_date,predicted_quantity,recommended_reorder_qty) "
                            + "VALUES (2,2,2,'2026-12-17',4,10)"));
            app.rollback();
        }
    }
}

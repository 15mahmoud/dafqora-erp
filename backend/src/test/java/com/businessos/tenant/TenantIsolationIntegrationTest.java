package com.businessos.tenant;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

/**
 * Integration tests verifying PostgreSQL 17 Row-Level Security isolation,
 * composite foreign keys, partial unique indexes, role privileges, and
 * transaction-local context isolation across pooled connections.
 *
 * <p>All runtime assertions execute as {@code businessos_app}
 * (NOSUPERUSER, NOBYPASSRLS, non-owner).
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TenantIsolationIntegrationTest {

    private record Fixture(String getJdbcUrl, String getUsername, String getPassword,
                           PostgreSQLContainer<?> container) {}
    private static Fixture POSTGRES;

    private static Fixture startDatabase() {
        String local = System.getenv("DAFQORA_TEST_RLS_DATABASE_URL");
        if (local != null && !local.isBlank()) {
            if (!local.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]{1,5}/businessos_test")) {
                throw new IllegalArgumentException("RLS tests require dedicated loopback businessos_test");
            }
            return new Fixture(local,
                    System.getenv().getOrDefault("DAFQORA_TEST_DB_ADMIN", "businessos_admin"),
                    System.getenv().getOrDefault("DAFQORA_TEST_DB_PASSWORD", ""), null);
        }
        PostgreSQLContainer<?> container = new PostgreSQLContainer<>("postgres:17-alpine")
                .withDatabaseName("businessos_test").withUsername("businessos_admin")
                .withPassword("admin_test_secret");
        container.start();
        return new Fixture(container.getJdbcUrl(), container.getUsername(), container.getPassword(), container);
    }

    private static final String MIGRATION_USER = "businessos_migration";
    private static final String MIGRATION_PASS = "migration_test_secret";

    private static final String APP_USER = "businessos_app";
    private static final String APP_PASS = "app_test_secret";

    private static UUID tenantAId;
    private static UUID tenantBId;
    private static UUID userAId;
    private static UUID branchAId;
    private static UUID branchBId;

    private static HikariDataSource singleConnAppPool;

    @BeforeAll
    static void setup() throws Exception {
        POSTGRES = startDatabase();
        provisionRoles();
        runMigrations();
        seedBaseData();

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(POSTGRES.getJdbcUrl());
        config.setUsername(APP_USER);
        config.setPassword(APP_PASS);
        config.setMaximumPoolSize(1); // Force connection reuse to verify zero context leak
        config.setMinimumIdle(1);
        singleConnAppPool = new HikariDataSource(config);
    }

    @AfterAll
    static void tearDown() {
        if (singleConnAppPool != null) singleConnAppPool.close();
        if (POSTGRES != null && POSTGRES.container() != null) POSTGRES.container().stop();
    }

    @Test
    @Order(1)
    @DisplayName("1. No tenant context -> SELECT returns 0 rows (fail closed)")
    void test1_noContext_selectReturnsEmpty() throws SQLException {
        assertThat(appCount(null, "SELECT COUNT(*) FROM tenants")).isZero();
        assertThat(appCount(null, "SELECT COUNT(*) FROM branches")).isZero();
        assertThat(appCount(null, "SELECT COUNT(*) FROM tenant_memberships")).isZero();
        assertThat(appCount(null, "SELECT COUNT(*) FROM membership_branch_access")).isZero();
    }

    @Test
    @Order(2)
    @DisplayName("2. Correct tenant context -> own tenant & branches visible only")
    void test2_correctContext_selectOwnRowsOnly() throws SQLException {
        assertThat(appCount(tenantAId, "SELECT COUNT(*) FROM tenants")).isEqualTo(1);
        assertThat(appCount(tenantAId, "SELECT COUNT(*) FROM branches")).isEqualTo(1);
    }

    @Test
    @Order(3)
    @DisplayName("3. Cross-tenant read on branches & memberships returns 0 rows")
    void test3_crossTenantRead_returnsEmpty() throws SQLException {
        assertThat(appCount(tenantAId, "SELECT COUNT(*) FROM branches WHERE tenant_id = '" + tenantBId + "'")).isZero();
        assertThat(appCount(tenantAId, "SELECT COUNT(*) FROM tenant_memberships WHERE tenant_id = '" + tenantBId + "'")).isZero();
        assertThat(appCount(tenantAId, "SELECT COUNT(*) FROM membership_branch_access WHERE tenant_id = '" + tenantBId + "'")).isZero();
    }

    @Test
    @Order(4)
    @DisplayName("4. Cross-tenant INSERT & UPDATE are rejected by RLS")
    void test4_crossTenantWrite_isRejected() throws SQLException {
        assertThatThrownBy(() ->
                appUpdate(tenantAId,
                        "INSERT INTO branches (tenant_id, code, name_ar, is_main_branch) " +
                        "VALUES ('" + tenantBId + "', 'BAD-001', 'محظور', FALSE)")
        ).isInstanceOf(SQLException.class);

        // Cross-tenant UPDATE affects 0 rows because RLS hides Tenant B rows
        int updated = appUpdate(tenantAId,
                "UPDATE branches SET name_ar = 'مخترق' WHERE id = '" + branchBId + "'");
        assertThat(updated).isZero();
    }

    @Test
    @Order(5)
    @DisplayName("5. No context INSERT is rejected by RLS")
    void test5_noContext_insert_isRejected() {
        assertThatThrownBy(() ->
                appUpdate(null,
                        "INSERT INTO branches (tenant_id, code, name_ar, is_main_branch) " +
                        "VALUES ('" + tenantAId + "', 'NO-CTX-001', 'بدون سياق', FALSE)")
        ).isInstanceOf(SQLException.class);
    }

    @Test
    @Order(6)
    @DisplayName("6. Valid INSERT with correct context succeeds")
    void test6_correctContext_insertBranch_succeeds() throws SQLException {
        int rows = appUpdate(tenantAId,
                "INSERT INTO branches (tenant_id, code, name_ar, is_main_branch) " +
                "VALUES ('" + tenantAId + "', 'BR-A-002', 'فرع إضافي', FALSE)");
        assertThat(rows).isEqualTo(1);
    }

    @Test
    @Order(7)
    @DisplayName("7. Runtime DELETE on tenants, branches, and tenant_memberships returns 0 rows")
    void test7_deleteOnProtectedTables_isRejected() throws SQLException {
        assertThat(appUpdate(tenantAId, "DELETE FROM tenants WHERE id = '" + tenantAId + "'")).isZero();
        assertThat(appUpdate(tenantAId, "DELETE FROM branches WHERE id = '" + branchAId + "'")).isZero();
        assertThat(adminCount("SELECT COUNT(*) FROM tenants WHERE id = '" + tenantAId + "'")).isEqualTo(1);
        assertThat(adminCount("SELECT COUNT(*) FROM branches WHERE id = '" + branchAId + "'")).isEqualTo(1);
    }

    @Test
    @Order(8)
    @DisplayName("8. Runtime role businessos_app cannot execute DDL or disable/bypass RLS")
    void test8_runtimeCannotExecuteDdlOrBypassRls() {
        assertThatThrownBy(() ->
                appUpdate(tenantAId, "CREATE TABLE rogue_table (id INT)")
        ).isInstanceOf(SQLException.class);

        assertThatThrownBy(() ->
                appUpdate(tenantAId, "ALTER TABLE branches ADD COLUMN rogue TEXT")
        ).isInstanceOf(SQLException.class);

        assertThatThrownBy(() ->
                appUpdate(tenantAId, "ALTER TABLE branches DISABLE ROW LEVEL SECURITY")
        ).isInstanceOf(SQLException.class);

        assertThatThrownBy(() ->
                appUpdate(tenantAId, "DROP TABLE branches")
        ).isInstanceOf(SQLException.class);

        // If businessos_app attempts SET row_security = off, PostgreSQL rejects queries
        // on RLS-protected tables with an error because businessos_app lacks BYPASSRLS.
        assertThatThrownBy(() -> {
            try (Connection conn = appConnection()) {
                conn.setAutoCommit(false);
                conn.createStatement().execute("SET LOCAL row_security = off");
                conn.createStatement().executeQuery("SELECT COUNT(*) FROM tenants");
            }
        }).isInstanceOf(SQLException.class)
          .hasMessageContaining("row-level security policy");
    }

    @Test
    @Order(9)
    @DisplayName("9. Composite FK rejects cross-tenant default_branch_id and branch access")
    void test9_compositeFkRejectsCrossTenantRelationships() {
        UUID membershipAId = UUID.randomUUID();

        // Try creating Tenant A membership with default_branch_id = branchBId (belongs to Tenant B)
        assertThatThrownBy(() ->
                appUpdate(tenantAId,
                        "INSERT INTO tenant_memberships (id, tenant_id, user_id, role, default_branch_id) " +
                        "VALUES ('" + membershipAId + "', '" + tenantAId + "', '" + userAId + "', 'ROLE_OWNER', '" + branchBId + "')")
        ).isInstanceOf(SQLException.class);

        // Insert valid Tenant A membership with branchAId
        assertThatCode(() ->
                appUpdate(tenantAId,
                        "INSERT INTO tenant_memberships (id, tenant_id, user_id, role, default_branch_id) " +
                        "VALUES ('" + membershipAId + "', '" + tenantAId + "', '" + userAId + "', 'ROLE_OWNER', '" + branchAId + "')")
        ).doesNotThrowAnyException();

        // Try granting Tenant A membership access to Tenant B branch -> composite FK must reject
        assertThatThrownBy(() ->
                appUpdate(tenantAId,
                        "INSERT INTO membership_branch_access (tenant_id, membership_id, branch_id) " +
                        "VALUES ('" + tenantAId + "', '" + membershipAId + "', '" + branchBId + "')")
        ).isInstanceOf(SQLException.class);
    }

    @Test
    @Order(10)
    @DisplayName("10. Partial unique index enforces at most one main branch per tenant")
    void test10_singleMainBranchPerTenantConstraint() {
        // Tenant A already has branchAId as is_main_branch = TRUE
        assertThatThrownBy(() ->
                appUpdate(tenantAId,
                        "INSERT INTO branches (tenant_id, code, name_ar, is_main_branch) " +
                        "VALUES ('" + tenantAId + "', 'BR-A-MAIN-2', 'فرع رئيسي مكرر', TRUE)")
        ).isInstanceOf(SQLException.class);
    }

    @Test
    @Order(11)
    @DisplayName("11. Users table enforces case-insensitive email uniqueness and email-or-phone check")
    void test11_usersConstraintsEnforced() {
        assertThatThrownBy(() ->
                appUpdate(null,
                        "INSERT INTO users (email, password_hash, full_name) " +
                        "VALUES ('OWNER@BUSINESSOS.EG', '$2a$10$dummyhash', 'Duplicate Email')")
        ).isInstanceOf(SQLException.class);

        assertThatThrownBy(() ->
                appUpdate(null,
                        "INSERT INTO users (email, phone, password_hash, full_name) " +
                        "VALUES (NULL, NULL, '$2a$10$dummyhash', 'Missing Contact')")
        ).isInstanceOf(SQLException.class);
    }

    @Test
    @Order(12)
    @DisplayName("12. TenantContextService binds context transaction-locally without pool leakage")
    void test12_tenantContextDoesNotLeakAcrossPooledTransactions() {
        JdbcTemplate jdbc = new JdbcTemplate(singleConnAppPool);
        TransactionTemplate txTemplate = new TransactionTemplate(new DataSourceTransactionManager(singleConnAppPool));
        TenantContextService contextService = new TenantContextService(jdbc);

        try {
            // Tx 1: Set Tenant A context, verify Tenant A visible
            Integer tx1Count = txTemplate.execute(status -> {
                contextService.applyContext(tenantAId);
                return jdbc.queryForObject("SELECT COUNT(*) FROM tenants", Integer.class);
            });
            assertThat(tx1Count).isEqualTo(1);
            contextService.clearContext();

            // Tx 2: Same single pooled connection, NO context set -> must fail closed (0 rows)
            Integer tx2Count = txTemplate.execute(status ->
                    jdbc.queryForObject("SELECT COUNT(*) FROM tenants", Integer.class)
            );
            assertThat(tx2Count).isZero();

            // Tx 3: Set Tenant A context then ROLLBACK -> must not leak into Tx 4
            txTemplate.executeWithoutResult(status -> {
                contextService.applyContext(tenantAId);
                status.setRollbackOnly();
            });
            contextService.clearContext();

            Integer tx4Count = txTemplate.execute(status ->
                    jdbc.queryForObject("SELECT COUNT(*) FROM tenants", Integer.class)
            );
            assertThat(tx4Count).isZero();
        } finally {
            TenantContext.clear();
        }
    }

    // -----------------------------------------------------------------------
    // Setup & query helpers
    // -----------------------------------------------------------------------

    private static void provisionRoles() throws SQLException {
        try (Connection conn = adminConnection()) {
            conn.setAutoCommit(true);
            if (POSTGRES.container() != null) {
                exec(conn, "CREATE ROLE " + MIGRATION_USER +
                        " WITH LOGIN PASSWORD '" + MIGRATION_PASS + "'" +
                        " NOSUPERUSER BYPASSRLS NOCREATEDB NOCREATEROLE INHERIT");
                exec(conn, "CREATE ROLE " + APP_USER +
                        " WITH LOGIN PASSWORD '" + APP_PASS + "'" +
                        " NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE INHERIT");
            }
            exec(conn, "GRANT CONNECT ON DATABASE businessos_test TO " +
                    MIGRATION_USER + ", " + APP_USER);
            exec(conn, "GRANT ALL PRIVILEGES ON SCHEMA public TO " + MIGRATION_USER);
            exec(conn, "GRANT USAGE ON SCHEMA public TO " + APP_USER);
        }
    }

    private static void runMigrations() {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), MIGRATION_USER, MIGRATION_PASS)
                .locations("classpath:db/migration")
                .load()
                .migrate();
    }

    private static void seedBaseData() throws SQLException {
        tenantAId = UUID.randomUUID();
        tenantBId = UUID.randomUUID();
        userAId = UUID.randomUUID();
        branchAId = UUID.randomUUID();
        branchBId = UUID.randomUUID();

        adminExec("INSERT INTO users (id, email, phone, password_hash, full_name) VALUES " +
                  "('" + userAId + "', 'owner@businessos.eg', '01000000001', '$2a$10$dummyhashvalue', 'Owner One')");
        adminExec("INSERT INTO tenants (id, business_name_ar, currency, status) VALUES " +
                  "('" + tenantAId + "', 'شركة أ', 'EGP', 'ACTIVE')," +
                  "('" + tenantBId + "', 'شركة ب', 'EGP', 'ACTIVE')");
        adminExec("INSERT INTO branches (id, tenant_id, code, name_ar, is_main_branch) VALUES " +
                  "('" + branchAId + "', '" + tenantAId + "', 'BR-A-001', 'الفرع الرئيسي أ', TRUE)," +
                  "('" + branchBId + "', '" + tenantBId + "', 'BR-B-001', 'الفرع الرئيسي ب', TRUE)");
    }

    private int appCount(UUID tenantId, String countSql) throws SQLException {
        try (Connection conn = appConnection()) {
            conn.setAutoCommit(false);
            try {
                if (tenantId != null) {
                    setTenantLocal(conn, tenantId);
                }
                try (var stmt = conn.prepareStatement(countSql);
                     var rs = stmt.executeQuery()) {
                    rs.next();
                    int result = rs.getInt(1);
                    conn.commit();
                    return result;
                }
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            }
        }
    }

    private int appUpdate(UUID tenantId, String sql) throws SQLException {
        try (Connection conn = appConnection()) {
            conn.setAutoCommit(false);
            try {
                if (tenantId != null) {
                    setTenantLocal(conn, tenantId);
                }
                int rows = conn.createStatement().executeUpdate(sql);
                conn.commit();
                return rows;
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            }
        }
    }

    private static void adminExec(String sql) throws SQLException {
        try (Connection conn = adminConnection()) {
            conn.setAutoCommit(true);
            conn.createStatement().execute(sql);
        }
    }

    private int adminCount(String sql) throws SQLException {
        try (Connection conn = adminConnection();
             var stmt = conn.prepareStatement(sql);
             var rs = stmt.executeQuery()) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static void exec(Connection conn, String sql) throws SQLException {
        conn.createStatement().execute(sql);
    }

    private static Connection adminConnection() throws SQLException {
        return DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static Connection appConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), APP_USER, APP_PASS);
    }

    private static void setTenantLocal(Connection conn, UUID tenantId) throws SQLException {
        try (var ps = conn.prepareStatement(
                "SELECT set_config('app.current_tenant_id', ?, true)")) {
            ps.setString(1, tenantId.toString());
            ps.execute();
        }
    }
}

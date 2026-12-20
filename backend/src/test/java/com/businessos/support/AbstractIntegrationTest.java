package com.businessos.support;

import com.businessos.common.AuthRateLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/**
 * Base class for full-stack integration tests running against an isolated
 * PostgreSQL 17 Testcontainer with dual-role separation:
 * <ul>
 *   <li>Flyway runs migrations as {@code businessos_migration} (BYPASSRLS).</li>
 *   <li>Spring Boot HikariCP runs all application SQL as {@code businessos_app}
 *       (NOSUPERUSER, NOBYPASSRLS, non-owner).</li>
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
public abstract class AbstractIntegrationTest {

    protected static final String MIGRATION_USER = "businessos_migration";
    protected static final String MIGRATION_PASS = "migration_test_secret";

    protected static final String APP_USER = "businessos_app";
    protected static final String APP_PASS = "app_test_secret";

    protected record TestPostgres(String jdbcUrl, String username, String password) {
        public String getJdbcUrl() { return jdbcUrl; }
        public String getUsername() { return username; }
        public String getPassword() { return password; }
    }

    protected static final TestPostgres POSTGRES = startPostgres();

    private static TestPostgres startPostgres() {
        String local = System.getenv("DAFQORA_TEST_DATABASE_URL");
        if (local != null && !local.isBlank()) {
            if (!local.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]{1,5}/businessos_it")) {
                throw new IllegalArgumentException("Integration tests require a dedicated loopback businessos_it database");
            }
            return new TestPostgres(local,
                    System.getenv().getOrDefault("DAFQORA_TEST_DB_ADMIN", "businessos_admin"),
                    System.getenv().getOrDefault("DAFQORA_TEST_DB_PASSWORD", ""));
        }
        PostgreSQLContainer<?> container = new PostgreSQLContainer<>("postgres:17-alpine")
                    .withDatabaseName("businessos_it")
                    .withUsername("businessos_admin")
                    .withPassword("admin_test_secret");
        container.start();
        return new TestPostgres(container.getJdbcUrl(), container.getUsername(), container.getPassword());
    }

    static { provisionRoles(); }

    @Autowired
    protected AuthRateLimiter authRateLimiter;

    @BeforeEach
    void resetRateLimiter() {
        authRateLimiter.clearAll();
    }

    private static void provisionRoles() {
        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            conn.setAutoCommit(true);
            conn.createStatement().execute(
                    "DO $$ BEGIN " +
                    "IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + MIGRATION_USER + "') THEN " +
                    "CREATE ROLE " + MIGRATION_USER + " WITH LOGIN PASSWORD '" + MIGRATION_PASS + "' " +
                    "NOSUPERUSER BYPASSRLS NOCREATEDB NOCREATEROLE INHERIT; " +
                    "END IF; END $$;");
            conn.createStatement().execute(
                    "DO $$ BEGIN " +
                    "IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + APP_USER + "') THEN " +
                    "CREATE ROLE " + APP_USER + " WITH LOGIN PASSWORD '" + APP_PASS + "' " +
                    "NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE INHERIT; " +
                    "END IF; END $$;");
            conn.createStatement().execute(
                    "GRANT CONNECT ON DATABASE businessos_it TO " + MIGRATION_USER + ", " + APP_USER);
            conn.createStatement().execute("GRANT ALL PRIVILEGES ON SCHEMA public TO " + MIGRATION_USER);
            conn.createStatement().execute("GRANT USAGE ON SCHEMA public TO " + APP_USER);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to provision test DB roles", e);
        }
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> APP_USER);
        registry.add("spring.datasource.password", () -> APP_PASS);
        registry.add("spring.flyway.url", POSTGRES::getJdbcUrl);
        registry.add("spring.flyway.user", () -> MIGRATION_USER);
        registry.add("spring.flyway.password", () -> MIGRATION_PASS);
        registry.add("app.security.jwt.secret",
                () -> "dGVzdC1qd3Qtc2VjcmV0LWZvci1pbnRlZ3JhdGlvbi10ZXN0cy0yNTYtYml0cy1sb25nIQ==");
    }

    protected static void adminExecSql(String sql) {
        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            conn.setAutoCommit(true);
            conn.createStatement().execute(sql);
        } catch (SQLException e) {
            throw new RuntimeException("Admin SQL failed", e);
        }
    }
}

package com.gorkem.vehicle_inspector.service;

import com.gorkem.vehicle_inspector.entity.*;
import com.gorkem.vehicle_inspector.mapper.DamageInspectionMapper;
import com.gorkem.vehicle_inspector.repository.*;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.context.annotation.*;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.*;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.file.*;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Synthetic data only; refuses connections outside the explicitly named local test database. */
@EnabledIfSystemProperty(named = "privacy.test.jdbc-url",
        matches = "jdbc:postgresql://(127\\.0\\.0\\.1|localhost):[0-9]+/authorization_privacy_test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AccountDeletionPrivacyPersistenceTest {
    private static final String SCHEMA = "privacy_deletion_test";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 30, 12, 0);
    private AnnotationConfigApplicationContext app;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private AccountDeletionService deletion;
    private FileStorageService files;
    private User actor;
    private User owner;
    private Vehicle companyVehicle;
    private Long personalVehicleId;

    enum RecordKind {
        INSPECTION("damage_inspections", "user_id", "fk_inspection_user"),
        MAINTENANCE("maintenance_records", "created_by_user_id", "fko3vq8jhaakqmbvlhn7oo0x7y3"),
        REMINDER("vehicle_reminders", "created_by_user_id", "fkgmvvf9r7uytrd3i1dnx9h9wml"),
        MILEAGE("vehicle_mileage_records", "recorded_by_user_id", "fklx3m4spa4ddqanx99t3lwfpnn");

        final String table;
        final String author;
        final String constraint;
        RecordKind(String table, String author, String constraint) {
            this.table = table; this.author = author; this.constraint = constraint;
        }
    }

    private static DriverManagerDataSource dataSource() {
        String url = System.getProperty("privacy.test.jdbc-url", "");
        if (!url.matches("jdbc:postgresql://(127\\.0\\.0\\.1|localhost):[0-9]+/authorization_privacy_test")) {
            throw new IllegalArgumentException("Use only the disposable local authorization_privacy_test database");
        }
        return new DriverManagerDataSource(url + "?currentSchema=" + SCHEMA,
                System.getProperty("privacy.test.username", "postgres"), "");
    }

    @BeforeAll
    void start() throws Exception {
        jdbc = new JdbcTemplate(dataSource());
        jdbc.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        jdbc.execute("CREATE SCHEMA " + SCHEMA);
        // Apply the real constraints. Only the test namespace and unrelated pgvector storage differ.
        try (var paths = Files.list(Path.of("src/main/resources/db/migration"))) {
            for (Path path : paths.filter(p -> p.getFileName().toString().matches("V[0-9]+__.*\\.sql"))
                    .sorted(Comparator.comparingInt(p -> Integer.parseInt(
                            p.getFileName().toString().substring(1).split("__")[0]))).toList()) {
                String sql = Files.readString(path).replace("\uFEFF", "").replace("public.", SCHEMA + ".")
                        .replace("CREATE EXTENSION IF NOT EXISTS vector;", "")
                        .replace("VECTOR(384)", "REAL[]")
                        .replaceAll("(?s)CREATE INDEX idx_ai_knowledge_chunks_embedding.*?;", "");
                jdbc.execute(sql);
            }
        }
        app = new AnnotationConfigApplicationContext(Config.class);
        tx = new TransactionTemplate(app.getBean(PlatformTransactionManager.class));
        deletion = app.getBean(AccountDeletionService.class);
        files = app.getBean(FileStorageService.class);
    }

    @AfterAll
    void close() {
        if (app != null) app.close();
        if (jdbc != null) jdbc.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
    }

    @BeforeEach
    void seed() {
        jdbc.execute("TRUNCATE users, business_accounts CASCADE");
        reset(files);
        tx.executeWithoutResult(status -> {
            var users = app.getBean(UserRepository.class);
            actor = users.save(new User("Former Employee", "former@example.test", "unused"));
            owner = users.save(new User("Owner", "owner@example.test", "unused"));
            var business = app.getBean(BusinessAccountRepository.class).save(new BusinessAccount("Synthetic Company"));
            // The employee has already been removed; the owner and company must remain.
            app.getBean(BusinessMemberRepository.class).save(new BusinessMember(business, owner, BusinessRole.OWNER));
            var vehicles = app.getBean(VehicleRepository.class);
            companyVehicle = vehicles.save(new Vehicle("TESTCOMPANY", "Brand", "Model", 2024, 1000, business));
            Vehicle personal = vehicles.save(new Vehicle("TESTPRIVATE", "Brand", "Model", 2024, 1000, actor));
            personal.setArchived(true);
            personalVehicleId = personal.getId();
            DamageInspection inspection = new DamageInspection(personal, actor, InspectionStatus.COMPLETED);
            inspection.setImagePath("private-detail.jpg");
            inspection.setContextImagePath("private-overview.jpg");
            app.getBean(DamageInspectionRepository.class).save(inspection);
        });
    }

    private long saveCompanyRecord(RecordKind kind, User author) {
        return tx.execute(status -> switch (kind) {
            case INSPECTION -> {
                var inspection = new DamageInspection(companyVehicle, author, InspectionStatus.COMPLETED);
                inspection.setImagePath("company-detail.jpg");
                yield app.getBean(DamageInspectionRepository.class).save(inspection).getId();
            }
            case MAINTENANCE -> app.getBean(MaintenanceRecordRepository.class).save(new MaintenanceRecord(
                    companyVehicle, author, MaintenanceType.ENGINE_OIL, NOW.toLocalDate(), 1000,
                    null, "Company history", null, null, NOW)).getId();
            case REMINDER -> app.getBean(VehicleReminderRepository.class).save(new VehicleReminder(
                    companyVehicle, author, ReminderType.CUSTOM, "Company reminder", NOW.toLocalDate(),
                    null, "Company history", NOW)).getId();
            case MILEAGE -> app.getBean(VehicleMileageRecordRepository.class).save(new VehicleMileageRecord(
                    companyVehicle, author, 900, 1000, NOW)).getId();
        });
    }

    @ParameterizedTest
    @EnumSource(RecordKind.class)
    void formerEmployeeCanErasePersonalAccountWithoutErasingCompanyHistory(RecordKind kind) {
        long record = saveCompanyRecord(kind, actor);
        long unrelatedRecord = saveCompanyRecord(kind, owner);

        deletion.deleteAccount(actor.getEmail());

        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM users WHERE id=?", Integer.class, actor.getId()));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM vehicles WHERE id=?", Integer.class, personalVehicleId));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM " + kind.table + " WHERE id=? AND "
                + kind.author + " IS NULL AND vehicle_id=?", Integer.class, record, companyVehicle.getId()));
        assertEquals(owner.getId(), jdbc.queryForObject("SELECT " + kind.author + " FROM " + kind.table
                + " WHERE id=?", Long.class, unrelatedRecord));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM business_members WHERE user_id=?", Integer.class, owner.getId()));
        verify(files).deleteStoredFile("private-detail.jpg");
        verify(files).deleteStoredFile("private-overview.jpg");
        verifyNoMoreInteractions(files);

        tx.executeWithoutResult(status -> {
            if (kind == RecordKind.INSPECTION) {
                var response = DamageInspectionMapper.toResponse(app.getBean(DamageInspectionRepository.class)
                        .findById(record).orElseThrow(), null);
                assertNull(response.getUserId());
                assertEquals("company-detail.jpg", response.getImagePath());
            } else if (kind == RecordKind.MAINTENANCE) {
                var service = new MaintenanceService(null, null, null, null, null);
                var response = service.toResponse(app.getBean(MaintenanceRecordRepository.class).findById(record).orElseThrow());
                assertNull(response.createdByUserId());
                assertEquals("Silinmiş kullanıcı", response.createdByName());
                assertEquals("Company history", response.note());
            } else if (kind == RecordKind.REMINDER) {
                var service = new ReminderService(null, null, null, null, null, Clock.systemUTC());
                var response = service.toResponse(app.getBean(VehicleReminderRepository.class).findById(record).orElseThrow(), 1000);
                assertNull(response.createdByUserId());
                assertEquals("Silinmiş kullanıcı", response.createdByName());
                assertEquals("Company history", response.note());
            }
        });
    }

    @Test
    void migrationPreservesExistingRowsAndAttribution() throws Exception {
        for (RecordKind kind : RecordKind.values()) {
            saveCompanyRecord(kind, actor);
            saveCompanyRecord(kind, owner);
        }
        String migration = Files.readString(Path.of(
                "src/main/resources/db/migration/V22__preserve_company_history_on_account_deletion.sql"));
        tx.executeWithoutResult(status -> {
            // Recreate the original V1 constraints with populated tables, then run the upgrade.
            var before = new LinkedHashMap<RecordKind, List<Map<String, Object>>>();
            for (RecordKind kind : RecordKind.values()) {
                jdbc.execute("ALTER TABLE " + kind.table + " DROP CONSTRAINT " + kind.constraint);
                jdbc.execute("ALTER TABLE " + kind.table + " ALTER COLUMN " + kind.author + " SET NOT NULL");
                jdbc.execute("ALTER TABLE " + kind.table + " ADD CONSTRAINT " + kind.constraint
                        + " FOREIGN KEY (" + kind.author + ") REFERENCES users(id)");
                before.put(kind, jdbc.queryForList("SELECT * FROM " + kind.table + " ORDER BY id"));
            }
            var usersBefore = jdbc.queryForList("SELECT * FROM users ORDER BY id");
            jdbc.execute(migration);
            for (RecordKind kind : RecordKind.values()) {
                assertEquals(before.get(kind), jdbc.queryForList("SELECT * FROM " + kind.table + " ORDER BY id"));
            }
            assertEquals(usersBefore, jdbc.queryForList("SELECT * FROM users ORDER BY id"));
            status.setRollbackOnly();
        });
    }

    @Test
    void rollbackKeepsAccountCompanyAttributionAndPersonalFiles() {
        long record = saveCompanyRecord(RecordKind.INSPECTION, actor);
        assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(status -> {
            deletion.deleteAccount(actor.getEmail());
            // Force the FK effects too, before deliberately rolling back.
            app.getBean(UserRepository.class).flush();
            throw new IllegalStateException("synthetic rollback");
        }));
        assertEquals(actor.getId(), jdbc.queryForObject("SELECT user_id FROM damage_inspections WHERE id=?", Long.class, record));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM users WHERE id=?", Integer.class, actor.getId()));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM vehicles WHERE id=?", Integer.class, personalVehicleId));
        verifyNoInteractions(files);
    }

    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = UserRepository.class)
    @Import(AccountDeletionService.class)
    static class Config {
        @Bean DataSource dataSource() { return AccountDeletionPrivacyPersistenceTest.dataSource(); }
        @Bean LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setPackagesToScan(User.class.getPackageName());
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "validate"));
            return factory;
        }
        @Bean PlatformTransactionManager transactionManager(EntityManagerFactory factory) { return new JpaTransactionManager(factory); }
        @Bean FileStorageService fileStorageService() { return mock(FileStorageService.class); }
    }
}

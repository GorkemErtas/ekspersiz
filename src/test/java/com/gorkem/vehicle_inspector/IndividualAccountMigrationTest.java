package com.gorkem.vehicle_inspector;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="credit.test.jdbc-url", matches="jdbc:postgresql://(127\\.0\\.0\\.1|localhost):[0-9]+/credit_system_test")
class IndividualAccountMigrationTest {
    private final CreditWalletPersistenceTest fixture = new CreditWalletPersistenceTest();
    private JdbcTemplate jdbc;
    private Flyway flyway;

    @BeforeEach void prepare() throws Exception {
        fixture.schema(22);
        jdbc = fixture.jdbc;
        flyway = Flyway.configure().dataSource(jdbc.getDataSource()).schemas("credit_wallet_test")
                .baselineOnMigrate(true).baselineVersion("22").target("23").load();
    }

    @AfterEach void cleanup() { fixture.cleanup(); }

    @Test void preflightAndMigrationPreserveIndividualHistory() throws Exception {
        jdbc.update("""
                INSERT INTO damage_inspections(user_id,vehicle_id,created_at,status,report_status,report_message)
                SELECT 8001,min(id),CURRENT_TIMESTAMP,'COMPLETED','COMPLETED','paid report' FROM vehicles
                """);
        jdbc.update("""
                INSERT INTO inspection_reports(inspection_id,generated_at,title,disclaimer,summary,damage_description,repair_recommendation)
                SELECT id,CURRENT_TIMESTAMP,'Title','Notice','Summary','Dent','Repair' FROM damage_inspections
                """);
        var documents = jdbc.queryForList("SELECT * FROM inspection_reports");
        var reports = jdbc.queryForList("SELECT * FROM damage_inspections");
        var vehicles = jdbc.queryForList("SELECT user_id,id,plate FROM vehicles ORDER BY id");
        var users = jdbc.queryForList("SELECT * FROM users");
        var wallets = jdbc.queryForList("SELECT * FROM credit_wallets ORDER BY account_id,resource");
        var purchases = jdbc.queryForList("SELECT * FROM credit_purchases");
        var ledger = jdbc.queryForList("SELECT * FROM credit_events ORDER BY event_key");
        jdbc.execute(Files.readString(Path.of("ops/individual-account-preflight.sql")));
        assertEquals(1, flyway.migrate().migrationsExecuted);
        flyway.validate();
        assertNull(jdbc.queryForObject("SELECT to_regclass('credit_wallet_test.business_accounts')",String.class));
        assertEquals(users, jdbc.queryForList("SELECT * FROM users"));
        assertEquals(vehicles, jdbc.queryForList("SELECT user_id,id,plate FROM vehicles ORDER BY id"));
        assertEquals(documents, jdbc.queryForList("SELECT * FROM inspection_reports"));
        assertEquals(reports, jdbc.queryForList("SELECT * FROM damage_inspections"));
        assertEquals(wallets, jdbc.queryForList("SELECT * FROM credit_wallets ORDER BY account_id,resource"));
        assertEquals(purchases, jdbc.queryForList("SELECT * FROM credit_purchases"));
        assertEquals(ledger, jdbc.queryForList("SELECT * FROM credit_events ORDER BY event_key"));
    }

    private void assertBlocked() {
        var error = assertThrows(FlywayException.class, flyway::migrate);
        assertTrue(error.getMessage().contains("Individual cutover blocked"), error::getMessage);
        assertEquals("22", flyway.info().current().getVersion().getVersion());
    }

    @Test void rollbackLeavesCompanyVehicleAndUnusedBalanceIntact() {
        jdbc.update("INSERT INTO business_accounts(id,company_name,created_at) VALUES (123,'Example',CURRENT_TIMESTAMP)");
        jdbc.update("UPDATE vehicles SET business_account_id=123 WHERE plate='LEGACY0'");
        jdbc.update("INSERT INTO credit_accounts(id,business_id) VALUES ('business:123',123)");
        jdbc.update("INSERT INTO credit_wallets(account_id,resource,permanent) VALUES ('business:123','ANALYSIS',5)");
        assertBlocked();
        assertEquals(123L, jdbc.queryForObject("SELECT business_account_id FROM vehicles WHERE plate='LEGACY0'",Long.class));
        assertEquals(5L, jdbc.queryForObject("SELECT permanent FROM credit_wallets WHERE account_id='business:123'",Long.class));
    }

    @Test void orphanedFinancialRecordBlocksEvenWithoutAnAccount() {
        jdbc.update("UPDATE credit_purchases SET product_id='eksper_analysis_5_business'");
        assertBlocked();
        assertEquals("eksper_analysis_5_business", jdbc.queryForObject("SELECT product_id FROM credit_purchases",String.class));
    }

    @Test void inFlightWorkMustDrainBeforeContract() {
        jdbc.update("""
                INSERT INTO credit_reservations(token,account_id,user_id,resource,operation_key,request_hash,permanent,periodic,state,expires_at)
                VALUES(gen_random_uuid(),'user:8001',8001,'ANALYSIS','pending','digest',1,0,'RESERVED',CURRENT_TIMESTAMP+INTERVAL '1 hour')
                """);
        assertBlocked();
        assertEquals("RESERVED", jdbc.queryForObject("SELECT state FROM credit_reservations",String.class));
    }
}

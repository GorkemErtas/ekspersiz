package com.gorkem.vehicle_inspector;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.util.Comparator;

/** Replay migrations in a disposable schema. The standalone test server lacks pgvector. */
public final class TestSchema {
    private TestSchema() {}

    public static void install(DataSource source, String schema) {
        if (!schema.equals("inspection_test") && !schema.equals("privacy_deletion_test"))
            throw new IllegalArgumentException("Unexpected test schema");
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        jdbc.execute("CREATE SCHEMA " + schema);
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        try (var files = Files.list(Path.of("src/main/resources/db/migration"))) {
            for (Path file : files.filter(p -> p.getFileName().toString().matches("V[0-9]+__.*\\.sql"))
                    .sorted(Comparator.comparingInt(p -> Integer.parseInt(
                            p.getFileName().toString().substring(1).split("__")[0]))).toList()) {
                String sql = Files.readString(file).replace("\uFEFF", "").replace("public.", schema + ".")
                        .replace("CREATE EXTENSION IF NOT EXISTS vector;", "")
                        .replace("VECTOR(384)", "REAL[]")
                        .replaceAll("(?s)CREATE INDEX idx_ai_knowledge_chunks_embedding.*?;", "");
                transactions.executeWithoutResult(status -> jdbc.execute(sql));
            }
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }
}

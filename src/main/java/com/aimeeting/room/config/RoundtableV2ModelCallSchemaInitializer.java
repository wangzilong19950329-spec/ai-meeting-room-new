package com.aimeeting.room.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Additive migration; a DML-only deployment can start and report missing schema at use time. */
@Component
@Slf4j
public class RoundtableV2ModelCallSchemaInitializer {
    private static final String TABLE = "ai_meeting_v2_model_call";
    private static final String MIGRATION = "sql/migrate-meeting-v2-model-call-20261202.sql";
    private final DataSource dataSource;

    public RoundtableV2ModelCallSchemaInitializer(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @PostConstruct
    public void ensureSchema() {
        try (Connection connection = dataSource.getConnection()) {
            String product = connection.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT);
            // H2 uses schema-local.sql, as do the other meeting schema initializers.
            if (!product.contains("mysql") && !product.contains("mariadb")) return;
            if (!hasTable(connection)) {
                new ResourceDatabasePopulator(new ClassPathResource(MIGRATION)).execute(dataSource);
            }
            requireReady();
        } catch (SQLException | RuntimeException unavailable) {
            log.warn("Roundtable call schema is not ready ({}); apply {} before making model calls.",
                    unavailable.getClass().getSimpleName(), MIGRATION);
        }
    }

    public boolean hasTable() {
        try (Connection connection = dataSource.getConnection()) {
            return hasTable(connection);
        } catch (SQLException unavailable) {
            throw new IllegalStateException("无法检查圆桌调用记录表", unavailable);
        }
    }

    public void requireReady() {
        try (Connection connection = dataSource.getConnection()) {
            Set<String> columns = new HashSet<>();
            String table = physicalName(connection);
            try (ResultSet rows = connection.getMetaData().getColumns(connection.getCatalog(), null, table, "%")) {
                while (rows.next()) columns.add(rows.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
            }
            List<String> required = List.of("id", "meeting_id", "run_epoch", "sequence_number", "stage", "member_id",
                    "model", "system_text", "prompt_text", "raw_reply", "status", "error_message", "duration_ms",
                    "attempt", "parent_call_id", "gmt_create");
            if (!columns.containsAll(required) || !hasSequenceKey(connection, table)) {
                throw new IllegalStateException("圆桌调用记录表未就绪，请执行 " + MIGRATION);
            }
        } catch (SQLException unavailable) {
            throw new IllegalStateException("无法检查圆桌调用记录表", unavailable);
        }
    }

    private static boolean hasTable(Connection connection) throws SQLException {
        try (ResultSet rows = connection.getMetaData().getTables(connection.getCatalog(), null,
                physicalName(connection), new String[]{"TABLE"})) {
            return rows.next();
        }
    }

    private static boolean hasSequenceKey(Connection connection, String table) throws SQLException {
        Map<String, Map<Integer, String>> indexes = new HashMap<>();
        try (ResultSet rows = connection.getMetaData().getIndexInfo(connection.getCatalog(), null, table, true, false)) {
            while (rows.next()) {
                String name = rows.getString("INDEX_NAME");
                String column = rows.getString("COLUMN_NAME");
                if (name != null && column != null && !rows.getBoolean("NON_UNIQUE")) {
                    indexes.computeIfAbsent(name, ignored -> new TreeMap<>())
                            .put(rows.getInt("ORDINAL_POSITION"), column.toLowerCase(Locale.ROOT));
                }
            }
        }
        return indexes.values().stream().anyMatch(index -> new ArrayList<>(index.values())
                .equals(List.of("meeting_id", "sequence_number")));
    }

    private static String physicalName(Connection connection) throws SQLException {
        return connection.getMetaData().storesUpperCaseIdentifiers() ? TABLE.toUpperCase(Locale.ROOT) : TABLE;
    }
}

package com.searchnightmare.engine;

import com.searchnightmare.config.NightmareProperties;
import com.searchnightmare.domain.EngineType;
import com.searchnightmare.domain.KeywordRecord;
import com.searchnightmare.domain.SearchFilter;
import com.searchnightmare.domain.SearchResult;
import org.postgresql.PGConnection;
import org.postgresql.copy.CopyManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.StringReader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * PostgreSQL 17 adapter using:
 * - LIST partitioning by analysis_id
 * - Native COPY protocol via PGConnection.getCopyAPI()
 * - Parallel creation of 8 GIN pg_trgm indexes after bulk ingestion
 */
@Component
public class PostgresTrgmAdapter implements SearchEngineAdapter {

    private static final Logger log = LoggerFactory.getLogger(PostgresTrgmAdapter.class);
    private static final List<String> TEXT_COLUMNS = List.of(
            "keyword", "seed_term", "category_path", "brand",
            "geo_target", "campaign_tag", "landing_url", "ad_snippet"
    );

    private final NightmareProperties.JdbcEngine cfg;

    public PostgresTrgmAdapter(NightmareProperties props) {
        this.cfg = props.getEngines().getPostgres();
    }

    @Override
    public EngineType type() {
        return EngineType.POSTGRES_TRGM;
    }

    protected Connection getConnection() throws Exception {
        DriverManager.setLoginTimeout(3);
        return DriverManager.getConnection(cfg.getUrl(), cfg.getUsername(), cfg.getPassword());
    }

    @Override
    public boolean isAvailable() {
        try (Connection c = getConnection(); Statement s = c.createStatement()) {
            s.execute("SELECT 1");
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public void resetSchema(int numAnalyses) throws Exception {
        try (Connection c = getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE EXTENSION IF NOT EXISTS pg_trgm");
            s.execute("DROP TABLE IF EXISTS keyword_records CASCADE");
            s.execute("""
                    CREATE TABLE keyword_records (
                        id BIGINT NOT NULL,
                        analysis_id INT NOT NULL,
                        keyword TEXT NOT NULL,
                        seed_term TEXT NOT NULL,
                        category_path TEXT NOT NULL,
                        brand TEXT NOT NULL,
                        geo_target TEXT NOT NULL,
                        campaign_tag TEXT NOT NULL,
                        landing_url TEXT NOT NULL,
                        ad_snippet TEXT NOT NULL,
                        search_volume INT NOT NULL,
                        cpc_cents INT NOT NULL,
                        competition DOUBLE PRECISION NOT NULL,
                        estimated_clicks INT NOT NULL
                    ) PARTITION BY LIST (analysis_id)
                    """);
            for (int i = 1; i <= Math.max(1, numAnalyses); i++) {
                s.execute("CREATE TABLE keyword_records_p" + i + " PARTITION OF keyword_records FOR VALUES IN (" + i + ")");
            }
            s.execute("CREATE TABLE keyword_records_default PARTITION OF keyword_records DEFAULT");
        }
    }

    @Override
    public void ensureAnalysisPartition(int analysisId) throws Exception {
        try (Connection c = getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE EXTENSION IF NOT EXISTS pg_trgm");
            s.execute("""
                    CREATE TABLE IF NOT EXISTS keyword_records (
                        id BIGINT NOT NULL,
                        analysis_id INT NOT NULL,
                        keyword TEXT NOT NULL,
                        seed_term TEXT NOT NULL,
                        category_path TEXT NOT NULL,
                        brand TEXT NOT NULL,
                        geo_target TEXT NOT NULL,
                        campaign_tag TEXT NOT NULL,
                        landing_url TEXT NOT NULL,
                        ad_snippet TEXT NOT NULL,
                        search_volume INT NOT NULL,
                        cpc_cents INT NOT NULL,
                        competition DOUBLE PRECISION NOT NULL,
                        estimated_clicks INT NOT NULL
                    ) PARTITION BY LIST (analysis_id)
                    """);
            s.execute("CREATE TABLE IF NOT EXISTS keyword_records_default PARTITION OF keyword_records DEFAULT");
            try {
                s.execute("CREATE TABLE IF NOT EXISTS keyword_records_p" + analysisId +
                        " PARTITION OF keyword_records FOR VALUES IN (" + analysisId + ")");
            } catch (Exception ignored) {
                // If default partition already holds rows for this analysisId, fallback gracefully
            }
        }
    }

    @Override
    public long loadFromCsv(Path csvPath, int numAnalyses) throws Exception {
        try (Connection c = getConnection();
             BufferedReader reader = Files.newBufferedReader(csvPath, StandardCharsets.UTF_8)) {
            PGConnection pgConn = c.unwrap(PGConnection.class);
            CopyManager copyManager = pgConn.getCopyAPI();
            String copySql = """
                    COPY keyword_records (
                        id, analysis_id, keyword, seed_term, category_path, brand,
                        geo_target, campaign_tag, landing_url, ad_snippet,
                        search_volume, cpc_cents, competition, estimated_clicks
                    ) FROM STDIN WITH (FORMAT csv, HEADER true)
                    """;
            return copyManager.copyIn(copySql, reader);
        }
    }

    @Override
    public void ingestBatch(int analysisId, List<KeywordRecord> batch) throws Exception {
        if (batch == null || batch.isEmpty()) return;
        StringBuilder csv = new StringBuilder(batch.size() * 220);
        for (KeywordRecord rec : batch) {
            csv.append(rec.toCsvRow()).append('\n');
        }
        try (Connection c = getConnection()) {
            PGConnection pgConn = c.unwrap(PGConnection.class);
            CopyManager copyManager = pgConn.getCopyAPI();
            String copySql = """
                    COPY keyword_records (
                        id, analysis_id, keyword, seed_term, category_path, brand,
                        geo_target, campaign_tag, landing_url, ad_snippet,
                        search_volume, cpc_cents, competition, estimated_clicks
                    ) FROM STDIN WITH (FORMAT csv)
                    """;
            copyManager.copyIn(copySql, new StringReader(csv.toString()));
        }
    }

    @Override
    public long buildIndexes() throws Exception {
        long start = System.nanoTime();
        // PostgreSQL GIN build is single-threaded per index; build 4 columns in parallel across connections
        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            List<Future<?>> futures = new ArrayList<>();
            for (String col : TEXT_COLUMNS) {
                futures.add(pool.submit(() -> {
                    try (Connection c = getConnection(); Statement s = c.createStatement()) {
                        s.execute("SET maintenance_work_mem = '512MB'");
                        String sql = "CREATE INDEX IF NOT EXISTS idx_kr_trgm_" + col +
                                " ON keyword_records USING gin (" + col + " gin_trgm_ops)";
                        log.info("[postgres] Building index on {}...", col);
                        s.execute(sql);
                    } catch (Exception e) {
                        throw new RuntimeException("Failed to create GIN index on " + col, e);
                    }
                }));
            }
            futures.add(pool.submit(() -> {
                try (Connection c = getConnection(); Statement s = c.createStatement()) {
                    s.execute("CREATE INDEX IF NOT EXISTS idx_kr_sort_vol ON keyword_records (search_volume DESC, id DESC)");
                } catch (Exception e) {
                    throw new RuntimeException("Failed to create sort index", e);
                }
            }));
            for (Future<?> f : futures) {
                f.get();
            }
        }
        try (Connection c = getConnection(); Statement s = c.createStatement()) {
            s.execute("ANALYZE keyword_records");
        }
        return (System.nanoTime() - start) / 1_000_000L;
    }

    @Override
    public SearchResult search(SearchFilter filter) throws Exception {
        long start = System.nanoTime();
        List<Object> params = new ArrayList<>();
        String where = buildWhereClause(filter, params);

        String dataSql = "SELECT id, analysis_id, keyword, seed_term, category_path, brand, " +
                "geo_target, campaign_tag, landing_url, ad_snippet, search_volume, cpc_cents, competition, estimated_clicks " +
                "FROM keyword_records " + where +
                " ORDER BY " + filter.safeSortColumn() + " " + filter.safeSortDir() + ", id DESC " +
                "LIMIT ? OFFSET ?";

        List<KeywordRecord> rows = new ArrayList<>();
        long totalMatches = -1;
        SearchResult.AggregateStats aggs = null;
        String explainPlan = null;

        try (Connection c = getConnection()) {
            if (filter.safeLimit() > 0) {
                try (PreparedStatement ps = c.prepareStatement(dataSql)) {
                    int idx = bindParams(ps, params);
                    ps.setInt(idx++, filter.safeLimit());
                    ps.setInt(idx, filter.safeOffset());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            rows.add(mapRow(rs));
                        }
                    }
                }
            }

            if (filter.includeAggregates()) {
                String aggSql = "SELECT COUNT(*), COALESCE(AVG(cpc_cents), 0), COALESCE(SUM(search_volume), 0), " +
                        "COALESCE(SUM(estimated_clicks), 0), COALESCE(AVG(competition), 0) " +
                        "FROM keyword_records " + where;
                try (PreparedStatement ps = c.prepareStatement(aggSql)) {
                    bindParams(ps, params);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            totalMatches = rs.getLong(1);
                            aggs = new SearchResult.AggregateStats(
                                    totalMatches, rs.getDouble(2), rs.getLong(3), rs.getLong(4), rs.getDouble(5));
                        }
                    }
                }
            } else if (filter.includeCount()) {
                String countSql = "SELECT COUNT(*) FROM keyword_records " + where;
                try (PreparedStatement ps = c.prepareStatement(countSql)) {
                    bindParams(ps, params);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            totalMatches = rs.getLong(1);
                        }
                    }
                }
            }

            if (filter.includeExplain()) {
                StringBuilder plan = new StringBuilder();
                try (PreparedStatement ps = c.prepareStatement("EXPLAIN (ANALYZE, BUFFERS) " + dataSql)) {
                    int idx = bindParams(ps, params);
                    ps.setInt(idx++, Math.max(1, filter.safeLimit()));
                    ps.setInt(idx, filter.safeOffset());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            plan.append(rs.getString(1)).append('\n');
                        }
                    }
                }
                explainPlan = plan.toString();
            }
        }

        double elapsedMs = (System.nanoTime() - start) / 1_000_000.0;
        return new SearchResult(
                type().id(),
                type().displayName(),
                rows,
                totalMatches,
                true,
                elapsedMs,
                aggs,
                formatDisplaySql(dataSql, params, filter.safeLimit(), filter.safeOffset()),
                explainPlan
        );
    }

    @Override
    public long streamCsvExport(SearchFilter filter, Writer writer, int maxRows) throws Exception {
        List<Object> params = new ArrayList<>();
        String where = buildWhereClause(filter, params);
        String sql = "SELECT id, analysis_id, keyword, seed_term, category_path, brand, " +
                "geo_target, campaign_tag, landing_url, ad_snippet, search_volume, cpc_cents, competition, estimated_clicks " +
                "FROM keyword_records " + where +
                " ORDER BY " + filter.safeSortColumn() + " " + filter.safeSortDir() + ", id DESC LIMIT ?";

        writer.write(KeywordRecord.csvHeader());
        writer.write('\n');
        long count = 0;

        try (Connection c = getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setFetchSize(2000);
                int idx = bindParams(ps, params);
                ps.setInt(idx, maxRows);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        writer.write(mapRow(rs).toCsvRow());
                        writer.write('\n');
                        count++;
                    }
                }
            }
            c.commit();
        }
        writer.flush();
        return count;
    }

    @Override
    public StorageStats storageStats() throws Exception {
        try (Connection c = getConnection(); Statement s = c.createStatement()) {
            long rowCount = 0;
            try (ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM keyword_records")) {
                if (rs.next()) rowCount = rs.getLong(1);
            } catch (Exception e) {
                return new StorageStats(0, 0, 0, 0);
            }
            String sizeSql = """
                    SELECT
                        COALESCE(SUM(pg_table_size(c.oid)), 0) AS data_bytes,
                        COALESCE(SUM(pg_indexes_size(c.oid)), 0) AS index_bytes,
                        COALESCE(SUM(pg_total_relation_size(c.oid)), 0) AS total_bytes
                    FROM pg_inherits i
                    JOIN pg_class c ON c.oid = i.inhrelid
                    JOIN pg_class p ON p.oid = i.inhparent
                    WHERE p.relname = 'keyword_records'
                    """;
            try (ResultSet rs = s.executeQuery(sizeSql)) {
                if (rs.next()) {
                    long data = rs.getLong(1);
                    long idx = rs.getLong(2);
                    long total = rs.getLong(3);
                    if (total == 0) {
                        try (ResultSet rs2 = s.executeQuery(
                                "SELECT pg_table_size('keyword_records'), pg_indexes_size('keyword_records'), pg_total_relation_size('keyword_records')")) {
                            if (rs2.next()) {
                                return new StorageStats(rowCount, rs2.getLong(1), rs2.getLong(2), rs2.getLong(3));
                            }
                        }
                    }
                    return new StorageStats(rowCount, data, idx, total);
                }
            }
            return new StorageStats(rowCount, 0, 0, 0);
        }
    }

    private String buildWhereClause(SearchFilter filter, List<Object> params) {
        List<String> clauses = new ArrayList<>();
        if (filter.analysisId() != null) {
            clauses.add("analysis_id = ?");
            params.add(filter.analysisId());
        }
        for (Map.Entry<String, String> entry : filter.activeTextFilters().entrySet()) {
            clauses.add(entry.getKey() + " ILIKE ?");
            params.add("%" + escapeLike(entry.getValue()) + "%");
        }
        return clauses.isEmpty() ? "" : "WHERE " + String.join(" AND ", clauses);
    }

    private static String escapeLike(String val) {
        return val.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static int bindParams(PreparedStatement ps, List<Object> params) throws Exception {
        int idx = 1;
        for (Object p : params) {
            if (p instanceof Integer i) {
                ps.setInt(idx++, i);
            } else {
                ps.setString(idx++, p.toString());
            }
        }
        return idx;
    }

    private static KeywordRecord mapRow(ResultSet rs) throws Exception {
        return new KeywordRecord(
                rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                rs.getString(9), rs.getString(10), rs.getInt(11), rs.getInt(12),
                rs.getDouble(13), rs.getInt(14)
        );
    }

    private static String formatDisplaySql(String sql, List<Object> params, int limit, int offset) {
        String out = sql;
        for (Object p : params) {
            String replacement = (p instanceof Number) ? p.toString() : "'" + p.toString().replace("'", "''") + "'";
            out = out.replaceFirst("\\?", java.util.regex.Matcher.quoteReplacement(replacement));
        }
        out = out.replaceFirst("\\?", String.valueOf(limit));
        out = out.replaceFirst("\\?", String.valueOf(offset));
        return out;
    }
}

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
import java.util.Locale;
import java.util.Map;

/**
 * PostgreSQL + ParadeDB (pg_search BM25 powered by Rust Tantivy) adapter.
 * Uses a single unified BM25 index across all 8 text columns + numeric columns,
 * queried with Tantivy regex/wildcard or token operators inside standard SQL.
 */
@Component
public class ParadeDbAdapter implements SearchEngineAdapter {

    private static final Logger log = LoggerFactory.getLogger(ParadeDbAdapter.class);
    private final NightmareProperties.JdbcEngine cfg;

    public ParadeDbAdapter(NightmareProperties props) {
        this.cfg = props.getEngines().getParadedb();
    }

    @Override
    public EngineType type() {
        return EngineType.PARADEDB;
    }

    private Connection getConnection() throws Exception {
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
            s.execute("CREATE EXTENSION IF NOT EXISTS pg_search");
            s.execute("DROP TABLE IF EXISTS keyword_records CASCADE");
            s.execute("""
                    CREATE TABLE keyword_records (
                        id BIGINT PRIMARY KEY,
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
                    )
                    """);
        }
    }

    @Override
    public void ensureAnalysisPartition(int analysisId) throws Exception {
        try (Connection c = getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE EXTENSION IF NOT EXISTS pg_search");
            s.execute("""
                    CREATE TABLE IF NOT EXISTS keyword_records (
                        id BIGINT PRIMARY KEY,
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
                    )
                    """);
        }
    }

    @Override
    public long loadFromCsv(Path csvPath, int numAnalyses) throws Exception {
        try (Connection c = getConnection();
             BufferedReader reader = Files.newBufferedReader(csvPath, StandardCharsets.UTF_8)) {
            PGConnection pgConn = c.unwrap(PGConnection.class);
            CopyManager copyManager = pgConn.getCopyAPI();
            return copyManager.copyIn("""
                    COPY keyword_records (
                        id, analysis_id, keyword, seed_term, category_path, brand,
                        geo_target, campaign_tag, landing_url, ad_snippet,
                        search_volume, cpc_cents, competition, estimated_clicks
                    ) FROM STDIN WITH (FORMAT csv, HEADER true)
                    """, reader);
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
            pgConn.getCopyAPI().copyIn("""
                    COPY keyword_records (
                        id, analysis_id, keyword, seed_term, category_path, brand,
                        geo_target, campaign_tag, landing_url, ad_snippet,
                        search_volume, cpc_cents, competition, estimated_clicks
                    ) FROM STDIN WITH (FORMAT csv)
                    """, new StringReader(csv.toString()));
        }
    }

    @Override
    public long buildIndexes() throws Exception {
        long start = System.nanoTime();
        try (Connection c = getConnection(); Statement s = c.createStatement()) {
            log.info("[paradedb] Building BM25 index via pg_search...");
            s.execute("""
                    CREATE INDEX IF NOT EXISTS idx_kr_bm25 ON keyword_records
                    USING bm25 (
                        id, analysis_id, keyword, seed_term, category_path, brand,
                        geo_target, campaign_tag, landing_url, ad_snippet,
                        search_volume, cpc_cents, competition, estimated_clicks
                    )
                    WITH (key_field = 'id')
                    """);
            s.execute("CREATE INDEX IF NOT EXISTS idx_kr_sort_vol ON keyword_records (search_volume DESC, id DESC)");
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
            try (ResultSet rs = s.executeQuery(
                    "SELECT pg_table_size('keyword_records'), pg_indexes_size('keyword_records'), pg_total_relation_size('keyword_records')")) {
                if (rs.next()) {
                    return new StorageStats(rowCount, rs.getLong(1), rs.getLong(2), rs.getLong(3));
                }
            }
            return new StorageStats(rowCount, 0, 0, 0);
        }
    }

    /**
     * Uses ParadeDB's BM25 Tantivy regex operator (col @@@ pdb.regex('.*val.*'))
     * for case-insensitive exact substring matching across tokens (including underscored
     * campaign tags, URLs, and 2-char prefixes), falling back to ILIKE for multi-word phrases.
     */
    private String buildWhereClause(SearchFilter filter, List<Object> params) {
        List<String> clauses = new ArrayList<>();
        if (filter.analysisId() != null) {
            clauses.add("analysis_id = ?");
            params.add(filter.analysisId());
        }
        for (Map.Entry<String, String> entry : filter.activeTextFilters().entrySet()) {
            String col = entry.getKey();
            String val = entry.getValue().toLowerCase(Locale.ROOT);
            if (!val.contains(" ") && !val.contains(">") && !val.contains("/")) {
                clauses.add(col + " @@@ pdb.regex(?)");
                params.add(".*" + escapeRegex(val) + ".*");
            } else {
                clauses.add(col + " ILIKE ?");
                params.add("%" + val.replace("%", "\\%").replace("_", "\\_") + "%");
            }
        }
        return clauses.isEmpty() ? "" : "WHERE " + String.join(" AND ", clauses);
    }

    private static String escapeRegex(String input) {
        StringBuilder sb = new StringBuilder(input.length() + 8);
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if ("\\.^$|?*+()[]{}".indexOf(c) >= 0) {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static int bindParams(PreparedStatement ps, List<Object> params) throws Exception {
        int idx = 1;
        for (Object p : params) {
            if (p instanceof Integer i) ps.setInt(idx++, i);
            else ps.setString(idx++, p.toString());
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

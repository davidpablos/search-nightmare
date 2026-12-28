package com.searchnightmare.engine;

import com.searchnightmare.config.NightmareProperties;
import com.searchnightmare.domain.EngineType;
import com.searchnightmare.domain.KeywordRecord;
import com.searchnightmare.domain.SearchFilter;
import com.searchnightmare.domain.SearchResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.Writer;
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

/**
 * Embedded DuckDB + ZSTD Parquet adapter running directly inside the JVM via JDBC.
 * Zero external database server required! Constrained to 8 threads and 6GB RAM
 * for apples-to-apples fairness with the Dockerized database engines.
 */
@Component
public class DuckDbParquetAdapter implements SearchEngineAdapter {

    private static final Logger log = LoggerFactory.getLogger(DuckDbParquetAdapter.class);
    private final Path parquetPath;
    private final Path stagingCsvPath;
    private final Object writeLock = new Object();

    public DuckDbParquetAdapter(NightmareProperties props) {
        this.parquetPath = Path.of(props.getEngines().getDuckdb().getParquetPath()).toAbsolutePath().normalize();
        this.stagingCsvPath = parquetPath.getParent().resolve("duckdb_live_staging.csv");
    }

    @Override
    public EngineType type() {
        return EngineType.DUCKDB;
    }

    private Connection openConnection() throws Exception {
        Connection conn = DriverManager.getConnection("jdbc:duckdb:");
        try (Statement s = conn.createStatement()) {
            s.execute("PRAGMA threads=8");
            s.execute("PRAGMA memory_limit='6GB'");
        }
        return conn;
    }

    @Override
    public boolean isAvailable() {
        return Files.exists(parquetPath) || Files.isWritable(parquetPath.getParent() != null ? parquetPath.getParent() : Path.of("."));
    }

    public boolean hasData() {
        return Files.exists(parquetPath);
    }

    @Override
    public void resetSchema(int numAnalyses) throws Exception {
        Files.createDirectories(parquetPath.getParent());
        Files.deleteIfExists(parquetPath);
        Files.deleteIfExists(stagingCsvPath);
    }

    @Override
    public void ensureAnalysisPartition(int analysisId) throws Exception {
        Files.createDirectories(parquetPath.getParent());
    }

    @Override
    public long loadFromCsv(Path csvPath, int numAnalyses) throws Exception {
        Files.createDirectories(parquetPath.getParent());
        String escapedCsv = csvPath.toAbsolutePath().toString().replace("'", "''");
        String escapedParquet = parquetPath.toString().replace("'", "''");

        try (Connection c = openConnection(); Statement s = c.createStatement()) {
            String sql = """
                    COPY (
                        SELECT
                            id::BIGINT AS id,
                            analysis_id::INTEGER AS analysis_id,
                            keyword::VARCHAR AS keyword,
                            seed_term::VARCHAR AS seed_term,
                            category_path::VARCHAR AS category_path,
                            brand::VARCHAR AS brand,
                            geo_target::VARCHAR AS geo_target,
                            campaign_tag::VARCHAR AS campaign_tag,
                            landing_url::VARCHAR AS landing_url,
                            ad_snippet::VARCHAR AS ad_snippet,
                            search_volume::INTEGER AS search_volume,
                            cpc_cents::INTEGER AS cpc_cents,
                            competition::DOUBLE AS competition,
                            estimated_clicks::INTEGER AS estimated_clicks
                        FROM read_csv('%s', header=true, auto_detect=true)
                        ORDER BY analysis_id, search_volume DESC, id DESC
                    ) TO '%s' (FORMAT PARQUET, COMPRESSION ZSTD, ROW_GROUP_SIZE 122880)
                    """.formatted(escapedCsv, escapedParquet);
            s.execute(sql);
            try (ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM read_parquet('" + escapedParquet + "')")) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    @Override
    public void ingestBatch(int analysisId, List<KeywordRecord> batch) throws Exception {
        if (batch == null || batch.isEmpty()) return;
        synchronized (writeLock) {
            Files.createDirectories(parquetPath.getParent());
            boolean writeHeader = !Files.exists(stagingCsvPath);
            StringBuilder sb = new StringBuilder(batch.size() * 220);
            if (writeHeader) {
                sb.append(KeywordRecord.csvHeader()).append('\n');
            }
            for (KeywordRecord r : batch) {
                sb.append(r.toCsvRow()).append('\n');
            }
            Files.writeString(stagingCsvPath, sb.toString(),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        }
    }

    public void flushStagedLiveRowsToParquet() throws Exception {
        synchronized (writeLock) {
            if (!Files.exists(stagingCsvPath)) return;
            String escCsv = stagingCsvPath.toAbsolutePath().toString().replace("'", "''");
            String escPq = parquetPath.toString().replace("'", "''");
            Path tmpPq = parquetPath.getParent().resolve("dataset_merged.parquet");
            String escTmp = tmpPq.toString().replace("'", "''");

            try (Connection c = openConnection(); Statement s = c.createStatement()) {
                if (Files.exists(parquetPath)) {
                    s.execute("""
                            COPY (
                                SELECT * FROM read_parquet('%s')
                                UNION ALL
                                SELECT
                                    id::BIGINT, analysis_id::INTEGER, keyword::VARCHAR, seed_term::VARCHAR,
                                    category_path::VARCHAR, brand::VARCHAR, geo_target::VARCHAR, campaign_tag::VARCHAR,
                                    landing_url::VARCHAR, ad_snippet::VARCHAR, search_volume::INTEGER,
                                    cpc_cents::INTEGER, competition::DOUBLE, estimated_clicks::INTEGER
                                FROM read_csv('%s', header=true, auto_detect=true)
                            ) TO '%s' (FORMAT PARQUET, COMPRESSION ZSTD, ROW_GROUP_SIZE 122880)
                            """.formatted(escPq, escCsv, escTmp));
                    Files.move(tmpPq, parquetPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } else {
                    loadFromCsv(stagingCsvPath, 1);
                }
            }
            Files.deleteIfExists(stagingCsvPath);
            log.info("[duckdb] Flushed live ingested rows into {}", parquetPath);
        }
    }

    @Override
    public long buildIndexes() throws Exception {
        // Flush any live-staged rows if present; Parquet zone maps & dictionary encoding are created during COPY
        if (Files.exists(stagingCsvPath)) {
            long start = System.nanoTime();
            flushStagedLiveRowsToParquet();
            return (System.nanoTime() - start) / 1_000_000L;
        }
        return 0L;
    }

    @Override
    public SearchResult search(SearchFilter filter) throws Exception {
        if (!Files.exists(parquetPath)) {
            return new SearchResult(type().id(), type().displayName(), List.of(), 0, true, 0.0,
                    SearchResult.AggregateStats.empty(), "-- No Parquet dataset generated yet", null);
        }
        long start = System.nanoTime();
        String source = "read_parquet('" + parquetPath.toString().replace("'", "''") + "')";
        List<Object> params = new ArrayList<>();
        String where = buildWhereClause(filter, params);

        String dataSql = "SELECT id, analysis_id, keyword, seed_term, category_path, brand, " +
                "geo_target, campaign_tag, landing_url, ad_snippet, search_volume, cpc_cents, competition, estimated_clicks " +
                "FROM " + source + " " + where +
                " ORDER BY " + filter.safeSortColumn() + " " + filter.safeSortDir() + ", id DESC " +
                "LIMIT ? OFFSET ?";

        List<KeywordRecord> rows = new ArrayList<>();
        long totalMatches = -1;
        SearchResult.AggregateStats aggs = null;
        String explainPlan = null;

        try (Connection c = openConnection()) {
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
                        "FROM " + source + " " + where;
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
                String countSql = "SELECT COUNT(*) FROM " + source + " " + where;
                try (PreparedStatement ps = c.prepareStatement(countSql)) {
                    bindParams(ps, params);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) totalMatches = rs.getLong(1);
                    }
                }
            }

            if (filter.includeExplain()) {
                StringBuilder sb = new StringBuilder();
                try (PreparedStatement ps = c.prepareStatement("EXPLAIN " + dataSql)) {
                    int idx = bindParams(ps, params);
                    ps.setInt(idx++, Math.max(1, filter.safeLimit()));
                    ps.setInt(idx, filter.safeOffset());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            sb.append(rs.getString(2)).append('\n');
                        }
                    }
                }
                explainPlan = sb.toString();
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
        writer.write(KeywordRecord.csvHeader());
        writer.write('\n');
        if (!Files.exists(parquetPath)) {
            writer.flush();
            return 0;
        }
        String source = "read_parquet('" + parquetPath.toString().replace("'", "''") + "')";
        List<Object> params = new ArrayList<>();
        String where = buildWhereClause(filter, params);
        String sql = "SELECT id, analysis_id, keyword, seed_term, category_path, brand, " +
                "geo_target, campaign_tag, landing_url, ad_snippet, search_volume, cpc_cents, competition, estimated_clicks " +
                "FROM " + source + " " + where +
                " ORDER BY " + filter.safeSortColumn() + " " + filter.safeSortDir() + ", id DESC LIMIT ?";

        long count = 0;
        try (Connection c = openConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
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
        writer.flush();
        return count;
    }

    @Override
    public StorageStats storageStats() throws Exception {
        if (!Files.exists(parquetPath)) return new StorageStats(0, 0, 0, 0);
        long bytes = Files.size(parquetPath);
        String source = "read_parquet('" + parquetPath.toString().replace("'", "''") + "')";
        try (Connection c = openConnection(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM " + source)) {
            long rows = rs.next() ? rs.getLong(1) : 0;
            return new StorageStats(rows, bytes, 0, bytes);
        }
    }

    private String buildWhereClause(SearchFilter filter, List<Object> params) {
        List<String> clauses = new ArrayList<>();
        if (filter.analysisId() != null) {
            clauses.add("analysis_id = ?");
            params.add(filter.analysisId());
        }
        for (Map.Entry<String, String> e : filter.activeTextFilters().entrySet()) {
            clauses.add(e.getKey() + " ILIKE ?");
            params.add("%" + e.getValue().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        return clauses.isEmpty() ? "" : "WHERE " + String.join(" AND ", clauses);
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

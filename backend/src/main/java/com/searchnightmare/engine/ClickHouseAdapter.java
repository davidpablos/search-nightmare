package com.searchnightmare.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.searchnightmare.config.NightmareProperties;
import com.searchnightmare.domain.EngineType;
import com.searchnightmare.domain.KeywordRecord;
import com.searchnightmare.domain.SearchFilter;
import com.searchnightmare.domain.SearchResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.Writer;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * ClickHouse Columnar OLAP adapter over native HTTP interface.
 * Uses MergeTree with LowCardinality(String) dictionary compression + ZSTD + ngrambf_v1 skipping indexes.
 */
@Component
public class ClickHouseAdapter implements SearchEngineAdapter {

    private static final Logger log = LoggerFactory.getLogger(ClickHouseAdapter.class);
    private static final List<String> TEXT_COLUMNS = List.of(
            "keyword", "seed_term", "category_path", "brand",
            "geo_target", "campaign_tag", "landing_url", "ad_snippet"
    );

    private final NightmareProperties.ClickHouseEngine cfg;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public ClickHouseAdapter(NightmareProperties props, ObjectMapper mapper) {
        this.cfg = props.getEngines().getClickhouse();
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    @Override
    public EngineType type() {
        return EngineType.CLICKHOUSE;
    }

    @Override
    public boolean isAvailable() {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(cfg.getUrl() + "/ping"))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            return res.statusCode() == 200;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public void resetSchema(int numAnalyses) throws Exception {
        executeSql("CREATE DATABASE IF NOT EXISTS " + cfg.getDatabase());
        executeSql("DROP TABLE IF EXISTS " + cfg.getDatabase() + ".keyword_records SYNC");
        executeSql("""
                CREATE TABLE %s.keyword_records (
                    id UInt64,
                    analysis_id UInt32,
                    keyword String CODEC(ZSTD(3)),
                    seed_term LowCardinality(String),
                    category_path LowCardinality(String),
                    brand LowCardinality(String),
                    geo_target LowCardinality(String),
                    campaign_tag LowCardinality(String),
                    landing_url String CODEC(ZSTD(3)),
                    ad_snippet String CODEC(ZSTD(3)),
                    search_volume UInt32,
                    cpc_cents UInt32,
                    competition Float32,
                    estimated_clicks UInt32
                ) ENGINE = MergeTree()
                PARTITION BY analysis_id
                ORDER BY (analysis_id, search_volume, id)
                """.formatted(cfg.getDatabase()));
    }

    @Override
    public void ensureAnalysisPartition(int analysisId) throws Exception {
        executeSql("CREATE DATABASE IF NOT EXISTS " + cfg.getDatabase());
        executeSql("""
                CREATE TABLE IF NOT EXISTS %s.keyword_records (
                    id UInt64,
                    analysis_id UInt32,
                    keyword String CODEC(ZSTD(3)),
                    seed_term LowCardinality(String),
                    category_path LowCardinality(String),
                    brand LowCardinality(String),
                    geo_target LowCardinality(String),
                    campaign_tag LowCardinality(String),
                    landing_url String CODEC(ZSTD(3)),
                    ad_snippet String CODEC(ZSTD(3)),
                    search_volume UInt32,
                    cpc_cents UInt32,
                    competition Float32,
                    estimated_clicks UInt32
                ) ENGINE = MergeTree()
                PARTITION BY analysis_id
                ORDER BY (analysis_id, search_volume, id)
                """.formatted(cfg.getDatabase()));
    }

    @Override
    public long loadFromCsv(Path csvPath, int numAnalyses) throws Exception {
        String query = "INSERT INTO " + cfg.getDatabase() + ".keyword_records FORMAT CSVWithNames";
        URI uri = buildQueryUri(query);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofMinutes(15))
                .header("Content-Type", "text/csv")
                .POST(HttpRequest.BodyPublishers.ofFile(csvPath))
                .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            throw new RuntimeException("ClickHouse CSV load failed (" + res.statusCode() + "): " + res.body());
        }
        return storageStats().rowCount();
    }

    @Override
    public void ingestBatch(int analysisId, List<KeywordRecord> batch) throws Exception {
        if (batch == null || batch.isEmpty()) return;
        StringBuilder csv = new StringBuilder(batch.size() * 220);
        for (KeywordRecord rec : batch) {
            csv.append(rec.toCsvRow()).append('\n');
        }
        String query = "INSERT INTO " + cfg.getDatabase() + ".keyword_records FORMAT CSV";
        HttpRequest req = HttpRequest.newBuilder()
                .uri(buildQueryUri(query))
                .timeout(Duration.ofMinutes(2))
                .header("Content-Type", "text/csv")
                .POST(HttpRequest.BodyPublishers.ofString(csv.toString()))
                .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            throw new RuntimeException("ClickHouse batch insert failed: " + res.body());
        }
    }

    @Override
    public long buildIndexes() throws Exception {
        long start = System.nanoTime();
        log.info("[clickhouse] Adding and materializing ngrambf_v1 skipping indexes...");
        for (String col : TEXT_COLUMNS) {
            int bloomSize = (col.equals("keyword") || col.equals("landing_url") || col.equals("ad_snippet")) ? 65536 : 32768;
            String addSql = String.format(
                    "ALTER TABLE %s.keyword_records ADD INDEX IF NOT EXISTS idx_ngram_%s lowerUTF8(%s) TYPE ngrambf_v1(3, %d, 3, 0) GRANULARITY 4",
                    cfg.getDatabase(), col, col, bloomSize);
            executeSql(addSql);
            String matSql = String.format(
                    "ALTER TABLE %s.keyword_records MATERIALIZE INDEX idx_ngram_%s SETTINGS mutations_sync = 1",
                    cfg.getDatabase(), col);
            executeSql(matSql);
        }
        return (System.nanoTime() - start) / 1_000_000L;
    }

    @Override
    public SearchResult search(SearchFilter filter) throws Exception {
        long start = System.nanoTime();
        String where = buildWhereClause(filter);
        String table = cfg.getDatabase() + ".keyword_records";

        String dataSql = "SELECT id, analysis_id, keyword, seed_term, category_path, brand, " +
                "geo_target, campaign_tag, landing_url, ad_snippet, search_volume, cpc_cents, competition, estimated_clicks " +
                "FROM " + table + " " + where +
                " ORDER BY " + filter.safeSortColumn() + " " + filter.safeSortDir() + ", id DESC " +
                "LIMIT " + filter.safeLimit() + " OFFSET " + filter.safeOffset();

        List<KeywordRecord> rows = new ArrayList<>();
        if (filter.safeLimit() > 0) {
            String jsonBody = executeSql(dataSql + " FORMAT JSONEachRow");
            if (!jsonBody.isBlank()) {
                for (String line : jsonBody.split("\n")) {
                    if (line.isBlank()) continue;
                    JsonNode n = mapper.readTree(line);
                    rows.add(new KeywordRecord(
                            n.get("id").asLong(),
                            n.get("analysis_id").asInt(),
                            n.get("keyword").asText(),
                            n.get("seed_term").asText(),
                            n.get("category_path").asText(),
                            n.get("brand").asText(),
                            n.get("geo_target").asText(),
                            n.get("campaign_tag").asText(),
                            n.get("landing_url").asText(),
                            n.get("ad_snippet").asText(),
                            n.get("search_volume").asInt(),
                            n.get("cpc_cents").asInt(),
                            n.get("competition").asDouble(),
                            n.get("estimated_clicks").asInt()
                    ));
                }
            }
        }

        long totalMatches = -1;
        SearchResult.AggregateStats aggs = null;
        if (filter.includeAggregates()) {
            String aggSql = "SELECT count() AS cnt, coalesce(avg(cpc_cents), 0) AS avg_cpc, " +
                    "coalesce(sum(search_volume), 0) AS sum_vol, coalesce(sum(estimated_clicks), 0) AS sum_clicks, " +
                    "coalesce(avg(competition), 0) AS avg_comp FROM " + table + " " + where + " FORMAT JSONEachRow";
            String aggJson = executeSql(aggSql).trim();
            if (!aggJson.isEmpty()) {
                JsonNode n = mapper.readTree(aggJson);
                totalMatches = n.get("cnt").asLong();
                aggs = new SearchResult.AggregateStats(
                        totalMatches,
                        n.get("avg_cpc").asDouble(),
                        n.get("sum_vol").asLong(),
                        n.get("sum_clicks").asLong(),
                        n.get("avg_comp").asDouble()
                );
            }
        } else if (filter.includeCount()) {
            String cntStr = executeSql("SELECT count() FROM " + table + " " + where + " FORMAT TabSeparated").trim();
            totalMatches = cntStr.isEmpty() ? 0 : Long.parseLong(cntStr);
        }

        String explainPlan = null;
        if (filter.includeExplain()) {
            explainPlan = executeSql("EXPLAIN indexes = 1 " + dataSql);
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
                dataSql,
                explainPlan
        );
    }

    @Override
    public long streamCsvExport(SearchFilter filter, Writer writer, int maxRows) throws Exception {
        String where = buildWhereClause(filter);
        String sql = "SELECT id, analysis_id, keyword, seed_term, category_path, brand, " +
                "geo_target, campaign_tag, landing_url, ad_snippet, search_volume, cpc_cents, competition, estimated_clicks " +
                "FROM " + cfg.getDatabase() + ".keyword_records " + where +
                " ORDER BY " + filter.safeSortColumn() + " " + filter.safeSortDir() + ", id DESC LIMIT " + maxRows +
                " FORMAT CSVWithNames";

        HttpRequest req = HttpRequest.newBuilder()
                .uri(buildQueryUri(sql))
                .timeout(Duration.ofMinutes(5))
                .GET()
                .build();
        HttpResponse<java.io.InputStream> res = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (res.statusCode() != 200) {
            throw new RuntimeException("ClickHouse export failed: HTTP " + res.statusCode());
        }
        long lines = 0;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(res.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                writer.write(line);
                writer.write('\n');
                lines++;
            }
        }
        writer.flush();
        return Math.max(0, lines - 1);
    }

    @Override
    public StorageStats storageStats() throws Exception {
        String sql = String.format("""
                SELECT
                    coalesce(sum(rows), 0) AS r,
                    coalesce(sum(data_compressed_bytes), 0) AS d,
                    coalesce(sum(secondary_indices_compressed_bytes), 0) + coalesce(sum(primary_key_size), 0) AS idx,
                    coalesce(sum(bytes_on_disk), 0) AS tot
                FROM system.parts
                WHERE database = '%s' AND table = 'keyword_records' AND active = 1
                FORMAT JSONEachRow
                """, cfg.getDatabase());
        String body = executeSql(sql).trim();
        if (body.isEmpty()) return new StorageStats(0, 0, 0, 0);
        JsonNode n = mapper.readTree(body);
        return new StorageStats(
                n.get("r").asLong(),
                n.get("d").asLong(),
                n.get("idx").asLong(),
                n.get("tot").asLong()
        );
    }

    private String buildWhereClause(SearchFilter filter) {
        List<String> clauses = new ArrayList<>();
        if (filter.analysisId() != null) {
            clauses.add("analysis_id = " + filter.analysisId());
        }
        for (Map.Entry<String, String> e : filter.activeTextFilters().entrySet()) {
            String escaped = escapeClickHouseLike(e.getValue().toLowerCase(Locale.ROOT));
            clauses.add("lowerUTF8(" + e.getKey() + ") LIKE '%" + escaped + "%'");
        }
        return clauses.isEmpty() ? "" : "WHERE " + String.join(" AND ", clauses);
    }

    private static String escapeClickHouseLike(String val) {
        return val.replace("\\", "\\\\")
                .replace("'", "\\'")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    private String executeSql(String sql) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(buildQueryUri(null))
                .timeout(Duration.ofMinutes(10))
                .header("Content-Type", "text/plain; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(sql, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            throw new RuntimeException("ClickHouse SQL error (" + res.statusCode() + "): " + res.body() + " | SQL: " + sql);
        }
        return res.body();
    }

    private URI buildQueryUri(String query) {
        StringBuilder sb = new StringBuilder(cfg.getUrl()).append("/?user=")
                .append(URLEncoder.encode(cfg.getUsername(), StandardCharsets.UTF_8))
                .append("&password=")
                .append(URLEncoder.encode(cfg.getPassword(), StandardCharsets.UTF_8));
        if (query != null) {
            sb.append("&query=").append(URLEncoder.encode(query, StandardCharsets.UTF_8));
        }
        return URI.create(sb.toString());
    }
}

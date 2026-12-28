package com.searchnightmare.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.searchnightmare.config.NightmareProperties;
import com.searchnightmare.domain.EngineType;
import com.searchnightmare.domain.KeywordRecord;
import com.searchnightmare.domain.SearchFilter;
import com.searchnightmare.domain.SearchResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.Writer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Meilisearch 1.12 adapter using `containsFilter` experimental feature to enable
 * independent substring CONTAINS filtering across all 8 text columns simultaneously.
 * Honestly surfaces Meilisearch's indexing overhead, LMDB footprint, and lack of SQL aggregations.
 */
@Component
public class MeilisearchAdapter implements SearchEngineAdapter {

    private static final Logger log = LoggerFactory.getLogger(MeilisearchAdapter.class);
    private final NightmareProperties.MeilisearchEngine cfg;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private final List<Long> pendingTaskUids = new ArrayList<>();

    public MeilisearchAdapter(NightmareProperties props, ObjectMapper mapper) {
        this.cfg = props.getEngines().getMeilisearch();
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    @Override
    public EngineType type() {
        return EngineType.MEILISEARCH;
    }

    @Override
    public boolean supportsAggregates() {
        return false;
    }

    @Override
    public boolean isAvailable() {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(cfg.getUrl() + "/health"))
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
        pendingTaskUids.clear();
        // Enable CONTAINS filter operator across all 8 text columns
        sendJson("PATCH", "/experimental-features", "{\"containsFilter\":true}", false);

        // Delete existing index if any (ignore index_not_found task failure on fresh instance)
        String delRes = sendJson("DELETE", "/indexes/" + cfg.getIndex(), null, false);
        long delUid = extractTaskUid(delRes);
        if (delUid >= 0) waitForTask(delUid, Duration.ofMinutes(2), true);

        // Create index
        String createRes = sendJson("POST", "/indexes",
                "{\"uid\":\"" + cfg.getIndex() + "\",\"primaryKey\":\"id\"}", true);
        waitForTask(extractTaskUid(createRes), Duration.ofMinutes(1), false);

        // Configure filterable, sortable, and pagination settings BEFORE loading
        String settings = """
                {
                  "searchableAttributes": [
                    "keyword", "seed_term", "category_path", "brand",
                    "geo_target", "campaign_tag", "landing_url", "ad_snippet"
                  ],
                  "filterableAttributes": [
                    "analysis_id", "keyword", "seed_term", "category_path", "brand",
                    "geo_target", "campaign_tag", "landing_url", "ad_snippet"
                  ],
                  "sortableAttributes": [
                    "id", "search_volume", "cpc_cents", "competition", "estimated_clicks"
                  ],
                  "pagination": {
                    "maxTotalHits": 20000
                  }
                }
                """;
        String setRes = sendJson("PATCH", "/indexes/" + cfg.getIndex() + "/settings", settings, true);
        waitForTask(extractTaskUid(setRes), Duration.ofMinutes(2), false);
    }

    @Override
    public void ensureAnalysisPartition(int analysisId) throws Exception {
        HttpRequest req = baseRequest("/indexes/" + cfg.getIndex()).GET().build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() == 404) {
            resetSchema(1);
        }
    }

    @Override
    public long loadFromCsv(Path csvPath, int numAnalyses) throws Exception {
        pendingTaskUids.clear();
        long[] sent = {0};
        CsvRecordReader.streamBatches(csvPath, 50_000, batch -> {
            try {
                long uid = enqueueBatch(batch);
                pendingTaskUids.add(uid);
                sent[0] += batch.size();
                if (sent[0] % 250_000 == 0) {
                    log.info("[meilisearch] Enqueued {} docs (taskUid={})...", sent[0], uid);
                }
            } catch (Exception e) {
                throw new RuntimeException("Meilisearch batch upload failed", e);
            }
        });
        return sent[0];
    }

    @Override
    public void ingestBatch(int analysisId, List<KeywordRecord> batch) throws Exception {
        if (batch == null || batch.isEmpty()) return;
        enqueueBatch(batch);
    }

    private long enqueueBatch(List<KeywordRecord> batch) throws Exception {
        StringBuilder ndjson = new StringBuilder(batch.size() * 300);
        for (KeywordRecord r : batch) {
            ndjson.append(toJsonDoc(r)).append('\n');
        }
        HttpRequest req = baseRequest("/indexes/" + cfg.getIndex() + "/documents")
                .timeout(Duration.ofMinutes(3))
                .header("Content-Type", "application/x-ndjson")
                .POST(HttpRequest.BodyPublishers.ofString(ndjson.toString(), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() >= 300) {
            throw new RuntimeException("Meilisearch document upload failed (" + res.statusCode() + "): " + res.body());
        }
        return extractTaskUid(res.body());
    }

    @Override
    public long buildIndexes() throws Exception {
        long start = System.nanoTime();
        log.info("[meilisearch] Waiting for {} indexing tasks to finish...", pendingTaskUids.size());
        if (!pendingTaskUids.isEmpty()) {
            long lastUid = pendingTaskUids.get(pendingTaskUids.size() - 1);
            waitForTask(lastUid, Duration.ofMinutes(25), false);
        }
        return (System.nanoTime() - start) / 1_000_000L;
    }

    @Override
    public SearchResult search(SearchFilter filter) throws Exception {
        long start = System.nanoTime();
        ObjectNode body = mapper.createObjectNode();
        body.put("q", "");

        ArrayNode filterExprs = mapper.createArrayNode();
        if (filter.analysisId() != null) {
            filterExprs.add("analysis_id = " + filter.analysisId());
        }
        for (Map.Entry<String, String> e : filter.activeTextFilters().entrySet()) {
            String escaped = e.getValue().replace("\\", "\\\\").replace("\"", "\\\"");
            filterExprs.add(e.getKey() + " CONTAINS \"" + escaped + "\"");
        }
        if (!filterExprs.isEmpty()) {
            body.set("filter", filterExprs);
        }

        ArrayNode sort = body.putArray("sort");
        sort.add(filter.safeSortColumn() + ":" + filter.safeSortDir().toLowerCase());
        if (!"id".equals(filter.safeSortColumn())) {
            sort.add("id:desc");
        }

        // Use page/hitsPerPage for exact totalHits when count is requested, else offset/limit
        int limit = filter.safeLimit();
        if (filter.includeCount() && limit > 0) {
            int page = (filter.safeOffset() / limit) + 1;
            body.put("hitsPerPage", limit);
            body.put("page", page);
        } else {
            body.put("limit", limit);
            body.put("offset", filter.safeOffset());
        }

        String bodyStr = mapper.writeValueAsString(body);
        String resStr = sendJson("POST", "/indexes/" + cfg.getIndex() + "/search", bodyStr, true);
        JsonNode root = mapper.readTree(resStr);

        List<KeywordRecord> rows = new ArrayList<>();
        for (JsonNode hit : root.path("hits")) {
            rows.add(parseDoc(hit));
        }

        long totalMatches;
        boolean exactTotal;
        if (root.has("totalHits")) {
            totalMatches = root.path("totalHits").asLong(-1);
            exactTotal = totalMatches < 20_000;
        } else {
            totalMatches = root.path("estimatedTotalHits").asLong(-1);
            exactTotal = false;
        }

        String explain = filter.includeExplain()
                ? "Meilisearch processingTimeMs=" + root.path("processingTimeMs").asLong() + "ms (exact SQL aggregations unsupported)"
                : null;

        double elapsedMs = (System.nanoTime() - start) / 1_000_000.0;
        return new SearchResult(
                type().id(),
                type().displayName(),
                rows,
                totalMatches,
                exactTotal,
                elapsedMs,
                null, // Meilisearch does not support SQL AVG/SUM aggregations
                mapper.writerWithDefaultPrettyPrinter().writeValueAsString(body),
                explain
        );
    }

    @Override
    public long streamCsvExport(SearchFilter filter, Writer writer, int maxRows) throws Exception {
        writer.write(KeywordRecord.csvHeader());
        writer.write('\n');
        int cappedMax = Math.min(maxRows, 20_000);
        long written = 0;
        int offset = 0;
        int pageSize = 1000;

        while (written < cappedMax) {
            int fetch = (int) Math.min(pageSize, cappedMax - written);
            SearchFilter pageFilter = new SearchFilter(
                    filter.analysisId(), filter.keyword(), filter.seedTerm(), filter.categoryPath(),
                    filter.brand(), filter.geoTarget(), filter.campaignTag(), filter.landingUrl(),
                    filter.adSnippet(), filter.sortBy(), filter.sortDir(), fetch, offset, false, false, false
            );
            SearchResult res = search(pageFilter);
            if (res.rows().isEmpty()) break;
            for (KeywordRecord r : res.rows()) {
                writer.write(r.toCsvRow());
                writer.write('\n');
                written++;
            }
            offset += res.rows().size();
            if (res.rows().size() < fetch) break;
        }
        writer.flush();
        return written;
    }

    @Override
    public StorageStats storageStats() throws Exception {
        try {
            String res = sendJson("GET", "/stats", null, true);
            JsonNode root = mapper.readTree(res);
            long dbSize = root.path("databaseSize").asLong(0);
            long docs = root.path("indexes").path(cfg.getIndex()).path("numberOfDocuments").asLong(0);
            return new StorageStats(docs, dbSize, 0, dbSize);
        } catch (Exception e) {
            return new StorageStats(0, 0, 0, 0);
        }
    }

    private void waitForTask(long taskUid, Duration timeout, boolean ignoreFailure) throws Exception {
        if (taskUid < 0) return;
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            String res = sendJson("GET", "/tasks/" + taskUid, null, true);
            JsonNode node = mapper.readTree(res);
            String status = node.path("status").asText();
            if ("succeeded".equals(status)) return;
            if ("failed".equals(status) || "canceled".equals(status)) {
                if (ignoreFailure) return;
                throw new RuntimeException("Meilisearch task " + taskUid + " " + status + ": " + node.path("error"));
            }
            Thread.sleep(500);
        }
        throw new RuntimeException("Timed out waiting for Meilisearch task " + taskUid);
    }

    private long extractTaskUid(String responseBody) {
        try {
            JsonNode n = mapper.readTree(responseBody);
            return n.has("taskUid") ? n.get("taskUid").asLong() : -1;
        } catch (Exception e) {
            return -1;
        }
    }

    private String toJsonDoc(KeywordRecord r) throws Exception {
        ObjectNode n = mapper.createObjectNode();
        n.put("id", r.id());
        n.put("analysis_id", r.analysisId());
        n.put("keyword", r.keyword());
        n.put("seed_term", r.seedTerm());
        n.put("category_path", r.categoryPath());
        n.put("brand", r.brand());
        n.put("geo_target", r.geoTarget());
        n.put("campaign_tag", r.campaignTag());
        n.put("landing_url", r.landingUrl());
        n.put("ad_snippet", r.adSnippet());
        n.put("search_volume", r.searchVolume());
        n.put("cpc_cents", r.cpcCents());
        n.put("competition", r.competition());
        n.put("estimated_clicks", r.estimatedClicks());
        return mapper.writeValueAsString(n);
    }

    private static KeywordRecord parseDoc(JsonNode s) {
        return new KeywordRecord(
                s.path("id").asLong(),
                s.path("analysis_id").asInt(),
                s.path("keyword").asText(),
                s.path("seed_term").asText(),
                s.path("category_path").asText(),
                s.path("brand").asText(),
                s.path("geo_target").asText(),
                s.path("campaign_tag").asText(),
                s.path("landing_url").asText(),
                s.path("ad_snippet").asText(),
                s.path("search_volume").asInt(),
                s.path("cpc_cents").asInt(),
                s.path("competition").asDouble(),
                s.path("estimated_clicks").asInt()
        );
    }

    private HttpRequest.Builder baseRequest(String path) {
        return HttpRequest.newBuilder()
                .uri(URI.create(cfg.getUrl() + path))
                .header("Authorization", "Bearer " + cfg.getApiKey())
                .timeout(Duration.ofMinutes(2));
    }

    private String sendJson(String method, String path, String jsonBody, boolean failOnError) throws Exception {
        HttpRequest.Builder b = baseRequest(path);
        if (jsonBody != null) {
            b.header("Content-Type", "application/json");
            b.method(method, HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<String> res = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        if (failOnError && res.statusCode() >= 300) {
            throw new RuntimeException("Meilisearch " + method + " " + path + " failed (" + res.statusCode() + "): " + res.body());
        }
        return res.body();
    }
}

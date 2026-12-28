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
 * OpenSearch 2.18 adapter using OpenSearch's specialized `wildcard` field type
 * (backed by an internal trigram inverted index) for exact case-insensitive substring matching
 * across all 8 text columns simultaneously, plus single-round-trip aggregations.
 */
@Component
public class OpenSearchAdapter implements SearchEngineAdapter {

    private static final Logger log = LoggerFactory.getLogger(OpenSearchAdapter.class);
    private final NightmareProperties.OpenSearchEngine cfg;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public OpenSearchAdapter(NightmareProperties props, ObjectMapper mapper) {
        this.cfg = props.getEngines().getOpensearch();
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    @Override
    public EngineType type() {
        return EngineType.OPENSEARCH;
    }

    @Override
    public boolean isAvailable() {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(cfg.getUrl() + "/_cluster/health"))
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
        // Delete index if exists
        sendRequest("DELETE", "/" + cfg.getIndex(), null, false);

        String mapping = """
                {
                  "settings": {
                    "number_of_shards": 2,
                    "number_of_replicas": 0,
                    "refresh_interval": "-1",
                    "index.max_result_window": 50000
                  },
                  "mappings": {
                    "properties": {
                      "id": { "type": "long" },
                      "analysis_id": { "type": "integer" },
                      "keyword": { "type": "wildcard" },
                      "seed_term": { "type": "wildcard" },
                      "category_path": { "type": "wildcard" },
                      "brand": { "type": "wildcard" },
                      "geo_target": { "type": "wildcard" },
                      "campaign_tag": { "type": "wildcard" },
                      "landing_url": { "type": "wildcard" },
                      "ad_snippet": { "type": "wildcard" },
                      "search_volume": { "type": "integer" },
                      "cpc_cents": { "type": "integer" },
                      "competition": { "type": "double" },
                      "estimated_clicks": { "type": "integer" }
                    }
                  }
                }
                """;
        sendRequest("PUT", "/" + cfg.getIndex(), mapping, true);
    }

    @Override
    public void ensureAnalysisPartition(int analysisId) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(cfg.getUrl() + "/" + cfg.getIndex()))
                .timeout(Duration.ofSeconds(5))
                .method("HEAD", HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<Void> res = http.send(req, HttpResponse.BodyHandlers.discarding());
        if (res.statusCode() == 404) {
            resetSchema(1);
            sendRequest("PUT", "/" + cfg.getIndex() + "/_settings",
                    "{\"index\":{\"refresh_interval\":\"1s\"}}", true);
        }
    }

    @Override
    public long loadFromCsv(Path csvPath, int numAnalyses) throws Exception {
        long[] loaded = {0};
        CsvRecordReader.streamBatches(csvPath, 10_000, batch -> {
            try {
                bulkIndex(batch);
                loaded[0] += batch.size();
                if (loaded[0] % 250_000 == 0) {
                    log.info("[opensearch] Bulk loaded {} rows...", loaded[0]);
                }
            } catch (Exception e) {
                throw new RuntimeException("OpenSearch bulk load failed", e);
            }
        });
        return loaded[0];
    }

    @Override
    public void ingestBatch(int analysisId, List<KeywordRecord> batch) throws Exception {
        if (batch == null || batch.isEmpty()) return;
        bulkIndex(batch);
    }

    private void bulkIndex(List<KeywordRecord> batch) throws Exception {
        StringBuilder ndjson = new StringBuilder(batch.size() * 340);
        for (KeywordRecord r : batch) {
            ndjson.append("{\"index\":{\"_index\":\"").append(cfg.getIndex())
                    .append("\",\"_id\":\"").append(r.id()).append("\"}}\n");
            ndjson.append(toJsonDoc(r)).append('\n');
        }
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(cfg.getUrl() + "/_bulk"))
                .timeout(Duration.ofMinutes(3))
                .header("Content-Type", "application/x-ndjson")
                .POST(HttpRequest.BodyPublishers.ofString(ndjson.toString(), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() >= 300) {
            throw new RuntimeException("OpenSearch _bulk error (" + res.statusCode() + "): " + res.body());
        }
        JsonNode root = mapper.readTree(res.body());
        if (root.path("errors").asBoolean(false)) {
            throw new RuntimeException("OpenSearch _bulk returned item errors: " + res.body().substring(0, Math.min(500, res.body().length())));
        }
    }

    @Override
    public long buildIndexes() throws Exception {
        long start = System.nanoTime();
        log.info("[opensearch] Refreshing and restoring refresh_interval...");
        sendRequest("PUT", "/" + cfg.getIndex() + "/_settings",
                "{\"index\":{\"refresh_interval\":\"1s\"}}", true);
        sendRequest("POST", "/" + cfg.getIndex() + "/_refresh", null, true);
        return (System.nanoTime() - start) / 1_000_000L;
    }

    @Override
    public SearchResult search(SearchFilter filter) throws Exception {
        long start = System.nanoTime();
        ObjectNode body = buildSearchBody(filter, filter.safeLimit(), filter.safeOffset(), null);
        String bodyStr = mapper.writeValueAsString(body);
        String resStr = sendRequest("POST", "/" + cfg.getIndex() + "/_search", bodyStr, true);
        JsonNode root = mapper.readTree(resStr);

        List<KeywordRecord> rows = new ArrayList<>();
        JsonNode hitsNode = root.path("hits");
        for (JsonNode hit : hitsNode.path("hits")) {
            rows.add(parseDoc(hit.path("_source")));
        }

        long totalMatches = -1;
        boolean exactTotal = true;
        if (filter.includeCount() || filter.includeAggregates()) {
            JsonNode totalNode = hitsNode.path("total");
            totalMatches = totalNode.path("value").asLong(-1);
            exactTotal = "eq".equalsIgnoreCase(totalNode.path("relation").asText("eq"));
        }

        SearchResult.AggregateStats aggs = null;
        if (filter.includeAggregates()) {
            JsonNode aggsNode = root.path("aggregations");
            aggs = new SearchResult.AggregateStats(
                    totalMatches,
                    aggsNode.path("avg_cpc").path("value").asDouble(0.0),
                    aggsNode.path("sum_vol").path("value").asLong(0L),
                    aggsNode.path("sum_clicks").path("value").asLong(0L),
                    aggsNode.path("avg_comp").path("value").asDouble(0.0)
            );
        }

        String explain = null;
        if (filter.includeExplain()) {
            explain = "OpenSearch took=" + root.path("took").asLong() + "ms, shards=" + root.path("_shards").toString();
        }

        double elapsedMs = (System.nanoTime() - start) / 1_000_000.0;
        return new SearchResult(
                type().id(),
                type().displayName(),
                rows,
                totalMatches,
                exactTotal,
                elapsedMs,
                aggs,
                mapper.writerWithDefaultPrettyPrinter().writeValueAsString(body),
                explain
        );
    }

    @Override
    public long streamCsvExport(SearchFilter filter, Writer writer, int maxRows) throws Exception {
        writer.write(KeywordRecord.csvHeader());
        writer.write('\n');
        long written = 0;
        JsonNode searchAfter = null;
        int pageSize = 2000;

        while (written < maxRows) {
            int fetch = (int) Math.min(pageSize, maxRows - written);
            SearchFilter pageFilter = new SearchFilter(
                    filter.analysisId(), filter.keyword(), filter.seedTerm(), filter.categoryPath(),
                    filter.brand(), filter.geoTarget(), filter.campaignTag(), filter.landingUrl(),
                    filter.adSnippet(), filter.sortBy(), filter.sortDir(), fetch, 0, false, false, false
            );
            ObjectNode body = buildSearchBody(pageFilter, fetch, 0, searchAfter);
            String resStr = sendRequest("POST", "/" + cfg.getIndex() + "/_search", mapper.writeValueAsString(body), true);
            JsonNode hits = mapper.readTree(resStr).path("hits").path("hits");
            if (!hits.isArray() || hits.isEmpty()) break;

            for (JsonNode hit : hits) {
                writer.write(parseDoc(hit.path("_source")).toCsvRow());
                writer.write('\n');
                written++;
                searchAfter = hit.path("sort");
            }
            if (hits.size() < fetch) break;
        }
        writer.flush();
        return written;
    }

    @Override
    public StorageStats storageStats() throws Exception {
        try {
            String res = sendRequest("GET", "/" + cfg.getIndex() + "/_stats/store,docs", null, true);
            JsonNode prim = mapper.readTree(res).path("indices").path(cfg.getIndex()).path("primaries");
            long docs = prim.path("docs").path("count").asLong(0);
            long storeBytes = prim.path("store").path("size_in_bytes").asLong(0);
            return new StorageStats(docs, storeBytes, 0, storeBytes);
        } catch (Exception e) {
            return new StorageStats(0, 0, 0, 0);
        }
    }

    private ObjectNode buildSearchBody(SearchFilter filter, int size, int from, JsonNode searchAfter) {
        ObjectNode root = mapper.createObjectNode();
        root.put("size", size);
        if (searchAfter != null && searchAfter.isArray()) {
            root.set("search_after", searchAfter);
        } else if (from > 0) {
            root.put("from", from);
        }
        root.put("track_total_hits", filter.includeCount() || filter.includeAggregates());

        ArrayNode filterArray = mapper.createArrayNode();
        if (filter.analysisId() != null) {
            ObjectNode term = mapper.createObjectNode();
            term.putObject("term").put("analysis_id", filter.analysisId());
            filterArray.add(term);
        }
        for (Map.Entry<String, String> e : filter.activeTextFilters().entrySet()) {
            ObjectNode wc = mapper.createObjectNode();
            ObjectNode field = wc.putObject("wildcard").putObject(e.getKey());
            String escaped = e.getValue().replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?");
            field.put("value", "*" + escaped + "*");
            field.put("case_insensitive", true);
            filterArray.add(wc);
        }

        if (filterArray.isEmpty()) {
            root.putObject("query").putObject("match_all");
        } else {
            root.putObject("query").putObject("bool").set("filter", filterArray);
        }

        ArrayNode sort = root.putArray("sort");
        String dir = filter.safeSortDir().toLowerCase();
        sort.addObject().putObject(filter.safeSortColumn()).put("order", dir);
        if (!"id".equals(filter.safeSortColumn())) {
            sort.addObject().putObject("id").put("order", "desc");
        }

        if (filter.includeAggregates()) {
            ObjectNode aggs = root.putObject("aggs");
            aggs.putObject("avg_cpc").putObject("avg").put("field", "cpc_cents");
            aggs.putObject("sum_vol").putObject("sum").put("field", "search_volume");
            aggs.putObject("sum_clicks").putObject("sum").put("field", "estimated_clicks");
            aggs.putObject("avg_comp").putObject("avg").put("field", "competition");
        }
        return root;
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

    private String sendRequest(String method, String path, String jsonBody, boolean failOnError) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create(cfg.getUrl() + path))
                .timeout(Duration.ofMinutes(5));
        if (jsonBody != null) {
            b.header("Content-Type", "application/json");
            b.method(method, HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<String> res = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        if (failOnError && res.statusCode() >= 300) {
            throw new RuntimeException("OpenSearch " + method + " " + path + " failed (" + res.statusCode() + "): " + res.body());
        }
        return res.body();
    }
}

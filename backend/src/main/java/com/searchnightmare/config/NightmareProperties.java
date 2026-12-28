package com.searchnightmare.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "nightmare")
public class NightmareProperties {
    private String dataDir = "./data";
    private String benchmarkResultsDir = "./benchmarks/results";
    private ValkeyCache valkey = new ValkeyCache();
    private MockApi mockApi = new MockApi();
    private Engines engines = new Engines();

    public String getDataDir() { return dataDir; }
    public void setDataDir(String dataDir) { this.dataDir = dataDir; }
    public String getBenchmarkResultsDir() { return benchmarkResultsDir; }
    public void setBenchmarkResultsDir(String benchmarkResultsDir) { this.benchmarkResultsDir = benchmarkResultsDir; }
    public ValkeyCache getValkey() { return valkey; }
    public void setValkey(ValkeyCache valkey) { this.valkey = valkey; }
    public MockApi getMockApi() { return mockApi; }
    public void setMockApi(MockApi mockApi) { this.mockApi = mockApi; }
    public Engines getEngines() { return engines; }
    public void setEngines(Engines engines) { this.engines = engines; }

    public static class ValkeyCache {
        private String host = "localhost";
        private int port = 6379;
        private int seedTtlDays = 30;
        private int queryTtlSeconds = 60;

        public String getHost() { return host; }
        public void setHost(String host) { this.host = host; }
        public int getPort() { return port; }
        public void setPort(int port) { this.port = port; }
        public int getSeedTtlDays() { return seedTtlDays; }
        public void setSeedTtlDays(int seedTtlDays) { this.seedTtlDays = seedTtlDays; }
        public int getQueryTtlSeconds() { return queryTtlSeconds; }
        public void setQueryTtlSeconds(int queryTtlSeconds) { this.queryTtlSeconds = queryTtlSeconds; }
    }

    public static class MockApi {
        private String baseUrl = "http://localhost:8080";
        private int defaultLatencyMs = 40;
        private int defaultRateLimit429Pct = 5;
        private int maxSeedsPerBatch = 100;

        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public int getDefaultLatencyMs() { return defaultLatencyMs; }
        public void setDefaultLatencyMs(int defaultLatencyMs) { this.defaultLatencyMs = defaultLatencyMs; }
        public int getDefaultRateLimit429Pct() { return defaultRateLimit429Pct; }
        public void setDefaultRateLimit429Pct(int defaultRateLimit429Pct) { this.defaultRateLimit429Pct = defaultRateLimit429Pct; }
        public int getMaxSeedsPerBatch() { return maxSeedsPerBatch; }
        public void setMaxSeedsPerBatch(int maxSeedsPerBatch) { this.maxSeedsPerBatch = maxSeedsPerBatch; }
    }

    public static class Engines {
        private JdbcEngine postgres = new JdbcEngine();
        private JdbcEngine paradedb = new JdbcEngine();
        private ClickHouseEngine clickhouse = new ClickHouseEngine();
        private OpenSearchEngine opensearch = new OpenSearchEngine();
        private MeilisearchEngine meilisearch = new MeilisearchEngine();
        private DuckDbEngine duckdb = new DuckDbEngine();

        public JdbcEngine getPostgres() { return postgres; }
        public void setPostgres(JdbcEngine postgres) { this.postgres = postgres; }
        public JdbcEngine getParadedb() { return paradedb; }
        public void setParadedb(JdbcEngine paradedb) { this.paradedb = paradedb; }
        public ClickHouseEngine getClickhouse() { return clickhouse; }
        public void setClickhouse(ClickHouseEngine clickhouse) { this.clickhouse = clickhouse; }
        public OpenSearchEngine getOpensearch() { return opensearch; }
        public void setOpensearch(OpenSearchEngine opensearch) { this.opensearch = opensearch; }
        public MeilisearchEngine getMeilisearch() { return meilisearch; }
        public void setMeilisearch(MeilisearchEngine meilisearch) { this.meilisearch = meilisearch; }
        public DuckDbEngine getDuckdb() { return duckdb; }
        public void setDuckdb(DuckDbEngine duckdb) { this.duckdb = duckdb; }
    }

    public static class JdbcEngine {
        private String url;
        private String username;
        private String password;
        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public String getUsername() { return username; }
        public void setUsername(String username) { this.username = username; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
    }

    public static class ClickHouseEngine {
        private String url = "http://localhost:8123";
        private String database = "nightmare";
        private String username = "nightmare";
        private String password = "nightmare";
        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public String getDatabase() { return database; }
        public void setDatabase(String database) { this.database = database; }
        public String getUsername() { return username; }
        public void setUsername(String username) { this.username = username; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
    }

    public static class OpenSearchEngine {
        private String url = "http://localhost:9200";
        private String index = "keyword_records";
        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public String getIndex() { return index; }
        public void setIndex(String index) { this.index = index; }
    }

    public static class MeilisearchEngine {
        private String url = "http://localhost:7700";
        private String apiKey = "nightmare-master-key-2026";
        private String index = "keyword_records";
        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public String getIndex() { return index; }
        public void setIndex(String index) { this.index = index; }
    }

    public static class DuckDbEngine {
        private String parquetPath = "./data/dataset.parquet";
        public String getParquetPath() { return parquetPath; }
        public void setParquetPath(String parquetPath) { this.parquetPath = parquetPath; }
    }
}

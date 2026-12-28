package com.searchnightmare.domain;

import java.util.Arrays;

public enum EngineType {
    POSTGRES_TRGM("postgres", "PostgreSQL 17 (pg_trgm GIN)", "Relational + Trigram", "sn-postgres", "Exact Substring (ILIKE)"),
    PARADEDB("paradedb", "PostgreSQL + ParadeDB (BM25)", "Relational + BM25", "sn-paradedb", "Token / Substring Hybrid"),
    CLICKHOUSE("clickhouse", "ClickHouse (MergeTree + ngram)", "Columnar OLAP", "sn-clickhouse", "Exact Substring (ILIKE)"),
    OPENSEARCH("opensearch", "OpenSearch 2.18 (Inverted Index)", "Distributed Search", "sn-opensearch", "Exact Substring (Wildcard/Ngram)"),
    MEILISEARCH("meilisearch", "Meilisearch 1.12 (LMDB)", "Instant Search", "sn-meilisearch", "Token / Prefix / Contains"),
    DUCKDB("duckdb", "DuckDB + Parquet (Embedded)", "Embedded OLAP", null, "Exact Substring (ILIKE)");

    private final String id;
    private final String displayName;
    private final String category;
    private final String dockerContainerName;
    private final String matchSemantics;

    EngineType(String id, String displayName, String category, String dockerContainerName, String matchSemantics) {
        this.id = id;
        this.displayName = displayName;
        this.category = category;
        this.dockerContainerName = dockerContainerName;
        this.matchSemantics = matchSemantics;
    }

    public String id() { return id; }
    public String displayName() { return displayName; }
    public String category() { return category; }
    public String dockerContainerName() { return dockerContainerName; }
    public String matchSemantics() { return matchSemantics; }

    public static EngineType fromId(String id) {
        return Arrays.stream(values())
                .filter(e -> e.id.equalsIgnoreCase(id) || e.name().equalsIgnoreCase(id))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown engine: " + id));
    }
}

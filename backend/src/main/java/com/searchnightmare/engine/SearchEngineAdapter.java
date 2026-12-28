package com.searchnightmare.engine;

import com.searchnightmare.domain.EngineType;
import com.searchnightmare.domain.KeywordRecord;
import com.searchnightmare.domain.SearchFilter;
import com.searchnightmare.domain.SearchResult;

import java.io.Writer;
import java.nio.file.Path;
import java.util.List;

/**
 * Unified storage & search SPI implemented by all 6 competing engines.
 */
public interface SearchEngineAdapter {

    EngineType type();

    boolean isAvailable();

    void resetSchema(int numAnalyses) throws Exception;

    void ensureAnalysisPartition(int analysisId) throws Exception;

    /**
     * Bulk-load a generated CSV dataset using the engine's fastest native bulk path.
     * Returns number of rows loaded.
     */
    long loadFromCsv(Path csvPath, int numAnalyses) throws Exception;

    /**
     * Ingest a micro-batch of records (used by the live RabbitMQ ingestion pipeline).
     */
    void ingestBatch(int analysisId, List<KeywordRecord> batch) throws Exception;

    /**
     * Build / materialize secondary search indexes after bulk ingestion.
     * Returns index build duration in milliseconds.
     */
    long buildIndexes() throws Exception;

    /**
     * Execute an 8-column filtered query with optional sorting, exact count, aggregates, and explain plan.
     */
    SearchResult search(SearchFilter filter) throws Exception;

    /**
     * Stream filtered records as CSV without buffering the full result set in JVM heap.
     */
    long streamCsvExport(SearchFilter filter, Writer writer, int maxRows) throws Exception;

    /**
     * Return engine-reported row count and disk footprint (table + indexes).
     */
    StorageStats storageStats() throws Exception;

    default boolean supportsAggregates() {
        return true;
    }

    record StorageStats(
            long rowCount,
            long dataBytes,
            long indexBytes,
            long totalBytes
    ) {
        public double dataMb() { return dataBytes / (1024.0 * 1024.0); }
        public double indexMb() { return indexBytes / (1024.0 * 1024.0); }
        public double totalMb() { return totalBytes / (1024.0 * 1024.0); }
    }
}

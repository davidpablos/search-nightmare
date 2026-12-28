package com.searchnightmare.engine;

import com.searchnightmare.benchmark.BenchmarkQueryCatalog;
import com.searchnightmare.config.NightmareProperties;
import com.searchnightmare.domain.SearchFilter;
import com.searchnightmare.domain.SearchResult;
import com.searchnightmare.generator.MarketingDatasetGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.StringWriter;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class DuckDbParquetAdapterTest {

    @Test
    void loadsParquetAndExecutesAllNineBenchmarkQueries(@TempDir Path tempDir) throws Exception {
        Path csvPath = tempDir.resolve("test_25k.csv");
        Path parquetPath = tempDir.resolve("test_25k.parquet");

        MarketingDatasetGenerator gen = new MarketingDatasetGenerator();
        gen.generateCsvDataset(csvPath, 25_000, 5, 20260808L, null);

        NightmareProperties props = new NightmareProperties();
        props.getEngines().getDuckdb().setParquetPath(parquetPath.toString());

        DuckDbParquetAdapter adapter = new DuckDbParquetAdapter(props);
        adapter.resetSchema(5);
        long loaded = adapter.loadFromCsv(csvPath, 5);
        assertThat(loaded).isEqualTo(25_000);

        SearchEngineAdapter.StorageStats stats = adapter.storageStats();
        assertThat(stats.rowCount()).isEqualTo(25_000);
        assertThat(stats.totalBytes()).isPositive();

        for (BenchmarkQueryCatalog.QuerySpec spec : BenchmarkQueryCatalog.all()) {
            SearchResult res = adapter.search(spec.filter());
            assertThat(res.queryTimeMs()).isGreaterThanOrEqualTo(0.0);
            assertThat(res.executedQuery()).contains("read_parquet");
            if (spec.requiresAggregates()) {
                assertThat(res.aggregates()).isNotNull();
            }
        }

        // Verify streaming CSV export
        StringWriter sw = new StringWriter();
        long exported = adapter.streamCsvExport(
                SearchFilter.builder().geoTarget("españa").limit(100).build(), sw, 100);
        assertThat(exported).isGreaterThan(0).isLessThanOrEqualTo(100);
        assertThat(sw.toString()).startsWith("id,analysis_id,keyword");
    }
}

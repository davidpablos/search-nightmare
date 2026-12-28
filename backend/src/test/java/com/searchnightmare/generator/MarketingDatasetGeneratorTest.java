package com.searchnightmare.generator;

import com.searchnightmare.domain.KeywordRecord;
import com.searchnightmare.engine.CsvRecordReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MarketingDatasetGeneratorTest {

    private final MarketingDatasetGenerator generator = new MarketingDatasetGenerator();

    @Test
    void generatesDeterministicRealisticRecordsAndRoundTripsCsv(@TempDir Path tempDir) throws Exception {
        Path csv1 = tempDir.resolve("run1.csv");
        Path csv2 = tempDir.resolve("run2.csv");

        generator.generateCsvDataset(csv1, 500, 5, 20260808L, null);
        generator.generateCsvDataset(csv2, 500, 5, 20260808L, null);

        List<KeywordRecord> rows1 = new ArrayList<>();
        List<KeywordRecord> rows2 = new ArrayList<>();
        CsvRecordReader.streamBatches(csv1, 100, rows1::addAll);
        CsvRecordReader.streamBatches(csv2, 100, rows2::addAll);

        assertThat(rows1).hasSize(500);
        assertThat(rows1).isEqualTo(rows2);

        KeywordRecord sample = rows1.get(0);
        assertThat(sample.keyword()).isNotBlank();
        assertThat(sample.seedTerm()).isNotBlank();
        assertThat(sample.categoryPath()).contains(">");
        assertThat(sample.brand()).isNotBlank();
        assertThat(sample.geoTarget()).contains(">");
        assertThat(sample.campaignTag()).contains("_");
        assertThat(sample.landingUrl()).startsWith("https://");
        assertThat(sample.adSnippet()).isNotBlank();
        assertThat(sample.searchVolume()).isPositive();
        assertThat(sample.cpcCents()).isPositive();
    }
}

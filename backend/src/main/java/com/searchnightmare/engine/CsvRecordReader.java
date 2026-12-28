package com.searchnightmare.engine;

import com.searchnightmare.domain.KeywordRecord;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Fast, zero-dependency streaming RFC-4180 CSV parser for KeywordRecord files.
 */
public final class CsvRecordReader {

    private CsvRecordReader() {}

    public static long streamBatches(Path csvPath, int batchSize, Consumer<List<KeywordRecord>> batchConsumer) throws IOException {
        long total = 0;
        List<KeywordRecord> batch = new ArrayList<>(batchSize);
        try (BufferedReader br = Files.newBufferedReader(csvPath, StandardCharsets.UTF_8)) {
            String header = br.readLine(); // skip header
            if (header == null) return 0;
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                batch.add(parseLine(line));
                total++;
                if (batch.size() >= batchSize) {
                    batchConsumer.accept(batch);
                    batch = new ArrayList<>(batchSize);
                }
            }
            if (!batch.isEmpty()) {
                batchConsumer.accept(batch);
            }
        }
        return total;
    }

    public static KeywordRecord parseLine(String line) {
        String[] fields = new String[14];
        int fieldIdx = 0;
        int len = line.length();
        int i = 0;
        StringBuilder sb = new StringBuilder(64);

        while (i <= len && fieldIdx < 14) {
            sb.setLength(0);
            if (i < len && line.charAt(i) == '"') {
                i++; // skip opening quote
                while (i < len) {
                    char c = line.charAt(i);
                    if (c == '"') {
                        if (i + 1 < len && line.charAt(i + 1) == '"') {
                            sb.append('"');
                            i += 2;
                        } else {
                            i++; // closing quote
                            break;
                        }
                    } else {
                        sb.append(c);
                        i++;
                    }
                }
                if (i < len && line.charAt(i) == ',') i++;
            } else {
                int start = i;
                while (i < len && line.charAt(i) != ',') i++;
                sb.append(line, start, i);
                if (i < len && line.charAt(i) == ',') i++;
            }
            fields[fieldIdx++] = sb.toString();
        }

        return new KeywordRecord(
                Long.parseLong(fields[0]),
                Integer.parseInt(fields[1]),
                fields[2],
                fields[3],
                fields[4],
                fields[5],
                fields[6],
                fields[7],
                fields[8],
                fields[9],
                Integer.parseInt(fields[10]),
                Integer.parseInt(fields[11]),
                Double.parseDouble(fields[12]),
                Integer.parseInt(fields[13])
        );
    }
}

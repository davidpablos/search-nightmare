package com.searchnightmare.benchmark;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Samples container memory usage via `docker stats --no-stream` (or JVM memory for embedded DuckDB)
 * in a background virtual thread to report peak RAM consumption accurately.
 */
public class DockerStatsMonitor implements AutoCloseable {

    private final String containerName;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final AtomicReference<Double> peakMb = new AtomicReference<>(0.0);
    private final Thread sampler;

    public DockerStatsMonitor(String containerName) {
        this.containerName = containerName;
        this.sampler = Thread.ofVirtual().name("ram-sampler-" + (containerName != null ? containerName : "jvm")).start(this::loop);
    }

    private void loop() {
        while (running.get()) {
            double mb = sampleOnce();
            peakMb.accumulateAndGet(mb, Math::max);
            try {
                Thread.sleep(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private double sampleOnce() {
        if (containerName == null || containerName.isBlank()) {
            // Embedded DuckDB runs inside JVM + native off-heap; read process RSS from /proc/self/status
            return readProcessRssMb();
        }
        try {
            Process p = new ProcessBuilder("docker", "stats", "--no-stream", "--format", "{{.MemUsage}}", containerName)
                    .redirectErrorStream(true)
                    .start();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line = br.readLine();
                p.waitFor();
                if (line != null && !line.isBlank()) {
                    return parseDockerMemToMb(line);
                }
            }
        } catch (Exception ignored) {
        }
        return 0.0;
    }

    private static double readProcessRssMb() {
        try {
            for (String line : java.nio.file.Files.readAllLines(java.nio.file.Path.of("/proc/self/status"))) {
                if (line.startsWith("VmRSS:")) {
                    String[] parts = line.trim().split("\\s+");
                    if (parts.length >= 2) {
                        return Double.parseDouble(parts[1]) / 1024.0;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        Runtime rt = Runtime.getRuntime();
        return (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0);
    }

    static double parseDockerMemToMb(String raw) {
        // Format: "1.42GiB / 6GiB" or "512.3MiB / 6GiB"
        String used = raw.split("/")[0].trim().toUpperCase(Locale.ROOT);
        try {
            if (used.endsWith("GIB") || used.endsWith("GB")) {
                return Double.parseDouble(used.replaceAll("[^0-9.]", "")) * 1024.0;
            }
            if (used.endsWith("MIB") || used.endsWith("MB")) {
                return Double.parseDouble(used.replaceAll("[^0-9.]", ""));
            }
            if (used.endsWith("KIB") || used.endsWith("KB")) {
                return Double.parseDouble(used.replaceAll("[^0-9.]", "")) / 1024.0;
            }
        } catch (NumberFormatException ignored) {
        }
        return 0.0;
    }

    public double peakRamMb() {
        return Math.round(peakMb.get() * 10.0) / 10.0;
    }

    @Override
    public void close() {
        running.set(false);
        sampler.interrupt();
    }
}

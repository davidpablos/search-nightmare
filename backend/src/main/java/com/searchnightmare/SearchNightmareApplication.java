package com.searchnightmare;

import com.searchnightmare.benchmark.BenchmarkRunnerService;
import com.searchnightmare.config.NightmareProperties;
import com.searchnightmare.domain.EngineType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;

@SpringBootApplication
@EnableConfigurationProperties(NightmareProperties.class)
public class SearchNightmareApplication {

    private static final Logger log = LoggerFactory.getLogger(SearchNightmareApplication.class);

    public static void main(String[] args) {
        boolean cliMode = Arrays.stream(args)
                .anyMatch(a -> a.startsWith("--benchmark") || a.startsWith("--generate-dataset"));

        SpringApplication app = new SpringApplication(SearchNightmareApplication.class);
        if (cliMode) {
            app.setWebApplicationType(WebApplicationType.NONE);
        }
        ConfigurableApplicationContext ctx = app.run(args);
        if (cliMode) {
            int exitCode = SpringApplication.exit(ctx, () -> 0);
            System.exit(exitCode);
        }
    }

    @Bean
    ApplicationRunner cliRunner(BenchmarkRunnerService benchmarkService) {
        return (ApplicationArguments args) -> {
            if (args.containsOption("generate-dataset")) {
                long rows = parseLongOpt(args, "rows", 2_000_000L);
                int analyses = (int) parseLongOpt(args, "analyses", 5);
                benchmarkService.ensureDataset(rows, analyses);
                return;
            }
            if (args.containsOption("benchmark")) {
                long rows = parseLongOpt(args, "rows", 2_000_000L);
                int analyses = (int) parseLongOpt(args, "analyses", 5);
                int warm = (int) parseLongOpt(args, "warm", 5);
                String runId = args.containsOption("run-id")
                        ? args.getOptionValues("run-id").get(0)
                        : "bench-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now());
                boolean merge = args.containsOption("merge");

                List<EngineType> engines;
                if (args.containsOption("engines")) {
                    engines = Arrays.stream(args.getOptionValues("engines").get(0).split(","))
                            .map(String::trim)
                            .filter(s -> !s.isEmpty())
                            .map(EngineType::fromId)
                            .toList();
                } else {
                    engines = List.of(EngineType.values());
                }

                log.info("CLI Benchmark starting: runId={}, rows={}, engines={}", runId, rows, engines);
                benchmarkService.runAndSave(runId, engines, rows, analyses, warm, merge);
            }
        };
    }

    private static long parseLongOpt(ApplicationArguments args, String name, long defaultVal) {
        if (!args.containsOption(name)) return defaultVal;
        return Long.parseLong(args.getOptionValues(name).get(0));
    }
}

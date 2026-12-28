package com.searchnightmare.domain;

import java.util.List;

public record SearchResult(
        String engineId,
        String engineName,
        List<KeywordRecord> rows,
        long totalMatches,
        boolean exactTotal,
        double queryTimeMs,
        AggregateStats aggregates,
        String executedQuery,
        String explainPlan
) {
    public record AggregateStats(
            long matchedCount,
            double avgCpcCents,
            long totalSearchVolume,
            long totalEstimatedClicks,
            double avgCompetition
    ) {
        public static AggregateStats empty() {
            return new AggregateStats(0, 0.0, 0, 0, 0.0);
        }
    }
}

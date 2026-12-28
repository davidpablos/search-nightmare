package com.searchnightmare.domain;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public record SearchFilter(
        Integer analysisId,
        String keyword,
        String seedTerm,
        String categoryPath,
        String brand,
        String geoTarget,
        String campaignTag,
        String landingUrl,
        String adSnippet,
        String sortBy,
        String sortDir,
        int limit,
        int offset,
        boolean includeCount,
        boolean includeAggregates,
        boolean includeExplain
) {
    private static final Set<String> ALLOWED_SORT_COLUMNS = Set.of(
            "id", "search_volume", "cpc_cents", "competition", "estimated_clicks"
    );

    public static SearchFilter empty() {
        return new SearchFilter(null, null, null, null, null, null, null, null, null,
                "search_volume", "DESC", 50, 0, true, true, false);
    }

    public static Builder builder() {
        return new Builder();
    }

    public Map<String, String> activeTextFilters() {
        Map<String, String> map = new LinkedHashMap<>();
        putIfPresent(map, "keyword", keyword);
        putIfPresent(map, "seed_term", seedTerm);
        putIfPresent(map, "category_path", categoryPath);
        putIfPresent(map, "brand", brand);
        putIfPresent(map, "geo_target", geoTarget);
        putIfPresent(map, "campaign_tag", campaignTag);
        putIfPresent(map, "landing_url", landingUrl);
        putIfPresent(map, "ad_snippet", adSnippet);
        return map;
    }

    private static void putIfPresent(Map<String, String> map, String col, String val) {
        if (val != null && !val.isBlank()) {
            map.put(col, val.trim());
        }
    }

    public String safeSortColumn() {
        if (sortBy != null && ALLOWED_SORT_COLUMNS.contains(sortBy.toLowerCase())) {
            return sortBy.toLowerCase();
        }
        return "search_volume";
    }

    public String safeSortDir() {
        return "ASC".equalsIgnoreCase(sortDir) ? "ASC" : "DESC";
    }

    public int safeLimit() {
        return Math.max(0, Math.min(limit, 5000));
    }

    public int safeOffset() {
        return Math.max(0, offset);
    }

    public static class Builder {
        private Integer analysisId;
        private String keyword;
        private String seedTerm;
        private String categoryPath;
        private String brand;
        private String geoTarget;
        private String campaignTag;
        private String landingUrl;
        private String adSnippet;
        private String sortBy = "search_volume";
        private String sortDir = "DESC";
        private int limit = 50;
        private int offset = 0;
        private boolean includeCount = true;
        private boolean includeAggregates = false;
        private boolean includeExplain = false;

        public Builder analysisId(Integer v) { this.analysisId = v; return this; }
        public Builder keyword(String v) { this.keyword = v; return this; }
        public Builder seedTerm(String v) { this.seedTerm = v; return this; }
        public Builder categoryPath(String v) { this.categoryPath = v; return this; }
        public Builder brand(String v) { this.brand = v; return this; }
        public Builder geoTarget(String v) { this.geoTarget = v; return this; }
        public Builder campaignTag(String v) { this.campaignTag = v; return this; }
        public Builder landingUrl(String v) { this.landingUrl = v; return this; }
        public Builder adSnippet(String v) { this.adSnippet = v; return this; }
        public Builder sortBy(String v) { this.sortBy = v; return this; }
        public Builder sortDir(String v) { this.sortDir = v; return this; }
        public Builder limit(int v) { this.limit = v; return this; }
        public Builder offset(int v) { this.offset = v; return this; }
        public Builder includeCount(boolean v) { this.includeCount = v; return this; }
        public Builder includeAggregates(boolean v) { this.includeAggregates = v; return this; }
        public Builder includeExplain(boolean v) { this.includeExplain = v; return this; }

        public SearchFilter build() {
            return new SearchFilter(analysisId, keyword, seedTerm, categoryPath, brand, geoTarget,
                    campaignTag, landingUrl, adSnippet, sortBy, sortDir, limit, offset,
                    includeCount, includeAggregates, includeExplain);
        }
    }
}

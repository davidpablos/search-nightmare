package com.searchnightmare.domain;

public record KeywordRecord(
        long id,
        int analysisId,
        String keyword,
        String seedTerm,
        String categoryPath,
        String brand,
        String geoTarget,
        String campaignTag,
        String landingUrl,
        String adSnippet,
        int searchVolume,
        int cpcCents,
        double competition,
        int estimatedClicks
) {
    public String toCsvRow() {
        return id + "," +
                analysisId + "," +
                csvEscape(keyword) + "," +
                csvEscape(seedTerm) + "," +
                csvEscape(categoryPath) + "," +
                csvEscape(brand) + "," +
                csvEscape(geoTarget) + "," +
                csvEscape(campaignTag) + "," +
                csvEscape(landingUrl) + "," +
                csvEscape(adSnippet) + "," +
                searchVolume + "," +
                cpcCents + "," +
                String.format(java.util.Locale.US, "%.4f", competition) + "," +
                estimatedClicks;
    }

    public static String csvHeader() {
        return "id,analysis_id,keyword,seed_term,category_path,brand,geo_target,campaign_tag,landing_url,ad_snippet,search_volume,cpc_cents,competition,estimated_clicks";
    }

    private static String csvEscape(String value) {
        if (value == null) return "";
        boolean needsQuotes = value.indexOf(',') >= 0 || value.indexOf('"') >= 0 || value.indexOf('\n') >= 0;
        if (!needsQuotes) return value;
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }
}

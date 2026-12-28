package com.searchnightmare.benchmark;

import com.searchnightmare.domain.SearchFilter;

import java.util.List;

/**
 * The 9 canonical "Search Nightmare" benchmark queries testing selective filters,
 * multi-column combinations (up to all 8 columns), low-selectivity sorting,
 * 2-char trigram blind spots, broad counts, analytical aggregations, and deep pagination.
 */
public final class BenchmarkQueryCatalog {

    private BenchmarkQueryCatalog() {}

    public record QuerySpec(
            String id,
            String name,
            String description,
            String category,
            boolean requiresAggregates,
            SearchFilter filter
    ) {}

    public static List<QuerySpec> all() {
        return List.of(
                new QuerySpec(
                        "Q1",
                        "Selective 1-Col Substring",
                        "landing_url contains 'pegasus' (selective ~1% match, top 50 by volume)",
                        "SINGLE_COL",
                        false,
                        SearchFilter.builder()
                                .landingUrl("pegasus")
                                .sortBy("search_volume").sortDir("DESC")
                                .limit(50).offset(0)
                                .includeCount(false).includeAggregates(false)
                                .build()
                ),
                new QuerySpec(
                        "Q2",
                        "Realistic 3-Col Filter",
                        "keyword='running' + geo_target='madrid' + brand='nike' (top 50)",
                        "MULTI_COL",
                        false,
                        SearchFilter.builder()
                                .keyword("running")
                                .geoTarget("madrid")
                                .brand("nike")
                                .sortBy("search_volume").sortDir("DESC")
                                .limit(50).offset(0)
                                .includeCount(false).includeAggregates(false)
                                .build()
                ),
                new QuerySpec(
                        "Q3",
                        "Heavy 5-Col Simultaneous",
                        "keyword='ofertas' + category='tecnología' + geo='españa' + campaign='mobile' + snippet='envío'",
                        "MULTI_COL",
                        false,
                        SearchFilter.builder()
                                .keyword("ofertas")
                                .categoryPath("tecnología")
                                .geoTarget("españa")
                                .campaignTag("mobile")
                                .adSnippet("envío")
                                .sortBy("search_volume").sortDir("DESC")
                                .limit(50).offset(0)
                                .includeCount(false).includeAggregates(false)
                                .build()
                ),
                new QuerySpec(
                        "Q4",
                        "Nightmare ALL 8 Columns",
                        "All 8 text columns filtered simultaneously (keyword, seed, category, brand, geo, campaign, url, snippet)",
                        "ALL_8_COLS",
                        false,
                        SearchFilter.builder()
                                .keyword("comprar")
                                .seedTerm("running")
                                .categoryPath("calzado")
                                .brand("nike")
                                .geoTarget("madrid")
                                .campaignTag("2026")
                                .landingUrl("deportes")
                                .adSnippet("gratis")
                                .sortBy("search_volume").sortDir("DESC")
                                .limit(50).offset(0)
                                .includeCount(false).includeAggregates(false)
                                .build()
                ),
                new QuerySpec(
                        "Q5",
                        "Low-Selectivity + Sort Top 50",
                        "keyword='comprar' + geo='españa' ORDER BY search_volume DESC LIMIT 50 (classic GIN heap-sort stress)",
                        "SORT_STRESS",
                        false,
                        SearchFilter.builder()
                                .keyword("comprar")
                                .geoTarget("españa")
                                .sortBy("search_volume").sortDir("DESC")
                                .limit(50).offset(0)
                                .includeCount(false).includeAggregates(false)
                                .build()
                ),
                new QuerySpec(
                        "Q6",
                        "Short 2-Char Substring",
                        "geo_target contains 'ma' (exposes 3-gram index blind spot on <3 chars)",
                        "SHORT_TERM",
                        false,
                        SearchFilter.builder()
                                .geoTarget("ma")
                                .sortBy("search_volume").sortDir("DESC")
                                .limit(50).offset(0)
                                .includeCount(false).includeAggregates(false)
                                .build()
                ),
                new QuerySpec(
                        "Q7",
                        "Broad Exact COUNT(*)",
                        "Exact match count for keyword='ofertas' + campaign_tag='mobile'",
                        "COUNT",
                        false,
                        SearchFilter.builder()
                                .keyword("ofertas")
                                .campaignTag("mobile")
                                .limit(0).offset(0)
                                .includeCount(true).includeAggregates(false)
                                .build()
                ),
                new QuerySpec(
                        "Q8",
                        "Analytical Aggregation",
                        "COUNT(*), AVG(cpc_cents), SUM(search_volume) for category='deportes' + geo='españa' + campaign='performance'",
                        "AGGREGATE",
                        true,
                        SearchFilter.builder()
                                .categoryPath("deportes")
                                .geoTarget("españa")
                                .campaignTag("performance")
                                .limit(0).offset(0)
                                .includeCount(true).includeAggregates(true)
                                .build()
                ),
                new QuerySpec(
                        "Q9",
                        "Deep Pagination (Offset 5,000)",
                        "geo='españa' + campaign='2026' ORDER BY search_volume DESC LIMIT 50 OFFSET 5000",
                        "DEEP_PAGE",
                        false,
                        SearchFilter.builder()
                                .geoTarget("españa")
                                .campaignTag("2026")
                                .sortBy("search_volume").sortDir("DESC")
                                .limit(50).offset(5000)
                                .includeCount(false).includeAggregates(false)
                                .build()
                )
        );
    }
}

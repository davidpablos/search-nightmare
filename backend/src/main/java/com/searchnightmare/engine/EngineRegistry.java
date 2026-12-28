package com.searchnightmare.engine;

import com.searchnightmare.domain.EngineType;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class EngineRegistry {

    private final Map<EngineType, SearchEngineAdapter> adapters = new LinkedHashMap<>();

    public EngineRegistry(List<SearchEngineAdapter> adapterList) {
        for (EngineType type : EngineType.values()) {
            adapterList.stream()
                    .filter(a -> a.type() == type)
                    .findFirst()
                    .ifPresent(a -> adapters.put(type, a));
        }
    }

    public SearchEngineAdapter get(EngineType type) {
        SearchEngineAdapter adapter = adapters.get(type);
        if (adapter == null) {
            throw new IllegalArgumentException("No adapter registered for " + type);
        }
        return adapter;
    }

    public SearchEngineAdapter getById(String id) {
        return get(EngineType.fromId(id));
    }

    public Collection<SearchEngineAdapter> all() {
        return adapters.values();
    }

    public List<EngineStatus> statuses() {
        return adapters.values().stream()
                .map(a -> {
                    boolean up = a.isAvailable();
                    long rows = 0;
                    double totalMb = 0;
                    if (up) {
                        try {
                            SearchEngineAdapter.StorageStats st = a.storageStats();
                            rows = st.rowCount();
                            totalMb = Math.round(st.totalMb() * 10.0) / 10.0;
                        } catch (Exception ignored) {
                        }
                    }
                    return new EngineStatus(
                            a.type().id(),
                            a.type().displayName(),
                            a.type().category(),
                            a.type().matchSemantics(),
                            up,
                            rows,
                            totalMb,
                            a.supportsAggregates()
                    );
                })
                .toList();
    }

    public record EngineStatus(
            String id,
            String displayName,
            String category,
            String matchSemantics,
            boolean available,
            long rowCount,
            double totalMb,
            boolean supportsAggregates
    ) {}
}

import { useEffect, useMemo, useRef, useState } from 'react';
import {
  ChevronLeft,
  ChevronRight,
  Code2,
  Download,
  Loader2,
  RotateCcw,
  Sparkles,
  Trophy,
  Zap,
} from 'lucide-react';
import { api } from '../api';
import type { EngineStatus, RaceEntry, SearchFilter, SearchResult } from '../types';

interface Props {
  engines: EngineStatus[];
}

const DEFAULT_FILTER: SearchFilter = {
  analysisId: null,
  keyword: '',
  seedTerm: '',
  categoryPath: '',
  brand: '',
  geoTarget: '',
  campaignTag: '',
  landingUrl: '',
  adSnippet: '',
  sortBy: 'search_volume',
  sortDir: 'DESC',
  limit: 50,
  offset: 0,
  includeCount: true,
  includeAggregates: true,
  includeExplain: false,
};

const TEXT_COLS: { key: keyof SearchFilter; label: string; placeholder: string }[] = [
  { key: 'keyword', label: '1. keyword', placeholder: 'running, comprar...' },
  { key: 'seedTerm', label: '2. seed_term', placeholder: 'zapatillas...' },
  { key: 'categoryPath', label: '3. category_path', placeholder: 'Deportes, Calzado...' },
  { key: 'brand', label: '4. brand', placeholder: 'Nike, Dyson...' },
  { key: 'geoTarget', label: '5. geo_target', placeholder: 'Madrid, España...' },
  { key: 'campaignTag', label: '6. campaign_tag', placeholder: '2026, Mobile...' },
  { key: 'landingUrl', label: '7. landing_url', placeholder: 'pegasus, running...' },
  { key: 'adSnippet', label: '8. ad_snippet', placeholder: 'envío gratis...' },
];

const PRESET_FILTERS: { label: string; patch: Partial<SearchFilter> }[] = [
  { label: 'Q1 · Selective URL (pegasus)', patch: { landingUrl: 'pegasus' } },
  { label: 'Q2 · 3-Col (running + madrid + nike)', patch: { keyword: 'running', geoTarget: 'madrid', brand: 'nike' } },
  {
    label: 'Q4 · ALL 8 Columns Nightmare',
    patch: {
      keyword: 'comprar',
      seedTerm: 'running',
      categoryPath: 'calzado',
      brand: 'nike',
      geoTarget: 'madrid',
      campaignTag: '2026',
      landingUrl: 'deportes',
      adSnippet: 'gratis',
    },
  },
  { label: 'Q5 · Low Selectivity Sort (comprar + españa)', patch: { keyword: 'comprar', geoTarget: 'españa' } },
  { label: 'Q6 · 2-Char Trigram Trap (%ma%)', patch: { geoTarget: 'ma' } },
];

export function ExplorerTab({ engines }: Props) {
  const onlineEngines = useMemo(() => engines.filter((e) => e.available), [engines]);
  const [selectedEngine, setSelectedEngine] = useState<string>('postgres');
  const [filter, setFilter] = useState<SearchFilter>(DEFAULT_FILTER);
  const [result, setResult] = useState<SearchResult | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [showQueryDrawer, setShowQueryDrawer] = useState(false);
  const [useQueryCache, setUseQueryCache] = useState(false);
  const [exporting, setExporting] = useState(false);

  const [raceResults, setRaceResults] = useState<RaceEntry[] | null>(null);
  const [racing, setRacing] = useState(false);
  const abortRef = useRef<AbortController | null>(null);

  useEffect(() => {
    if (onlineEngines.length > 0 && !onlineEngines.some((e) => e.id === selectedEngine)) {
      const withRows = onlineEngines.find((e) => e.rowCount > 0) || onlineEngines[0];
      setSelectedEngine(withRows.id);
    }
  }, [onlineEngines, selectedEngine]);

  // Debounced live search with AbortController cancellation
  useEffect(() => {
    if (!onlineEngines.some((e) => e.id === selectedEngine)) return;
    const timeout = setTimeout(async () => {
      abortRef.current?.abort();
      const ctrl = new AbortController();
      abortRef.current = ctrl;
      setLoading(true);
      setError(null);
      try {
        const res = await api.search(selectedEngine, filter, ctrl.signal, useQueryCache);
        setResult(res);
      } catch (err) {
        if ((err as Error).name !== 'AbortError') {
          setError(err instanceof Error ? err.message : 'Query failed');
        }
      } finally {
        if (!ctrl.signal.aborted) setLoading(false);
      }
    }, 240);

    return () => clearTimeout(timeout);
  }, [selectedEngine, filter, onlineEngines, useQueryCache]);

  const updateTextFilter = (key: keyof SearchFilter, value: string) => {
    setFilter((prev) => ({ ...prev, [key]: value, offset: 0 }));
  };

  const applyPreset = (patch: Partial<SearchFilter>) => {
    setFilter({ ...DEFAULT_FILTER, ...patch, includeExplain: filter.includeExplain });
  };

  const runSideBySideRace = async () => {
    setRacing(true);
    try {
      const res = await api.race(filter);
      setRaceResults(res);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Race failed');
    } finally {
      setRacing(false);
    }
  };

  const handleExportCsv = async () => {
    setExporting(true);
    try {
      await api.exportCsv(selectedEngine, filter, 100000);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Export failed');
    } finally {
      setExporting(false);
    }
  };

  const activeFilterCount = TEXT_COLS.filter((c) => String(filter[c.key] || '').trim().length > 0).length;
  const currentPage = Math.floor(filter.offset / filter.limit) + 1;

  return (
    <div className="space-y-5">
      {/* Engine Switcher Bar */}
      <div className="glass-panel p-4 flex flex-wrap items-center justify-between gap-4">
        <div className="flex flex-wrap items-center gap-2">
          <span className="text-xs font-semibold uppercase tracking-wider text-slate-400 mr-1">Active Engine:</span>
          {engines.map((eng) => {
            const active = selectedEngine === eng.id;
            return (
              <button
                key={eng.id}
                disabled={!eng.available}
                onClick={() => {
                  setSelectedEngine(eng.id);
                  setFilter((f) => ({ ...f, offset: 0 }));
                }}
                className={`flex items-center gap-2 px-3 py-1.5 rounded-lg text-xs font-medium border transition ${
                  active
                    ? 'bg-indigo-600/25 border-indigo-400 text-indigo-100 shadow-sm shadow-indigo-500/20'
                    : eng.available
                    ? 'bg-slate-950/70 border-slate-800 text-slate-300 hover:border-slate-600'
                    : 'bg-slate-950/30 border-slate-800/50 text-slate-600 cursor-not-allowed'
                }`}
              >
                <span className={`w-2 h-2 rounded-full ${eng.available ? 'bg-emerald-400' : 'bg-slate-700'}`} />
                <span>{eng.displayName}</span>
                {eng.available && (
                  <span className="font-mono text-[10px] px-1.5 py-0.5 rounded bg-slate-900 text-slate-400">
                    {eng.rowCount.toLocaleString()} rows
                  </span>
                )}
              </button>
            );
          })}
        </div>

        <div className="flex items-center gap-2">
          <button
            onClick={runSideBySideRace}
            disabled={racing || onlineEngines.length === 0}
            className="flex items-center gap-1.5 px-3.5 py-1.5 rounded-lg text-xs font-semibold bg-amber-500/15 text-amber-300 border border-amber-500/35 hover:bg-amber-500/25 disabled:opacity-40 transition"
          >
            {racing ? <Loader2 className="w-3.5 h-3.5 animate-spin" /> : <Trophy className="w-3.5 h-3.5" />}
            Race All Online Engines
          </button>
          <button
            onClick={handleExportCsv}
            disabled={exporting || !result}
            className="flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium bg-slate-800 text-slate-200 border border-slate-700 hover:bg-slate-700 disabled:opacity-40 transition"
          >
            {exporting ? <Loader2 className="w-3.5 h-3.5 animate-spin" /> : <Download className="w-3.5 h-3.5" />}
            Stream CSV
          </button>
        </div>
      </div>

      {/* Presets + 8-Column Filter Matrix */}
      <div className="glass-panel p-4 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex flex-wrap items-center gap-2">
            <span className="flex items-center gap-1 text-xs font-semibold text-indigo-300">
              <Sparkles className="w-3.5 h-3.5" /> Nightmare Presets:
            </span>
            {PRESET_FILTERS.map((p) => (
              <button
                key={p.label}
                onClick={() => applyPreset(p.patch)}
                className="text-xs px-2.5 py-1 rounded-md bg-slate-800/80 hover:bg-indigo-500/20 border border-slate-700 hover:border-indigo-500/40 text-slate-300 hover:text-indigo-200 transition"
              >
                {p.label}
              </button>
            ))}
          </div>
          <div className="flex items-center gap-3">
            <label className="flex items-center gap-1.5 text-xs text-slate-400 cursor-pointer" title="Toggle 60s L1 Caffeine + L2 Valkey query result cache">
              <input
                type="checkbox"
                checked={useQueryCache}
                onChange={(e) => setUseQueryCache(e.target.checked)}
                className="rounded border-slate-700 bg-slate-900 text-emerald-500"
              />
              Query Cache (60s)
            </label>
            <label className="flex items-center gap-1.5 text-xs text-slate-400 cursor-pointer">
              <input
                type="checkbox"
                checked={filter.includeExplain}
                onChange={(e) => setFilter((f) => ({ ...f, includeExplain: e.target.checked }))}
                className="rounded border-slate-700 bg-slate-900 text-indigo-500"
              />
              EXPLAIN plan
            </label>
            <button
              onClick={() => {
                setFilter(DEFAULT_FILTER);
                setRaceResults(null);
              }}
              className="flex items-center gap-1 text-xs px-2.5 py-1 rounded-md bg-slate-900 border border-slate-700 text-slate-400 hover:text-white transition"
            >
              <RotateCcw className="w-3 h-3" /> Reset ({activeFilterCount})
            </button>
          </div>
        </div>

        {/* The 8 Filterable Text Columns */}
        <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3">
          {TEXT_COLS.map((col) => {
            const val = String(filter[col.key] || '');
            return (
              <div key={col.key} className="space-y-1">
                <label className="text-[11px] font-mono text-slate-400 flex justify-between">
                  <span>{col.label}</span>
                  {val && <span className="text-indigo-400">ILIKE %{val}%</span>}
                </label>
                <input
                  type="text"
                  value={val}
                  onChange={(e) => updateTextFilter(col.key, e.target.value)}
                  placeholder={col.placeholder}
                  className={`w-full px-3 py-1.5 rounded-lg text-sm bg-slate-950 border focus:outline-none focus:ring-2 focus:ring-indigo-500/50 transition ${
                    val ? 'border-indigo-500/60 text-white' : 'border-slate-800 text-slate-200 placeholder:text-slate-600'
                  }`}
                />
              </div>
            );
          })}
        </div>
      </div>

      {/* Side-by-Side Live Race Panel */}
      {raceResults && (
        <div className="glass-panel p-4 border-amber-500/30 bg-amber-500/5 space-y-3">
          <div className="flex items-center justify-between">
            <h3 className="text-sm font-semibold text-amber-200 flex items-center gap-2">
              <Trophy className="w-4 h-4 text-amber-400" />
              Live Side-by-Side Engine Race (Current {activeFilterCount}-column filter)
            </h3>
            <button onClick={() => setRaceResults(null)} className="text-xs text-slate-400 hover:text-white">
              Dismiss
            </button>
          </div>
          <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-3">
            {raceResults.map((r, i) => (
              <div
                key={r.engineId}
                className={`p-3 rounded-lg border ${
                  i === 0 && r.success
                    ? 'bg-emerald-500/10 border-emerald-500/40'
                    : 'bg-slate-900/90 border-slate-800'
                }`}
              >
                <div className="flex items-center justify-between">
                  <span className="text-xs font-semibold text-white">
                    #{i + 1} {r.engineName}
                  </span>
                  <span className="font-mono text-sm font-bold text-emerald-300">
                    {r.success ? `${r.queryTimeMs.toFixed(1)} ms` : 'ERR'}
                  </span>
                </div>
                <div className="mt-1 flex items-center justify-between text-[11px] text-slate-400 font-mono">
                  <span>{r.success ? `${r.totalMatches.toLocaleString()}${r.exactTotal ? '' : '+'} matches` : r.error}</span>
                  <span>{r.matchSemantics}</span>
                </div>
              </div>
            ))}
          </div>
        </div>
      )}

      {/* Telemetry & KPI Strip */}
      <div className="grid grid-cols-2 lg:grid-cols-5 gap-3">
        <div className="glass-panel p-3.5">
          <div className="text-[11px] uppercase tracking-wider text-slate-400 flex items-center gap-1">
            <Zap className="w-3.5 h-3.5 text-amber-400" /> Query Latency
          </div>
          <div className="mt-1 text-2xl font-bold font-mono text-white">
            {loading ? '...' : result ? `${result.queryTimeMs.toFixed(1)} ms` : '—'}
          </div>
          <div className="text-[11px] text-slate-500 truncate">{result?.engineName || selectedEngine}</div>
        </div>

        <div className="glass-panel p-3.5">
          <div className="text-[11px] uppercase tracking-wider text-slate-400">Matched Rows</div>
          <div className="mt-1 text-2xl font-bold font-mono text-indigo-300">
            {result && result.totalMatches >= 0
              ? `${result.totalMatches.toLocaleString()}${result.exactTotal ? '' : '+'}`
              : '—'}
          </div>
          <div className="text-[11px] text-slate-500">{result?.exactTotal ? 'Exact count' : 'Estimated / capped'}</div>
        </div>

        <div className="glass-panel p-3.5">
          <div className="text-[11px] uppercase tracking-wider text-slate-400">Avg CPC</div>
          <div className="mt-1 text-2xl font-bold font-mono text-emerald-300">
            {result?.aggregates ? `€${(result.aggregates.avgCpcCents / 100).toFixed(2)}` : 'N/A'}
          </div>
          <div className="text-[11px] text-slate-500">Across filtered slice</div>
        </div>

        <div className="glass-panel p-3.5">
          <div className="text-[11px] uppercase tracking-wider text-slate-400">Total Search Vol</div>
          <div className="mt-1 text-2xl font-bold font-mono text-sky-300">
            {result?.aggregates ? result.aggregates.totalSearchVolume.toLocaleString() : 'N/A'}
          </div>
          <div className="text-[11px] text-slate-500">Monthly impressions</div>
        </div>

        <div className="glass-panel p-3.5 flex flex-col justify-between">
          <div className="flex items-center justify-between">
            <span className="text-[11px] uppercase tracking-wider text-slate-400">Sort &amp; Query</span>
            <button
              onClick={() => setShowQueryDrawer((v) => !v)}
              className="text-xs text-indigo-400 hover:text-indigo-300 flex items-center gap-1"
            >
              <Code2 className="w-3.5 h-3.5" /> {showQueryDrawer ? 'Hide SQL' : 'View SQL'}
            </button>
          </div>
          <div className="flex gap-1.5 mt-2">
            <select
              value={filter.sortBy}
              onChange={(e) => setFilter((f) => ({ ...f, sortBy: e.target.value, offset: 0 }))}
              className="flex-1 bg-slate-950 border border-slate-800 rounded px-2 py-1 text-xs font-mono text-slate-200"
            >
              <option value="search_volume">search_volume</option>
              <option value="cpc_cents">cpc_cents</option>
              <option value="estimated_clicks">estimated_clicks</option>
              <option value="competition">competition</option>
              <option value="id">id</option>
            </select>
            <button
              onClick={() => setFilter((f) => ({ ...f, sortDir: f.sortDir === 'DESC' ? 'ASC' : 'DESC', offset: 0 }))}
              className="px-2 py-1 rounded bg-slate-950 border border-slate-800 text-xs font-mono text-indigo-300"
            >
              {filter.sortDir}
            </button>
          </div>
        </div>
      </div>

      {/* Executed Query & Explain Drawer */}
      {showQueryDrawer && result && (
        <div className="glass-panel p-4 space-y-3 font-mono text-xs">
          <div>
            <div className="text-slate-400 mb-1 uppercase text-[10px]">Executed Query ({result.engineId})</div>
            <pre className="p-3 rounded-lg bg-slate-950 border border-slate-800 overflow-x-auto text-emerald-300 whitespace-pre-wrap">
              {result.executedQuery}
            </pre>
          </div>
          {result.explainPlan && (
            <div>
              <div className="text-slate-400 mb-1 uppercase text-[10px]">EXPLAIN Plan</div>
              <pre className="p-3 rounded-lg bg-slate-950 border border-slate-800 overflow-x-auto text-amber-200 max-h-64">
                {result.explainPlan}
              </pre>
            </div>
          )}
        </div>
      )}

      {error && (
        <div className="rounded-xl bg-rose-500/10 border border-rose-500/30 p-3 text-sm text-rose-200">{error}</div>
      )}

      {/* Results Data Grid */}
      <div className="glass-panel overflow-hidden">
        <div className="overflow-x-auto">
          <table className="w-full text-left border-collapse text-xs">
            <thead>
              <tr className="bg-slate-900/95 border-b border-slate-800 text-slate-400 font-mono text-[11px]">
                <th className="py-2.5 px-3">Keyword</th>
                <th className="py-2.5 px-3">Seed</th>
                <th className="py-2.5 px-3">Category</th>
                <th className="py-2.5 px-3">Brand</th>
                <th className="py-2.5 px-3">Geo Target</th>
                <th className="py-2.5 px-3">Campaign</th>
                <th className="py-2.5 px-3">Landing URL</th>
                <th className="py-2.5 px-3">Ad Snippet</th>
                <th className="py-2.5 px-3 text-right">Volume</th>
                <th className="py-2.5 px-3 text-right">CPC</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-800/70">
              {loading && !result ? (
                <tr>
                  <td colSpan={10} className="py-12 text-center text-slate-500">
                    <Loader2 className="w-5 h-5 animate-spin inline mr-2" /> Running query...
                  </td>
                </tr>
              ) : result && result.rows.length > 0 ? (
                result.rows.map((r) => (
                  <tr key={`${r.analysisId}-${r.id}`} className="hover:bg-slate-800/40 transition">
                    <td className="py-2 px-3 font-medium text-slate-100 max-w-[220px] truncate" title={r.keyword}>
                      {r.keyword}
                    </td>
                    <td className="py-2 px-3 text-slate-300 max-w-[130px] truncate" title={r.seedTerm}>
                      {r.seedTerm}
                    </td>
                    <td className="py-2 px-3 text-slate-400 max-w-[160px] truncate" title={r.categoryPath}>
                      {r.categoryPath}
                    </td>
                    <td className="py-2 px-3">
                      <span className="px-2 py-0.5 rounded bg-indigo-500/15 text-indigo-300 font-mono text-[11px]">
                        {r.brand}
                      </span>
                    </td>
                    <td className="py-2 px-3 text-slate-300 max-w-[160px] truncate" title={r.geoTarget}>
                      {r.geoTarget}
                    </td>
                    <td className="py-2 px-3 font-mono text-[11px] text-amber-200/80 max-w-[160px] truncate" title={r.campaignTag}>
                      {r.campaignTag}
                    </td>
                    <td className="py-2 px-3 font-mono text-[11px] text-sky-400 max-w-[190px] truncate" title={r.landingUrl}>
                      {r.landingUrl}
                    </td>
                    <td className="py-2 px-3 text-slate-400 max-w-[220px] truncate" title={r.adSnippet}>
                      {r.adSnippet}
                    </td>
                    <td className="py-2 px-3 text-right font-mono font-semibold text-white">
                      {r.searchVolume.toLocaleString()}
                    </td>
                    <td className="py-2 px-3 text-right font-mono text-emerald-300">
                      €{(r.cpcCents / 100).toFixed(2)}
                    </td>
                  </tr>
                ))
              ) : (
                <tr>
                  <td colSpan={10} className="py-12 text-center text-slate-500">
                    {onlineEngines.length === 0
                      ? 'No database engines online. Start a Docker profile or generate DuckDB Parquet dataset.'
                      : 'No rows match the current filter combination.'}
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>

        {/* Pagination Footer */}
        <div className="px-4 py-3 border-t border-slate-800 flex items-center justify-between text-xs text-slate-400">
          <div>
            Showing rows{' '}
            <span className="font-mono text-slate-200">
              {result && result.rows.length > 0 ? filter.offset + 1 : 0}–{filter.offset + (result?.rows.length || 0)}
            </span>{' '}
            (Page {currentPage})
          </div>
          <div className="flex items-center gap-2">
            <button
              disabled={filter.offset === 0}
              onClick={() => setFilter((f) => ({ ...f, offset: Math.max(0, f.offset - f.limit) }))}
              className="flex items-center gap-1 px-2.5 py-1 rounded bg-slate-900 border border-slate-700 disabled:opacity-40 hover:text-white"
            >
              <ChevronLeft className="w-3.5 h-3.5" /> Prev
            </button>
            <button
              disabled={!result || result.rows.length < filter.limit}
              onClick={() => setFilter((f) => ({ ...f, offset: f.offset + f.limit }))}
              className="flex items-center gap-1 px-2.5 py-1 rounded bg-slate-900 border border-slate-700 disabled:opacity-40 hover:text-white"
            >
              Next <ChevronRight className="w-3.5 h-3.5" />
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}

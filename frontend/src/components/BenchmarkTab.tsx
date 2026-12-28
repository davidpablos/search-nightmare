import { useEffect, useMemo, useState } from 'react';
import {
  Bar,
  BarChart,
  CartesianGrid,
  Legend,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { Award, Cpu, HardDrive, Play, RefreshCw, Timer, Zap } from 'lucide-react';
import { api } from '../api';
import type { BenchmarkSuiteResult, EngineStatus } from '../types';

interface Props {
  engines: EngineStatus[];
}

const ENGINE_COLORS: Record<string, string> = {
  postgres: '#6366f1',
  paradedb: '#a855f7',
  clickhouse: '#f59e0b',
  opensearch: '#10b981',
  meilisearch: '#ec4899',
  duckdb: '#38bdf8',
};

type MetricMode = 'warmP50Ms' | 'warmP95Ms' | 'coldMs';

export function BenchmarkTab({ engines }: Props) {
  const [suite, setSuite] = useState<BenchmarkSuiteResult | null>(null);
  const [allRuns, setAllRuns] = useState<BenchmarkSuiteResult[]>([]);
  const [loading, setLoading] = useState(true);
  const [metricMode, setMetricMode] = useState<MetricMode>('warmP50Ms');
  const [logScale, setLogScale] = useState(false);
  const [benchStatus, setBenchStatus] = useState<{ running: boolean; message: string }>({ running: false, message: 'Idle' });

  const loadData = async () => {
    setLoading(true);
    try {
      const [latest, runs, st] = await Promise.all([
        api.getLatestBenchmark(),
        api.listBenchmarks(),
        api.getBenchmarkStatus(),
      ]);
      if ('engines' in latest) setSuite(latest);
      setAllRuns(runs);
      setBenchStatus(st);
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    loadData();
  }, []);

  const triggerQuickBenchmark = async () => {
    const onlineIds = engines.filter((e) => e.available).map((e) => e.id);
    if (onlineIds.length === 0) return;
    await api.triggerBenchmark(500000, onlineIds);
    setBenchStatus({ running: true, message: 'Benchmark started in background...' });
    const poll = setInterval(async () => {
      const st = await api.getBenchmarkStatus();
      setBenchStatus(st);
      if (!st.running) {
        clearInterval(poll);
        loadData();
      }
    }, 3000);
  };

  const okEngines = useMemo(
    () => (suite ? suite.engines.filter((e) => e.status === 'SUCCESS') : []),
    [suite]
  );

  // Compute executive winners
  const winners = useMemo(() => {
    if (okEngines.length === 0) return null;
    const fastestReady = [...okEngines].sort((a, b) => a.totalReadyTimeMs - b.totalReadyTimeMs)[0];
    const smallestDisk = [...okEngines].sort((a, b) => a.totalDiskMb - b.totalDiskMb)[0];
    const lowestRam = [...okEngines].filter((e) => e.peakContainerRamMb > 0).sort((a, b) => a.peakContainerRamMb - b.peakContainerRamMb)[0];
    const q4Winner = [...okEngines]
      .map((e) => ({ e, q: e.queries.find((x) => x.queryId === 'Q4' && x.supported) }))
      .filter((x) => x.q)
      .sort((a, b) => a.q!.warmP50Ms - b.q!.warmP50Ms)[0];
    const q8Winner = [...okEngines]
      .map((e) => ({ e, q: e.queries.find((x) => x.queryId === 'Q8' && x.supported) }))
      .filter((x) => x.q)
      .sort((a, b) => a.q!.warmP50Ms - b.q!.warmP50Ms)[0];
    return { fastestReady, smallestDisk, lowestRam, q4Winner, q8Winner };
  }, [okEngines]);

  // Chart data: Ready Time (Load + Index)
  const readyChartData = useMemo(
    () =>
      okEngines.map((e) => ({
        name: e.engineId,
        loadSec: Number((e.loadTimeMs / 1000).toFixed(2)),
        indexSec: Number((e.indexBuildTimeMs / 1000).toFixed(2)),
      })),
    [okEngines]
  );

  // Chart data: Disk & Peak RAM
  const storageChartData = useMemo(
    () =>
      okEngines.map((e) => ({
        name: e.engineId,
        dataMb: e.dataSizeMb,
        indexMb: e.indexSizeMb,
        peakRamMb: e.peakContainerRamMb,
      })),
    [okEngines]
  );

  // Chart data: Q1..Q9 latency per engine
  const queryIds = ['Q1', 'Q2', 'Q3', 'Q4', 'Q5', 'Q6', 'Q7', 'Q8', 'Q9'];
  const latencyChartData = useMemo(() => {
    return queryIds.map((qid) => {
      const row: Record<string, string | number> = { query: qid };
      for (const eng of okEngines) {
        const q = eng.queries.find((x) => x.queryId === qid);
        if (q && q.supported) {
          const val = q[metricMode];
          row[eng.engineId] = logScale ? Math.max(0.5, val) : val;
        }
      }
      return row;
    });
  }, [okEngines, metricMode, logScale]);

  const heatColor = (ms: number, minMs: number, maxMs: number) => {
    if (maxMs <= minMs) return 'bg-emerald-500/15 text-emerald-200';
    const ratio = (ms - minMs) / (maxMs - minMs);
    if (ratio < 0.15) return 'bg-emerald-500/25 text-emerald-200 font-bold';
    if (ratio < 0.45) return 'bg-sky-500/15 text-sky-200';
    if (ratio < 0.75) return 'bg-amber-500/20 text-amber-200';
    return 'bg-rose-500/25 text-rose-200';
  };

  if (loading) {
    return <div className="glass-panel p-12 text-center text-slate-400">Loading benchmark results...</div>;
  }

  if (!suite) {
    return (
      <div className="glass-panel p-12 text-center space-y-4">
        <Award className="w-10 h-10 mx-auto text-indigo-400" />
        <h2 className="text-lg font-bold text-white">No benchmark results recorded yet</h2>
        <p className="text-sm text-slate-400 max-w-lg mx-auto">
          Run <code className="text-indigo-300">./scripts/run-benchmarks.sh 2000000</code> from the repository root to run the isolated 6-engine benchmark suite, or trigger a quick run across online engines below.
        </p>
        <button
          onClick={triggerQuickBenchmark}
          disabled={benchStatus.running}
          className="inline-flex items-center gap-2 px-4 py-2 rounded-xl bg-indigo-600 hover:bg-indigo-500 text-white text-sm font-semibold"
        >
          <Play className="w-4 h-4" /> Run 500k Quick Benchmark (Online Engines)
        </button>
      </div>
    );
  }

  return (
    <div className="space-y-6">
      {/* Suite Header & Run Selector */}
      <div className="glass-panel p-4 flex flex-wrap items-center justify-between gap-4">
        <div>
          <div className="flex items-center gap-2">
            <h2 className="text-base font-bold text-white">Benchmark Colosseum Report</h2>
            <span className="font-mono text-xs px-2 py-0.5 rounded bg-indigo-500/20 text-indigo-300 border border-indigo-500/30">
              {suite.rowCount.toLocaleString()} rows · {suite.csvSizeMb} MB CSV
            </span>
          </div>
          <p className="text-xs text-slate-400 font-mono mt-0.5">
            {suite.hardware.os} · {suite.hardware.hostCpuCores} CPUs · Java {suite.hardware.javaVersion} · {suite.hardware.containerLimits}
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          {allRuns.length > 1 && (
            <select
              value={suite.runId}
              onChange={(e) => {
                const found = allRuns.find((r) => r.runId === e.target.value);
                if (found) setSuite(found);
              }}
              className="bg-slate-950 border border-slate-800 rounded-lg px-3 py-1.5 text-xs font-mono text-slate-200"
            >
              {allRuns.map((r) => (
                <option key={r.runId} value={r.runId}>
                  {r.runId} ({r.rowCount.toLocaleString()} rows)
                </option>
              ))}
            </select>
          )}
          <button
            onClick={loadData}
            className="p-2 rounded-lg bg-slate-900 border border-slate-800 text-slate-400 hover:text-white"
            title="Reload results"
          >
            <RefreshCw className="w-4 h-4" />
          </button>
          <button
            onClick={triggerQuickBenchmark}
            disabled={benchStatus.running || engines.every((e) => !e.available)}
            className="flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-indigo-600 hover:bg-indigo-500 disabled:opacity-40 text-xs font-semibold text-white"
          >
            <Play className="w-3.5 h-3.5" />
            {benchStatus.running ? 'Running...' : 'Quick 500k Re-Run'}
          </button>
        </div>
      </div>

      {/* Executive Winner Cards */}
      {winners && (
        <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3">
          <div className="glass-panel p-4 border-amber-500/30 bg-gradient-to-br from-amber-500/10 to-transparent">
            <div className="text-[11px] uppercase tracking-wider text-amber-300 flex items-center gap-1.5">
              <Zap className="w-3.5 h-3.5" /> Fastest Load + Index
            </div>
            <div className="mt-1.5 text-lg font-bold text-white">{winners.fastestReady.engineName}</div>
            <div className="text-xs font-mono text-amber-200 mt-0.5">
              {(winners.fastestReady.totalReadyTimeMs / 1000).toFixed(2)}s ready · {Math.round(winners.fastestReady.loadRowsPerSec).toLocaleString()} rows/s
            </div>
          </div>

          <div className="glass-panel p-4 border-sky-500/30 bg-gradient-to-br from-sky-500/10 to-transparent">
            <div className="text-[11px] uppercase tracking-wider text-sky-300 flex items-center gap-1.5">
              <HardDrive className="w-3.5 h-3.5" /> Smallest Disk Footprint
            </div>
            <div className="mt-1.5 text-lg font-bold text-white">{winners.smallestDisk.engineName}</div>
            <div className="text-xs font-mono text-sky-200 mt-0.5">
              {winners.smallestDisk.totalDiskMb.toFixed(1)} MB total (vs {suite.csvSizeMb} MB raw CSV)
            </div>
          </div>

          {winners.q4Winner && (
            <div className="glass-panel p-4 border-emerald-500/30 bg-gradient-to-br from-emerald-500/10 to-transparent">
              <div className="text-[11px] uppercase tracking-wider text-emerald-300 flex items-center gap-1.5">
                <Timer className="w-3.5 h-3.5" /> Q4: ALL 8 Columns Winner
              </div>
              <div className="mt-1.5 text-lg font-bold text-white">{winners.q4Winner.e.engineName}</div>
              <div className="text-xs font-mono text-emerald-200 mt-0.5">
                {winners.q4Winner.q!.warmP50Ms.toFixed(1)} ms warm p50 ({winners.q4Winner.q!.coldMs.toFixed(1)} ms cold)
              </div>
            </div>
          )}

          {winners.q8Winner && (
            <div className="glass-panel p-4 border-purple-500/30 bg-gradient-to-br from-purple-500/10 to-transparent">
              <div className="text-[11px] uppercase tracking-wider text-purple-300 flex items-center gap-1.5">
                <Cpu className="w-3.5 h-3.5" /> Q8: Analytics Winner
              </div>
              <div className="mt-1.5 text-lg font-bold text-white">{winners.q8Winner.e.engineName}</div>
              <div className="text-xs font-mono text-purple-200 mt-0.5">
                {winners.q8Winner.q!.warmP50Ms.toFixed(1)} ms warm p50 (AVG CPC + SUM Vol)
              </div>
            </div>
          )}
        </div>
      )}

      {/* Charts Row 1: Ingestion Ready Time & Disk/RAM Footprint */}
      <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
        <div className="glass-panel p-5">
          <h3 className="text-sm font-semibold text-white mb-1">Ingestion &amp; Index Build Time (seconds — lower is better)</h3>
          <p className="text-xs text-slate-400 mb-4">Stacked breakdown: bulk data load vs secondary search index materialization</p>
          <div className="h-72">
            <ResponsiveContainer width="100%" height="100%">
              <BarChart data={readyChartData} margin={{ top: 10, right: 16, left: 0, bottom: 5 }}>
                <CartesianGrid strokeDasharray="3 3" stroke="#1e293b" />
                <XAxis dataKey="name" stroke="#94a3b8" fontSize={12} />
                <YAxis stroke="#94a3b8" fontSize={12} unit="s" />
                <Tooltip contentStyle={{ backgroundColor: '#0f172a', border: '1px solid #334155', borderRadius: 8 }} />
                <Legend />
                <Bar dataKey="loadSec" name="Bulk Load (s)" stackId="a" fill="#6366f1" radius={[0, 0, 0, 0]} />
                <Bar dataKey="indexSec" name="Index Build (s)" stackId="a" fill="#f59e0b" radius={[4, 4, 0, 0]} />
              </BarChart>
            </ResponsiveContainer>
          </div>
        </div>

        <div className="glass-panel p-5">
          <h3 className="text-sm font-semibold text-white mb-1">Disk Footprint vs Peak RAM (MB — lower is better)</h3>
          <p className="text-xs text-slate-400 mb-4">Table data, secondary indexes on disk, and peak measured memory usage</p>
          <div className="h-72">
            <ResponsiveContainer width="100%" height="100%">
              <BarChart data={storageChartData} margin={{ top: 10, right: 16, left: 0, bottom: 5 }}>
                <CartesianGrid strokeDasharray="3 3" stroke="#1e293b" />
                <XAxis dataKey="name" stroke="#94a3b8" fontSize={12} />
                <YAxis stroke="#94a3b8" fontSize={12} unit="MB" />
                <Tooltip contentStyle={{ backgroundColor: '#0f172a', border: '1px solid #334155', borderRadius: 8 }} />
                <Legend />
                <Bar dataKey="dataMb" name="Data Disk (MB)" stackId="disk" fill="#38bdf8" />
                <Bar dataKey="indexMb" name="Index Disk (MB)" stackId="disk" fill="#ec4899" radius={[4, 4, 0, 0]} />
                <Bar dataKey="peakRamMb" name="Peak RAM (MB)" fill="#10b981" radius={[4, 4, 0, 0]} />
              </BarChart>
            </ResponsiveContainer>
          </div>
        </div>
      </div>

      {/* Charts Row 2: Q1-Q9 Latency Comparison */}
      <div className="glass-panel p-5">
        <div className="flex flex-wrap items-center justify-between gap-3 mb-4">
          <div>
            <h3 className="text-sm font-semibold text-white">Query Latency Arena: Q1–Q9 (ms — lower is better)</h3>
            <p className="text-xs text-slate-400">Toggle between Warm p50, Warm p95, and Cold cache runs or logarithmic scale</p>
          </div>
          <div className="flex items-center gap-2 text-xs">
            <div className="flex rounded-lg bg-slate-950 p-0.5 border border-slate-800">
              {(['warmP50Ms', 'warmP95Ms', 'coldMs'] as MetricMode[]).map((m) => (
                <button
                  key={m}
                  onClick={() => setMetricMode(m)}
                  className={`px-2.5 py-1 rounded-md font-mono transition ${
                    metricMode === m ? 'bg-indigo-600 text-white' : 'text-slate-400 hover:text-white'
                  }`}
                >
                  {m === 'warmP50Ms' ? 'Warm p50' : m === 'warmP95Ms' ? 'Warm p95' : 'Cold'}
                </button>
              ))}
            </div>
            <button
              onClick={() => setLogScale((v) => !v)}
              className={`px-2.5 py-1.5 rounded-lg font-mono border transition ${
                logScale
                  ? 'bg-amber-500/20 border-amber-500/40 text-amber-200'
                  : 'bg-slate-950 border-slate-800 text-slate-400 hover:text-white'
              }`}
            >
              Scale: {logScale ? 'Log' : 'Linear'}
            </button>
          </div>
        </div>

        <div className="h-80">
          <ResponsiveContainer width="100%" height="100%">
            <BarChart data={latencyChartData} margin={{ top: 10, right: 16, left: 4, bottom: 5 }}>
              <CartesianGrid strokeDasharray="3 3" stroke="#1e293b" />
              <XAxis dataKey="query" stroke="#94a3b8" fontSize={12} />
              <YAxis
                stroke="#94a3b8"
                fontSize={12}
                scale={logScale ? 'log' : 'auto'}
                domain={logScale ? [0.5, 'auto'] : [0, 'auto']}
                unit="ms"
              />
              <Tooltip contentStyle={{ backgroundColor: '#0f172a', border: '1px solid #334155', borderRadius: 8 }} />
              <Legend />
              {okEngines.map((e) => (
                <Bar
                  key={e.engineId}
                  dataKey={e.engineId}
                  name={e.engineId}
                  fill={ENGINE_COLORS[e.engineId] || '#94a3b8'}
                  radius={[3, 3, 0, 0]}
                />
              ))}
            </BarChart>
          </ResponsiveContainer>
        </div>
      </div>

      {/* Detailed Heatmap Table */}
      <div className="glass-panel overflow-hidden">
        <div className="p-4 border-b border-slate-800">
          <h3 className="text-sm font-semibold text-white">Query Latency Heatmap &amp; Match Count Verification</h3>
          <p className="text-xs text-slate-400">
            Green = fastest per query · Note match count differences between exact substring engines (ILIKE / wildcard) vs token-based BM25
          </p>
        </div>
        <div className="overflow-x-auto">
          <table className="w-full text-xs text-left border-collapse">
            <thead>
              <tr className="bg-slate-900 border-b border-slate-800 text-slate-400 font-mono">
                <th className="py-2.5 px-3">Query</th>
                <th className="py-2.5 px-3">Scenario</th>
                {suite.engines.map((e) => (
                  <th key={e.engineId} className="py-2.5 px-3 text-right">
                    <div>{e.engineId}</div>
                    <div className="text-[10px] font-normal text-slate-500">{e.status}</div>
                  </th>
                ))}
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-800/70">
              {queryIds.map((qid) => {
                const sampleQ = okEngines[0]?.queries.find((q) => q.queryId === qid);
                const vals = okEngines
                  .map((e) => e.queries.find((q) => q.queryId === qid))
                  .filter((q) => q && q.supported)
                  .map((q) => q![metricMode]);
                const minV = Math.min(...vals);
                const maxV = Math.max(...vals);

                return (
                  <tr key={qid} className="hover:bg-slate-800/30">
                    <td className="py-2.5 px-3 font-mono font-bold text-indigo-300">{qid}</td>
                    <td className="py-2.5 px-3">
                      <div className="font-medium text-slate-200">{sampleQ?.name}</div>
                      <div className="text-[11px] text-slate-500">{sampleQ?.description}</div>
                    </td>
                    {suite.engines.map((e) => {
                      if (e.status !== 'SUCCESS') {
                        return (
                          <td key={e.engineId} className="py-2.5 px-3 text-right font-mono text-rose-400/70">
                            {e.status}
                          </td>
                        );
                      }
                      const q = e.queries.find((x) => x.queryId === qid);
                      if (!q || !q.supported) {
                        return (
                          <td key={e.engineId} className="py-2.5 px-3 text-right font-mono text-slate-500" title={q?.notes || ''}>
                            N/A
                          </td>
                        );
                      }
                      const v = q[metricMode];
                      return (
                        <td key={e.engineId} className="py-2.5 px-3 text-right font-mono">
                          <span className={`inline-block px-2 py-0.5 rounded ${heatColor(v, minV, maxV)}`}>
                            {v.toFixed(1)} ms
                          </span>
                          <div className="text-[10px] text-slate-500 mt-0.5">
                            {q.matchedRows >= 0 ? `${q.matchedRows.toLocaleString()}${q.exactTotal ? '' : '+'}` : ''}
                          </div>
                        </td>
                      );
                    })}
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      </div>

      {/* Full Engine Summary Table */}
      <div className="glass-panel overflow-hidden">
        <div className="p-4 border-b border-slate-800">
          <h3 className="text-sm font-semibold text-white">Engine Ingestion, Storage &amp; Resource Summary</h3>
        </div>
        <div className="overflow-x-auto">
          <table className="w-full text-xs text-left font-mono">
            <thead>
              <tr className="bg-slate-900 border-b border-slate-800 text-slate-400">
                <th className="py-2.5 px-3">Engine</th>
                <th className="py-2.5 px-3">Architecture</th>
                <th className="py-2.5 px-3">Status</th>
                <th className="py-2.5 px-3 text-right">Bulk Load</th>
                <th className="py-2.5 px-3 text-right">Throughput</th>
                <th className="py-2.5 px-3 text-right">Index Build</th>
                <th className="py-2.5 px-3 text-right">Total Ready</th>
                <th className="py-2.5 px-3 text-right">Disk (MB)</th>
                <th className="py-2.5 px-3 text-right">Peak RAM (MB)</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-800/70">
              {suite.engines.map((e) => (
                <tr key={e.engineId} className="hover:bg-slate-800/30">
                  <td className="py-2.5 px-3 font-sans font-semibold text-white">{e.engineName}</td>
                  <td className="py-2.5 px-3 font-sans text-slate-400">{e.category}</td>
                  <td className="py-2.5 px-3">
                    <span
                      className={`px-2 py-0.5 rounded-full text-[10px] ${
                        e.status === 'SUCCESS'
                          ? 'bg-emerald-500/15 text-emerald-300'
                          : 'bg-rose-500/15 text-rose-300'
                      }`}
                    >
                      {e.status}
                    </span>
                    {e.errorMessage && <div className="text-[10px] text-rose-400 mt-0.5 max-w-[200px] truncate" title={e.errorMessage}>{e.errorMessage}</div>}
                  </td>
                  <td className="py-2.5 px-3 text-right">{(e.loadTimeMs / 1000).toFixed(2)}s</td>
                  <td className="py-2.5 px-3 text-right text-indigo-300">{Math.round(e.loadRowsPerSec).toLocaleString()} r/s</td>
                  <td className="py-2.5 px-3 text-right text-amber-300">{(e.indexBuildTimeMs / 1000).toFixed(2)}s</td>
                  <td className="py-2.5 px-3 text-right font-bold text-white">{(e.totalReadyTimeMs / 1000).toFixed(2)}s</td>
                  <td className="py-2.5 px-3 text-right text-sky-300">{e.totalDiskMb.toFixed(1)}</td>
                  <td className="py-2.5 px-3 text-right text-emerald-300">{e.peakContainerRamMb.toFixed(1)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
}

import { useEffect, useMemo, useState } from 'react';
import {
  Bar,
  BarChart,
  CartesianGrid,
  Legend,
  PolarAngleAxis,
  PolarGrid,
  PolarRadiusAxis,
  Radar,
  RadarChart,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { Award, Briefcase, Cpu, HardDrive, Play, RefreshCw, Sliders, Terminal, Timer, Zap } from 'lucide-react';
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
type ViewMode = 'business' | 'technical';

export function BenchmarkTab({ engines }: Props) {
  const [suite, setSuite] = useState<BenchmarkSuiteResult | null>(null);
  const [allRuns, setAllRuns] = useState<BenchmarkSuiteResult[]>([]);
  const [loading, setLoading] = useState(true);
  const [viewMode, setViewMode] = useState<ViewMode>('business');
  const [projectedMillions, setProjectedMillions] = useState<number>(20);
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

  const winners = useMemo(() => {
    if (okEngines.length === 0) return null;
    const fastestReady = [...okEngines].sort((a, b) => a.totalReadyTimeMs - b.totalReadyTimeMs)[0];
    const smallestDisk = [...okEngines].sort((a, b) => a.totalDiskMb - b.totalDiskMb)[0];
    const q4Winner = [...okEngines]
      .map((e) => ({ e, q: e.queries.find((x) => x.queryId === 'Q4' && x.supported) }))
      .filter((x) => x.q)
      .sort((a, b) => a.q!.warmP50Ms - b.q!.warmP50Ms)[0];
    const q8Winner = [...okEngines]
      .map((e) => ({ e, q: e.queries.find((x) => x.queryId === 'Q8' && x.supported) }))
      .filter((x) => x.q)
      .sort((a, b) => a.q!.coldMs - b.q!.coldMs)[0];
    return { fastestReady, smallestDisk, q4Winner, q8Winner };
  }, [okEngines]);

  // Business Radar Scorecard (0-100 per dimension)
  const { radarData, scorecard } = useMemo(() => {
    if (okEngines.length === 0) return { radarData: [], scorecard: [] };

    const invScore = (val: number | undefined, best: number, worst: number) => {
      if (val === undefined) return 0;
      if (worst <= best) return 100;
      const ratio = (Math.log1p(val) - Math.log1p(best)) / (Math.log1p(worst) - Math.log1p(best));
      return Math.max(15, Math.min(100, Math.round(100 - ratio * 80)));
    };

    const bestReady = Math.min(...okEngines.map((e) => e.totalReadyTimeMs));
    const worstReady = Math.max(...okEngines.map((e) => e.totalReadyTimeMs));
    const bestDisk = Math.min(...okEngines.map((e) => e.totalDiskMb));
    const worstDisk = Math.max(...okEngines.map((e) => e.totalDiskMb));
    const bestRam = Math.min(...okEngines.map((e) => e.peakContainerRamMb || 9999));
    const worstRam = Math.max(...okEngines.map((e) => e.peakContainerRamMb || 1));

    const q4s = okEngines.map((e) => e.queries.find((q) => q.queryId === 'Q4' && q.supported)?.warmP50Ms).filter((v): v is number => v !== undefined);
    const q8s = okEngines.map((e) => e.queries.find((q) => q.queryId === 'Q8' && q.supported)?.coldMs).filter((v): v is number => v !== undefined);

    const scored = okEngines.map((e) => {
      const sFilter = invScore(e.queries.find((q) => q.queryId === 'Q4' && q.supported)?.warmP50Ms, Math.min(...q4s), Math.max(...q4s));
      const q8Cold = e.queries.find((q) => q.queryId === 'Q8' && q.supported)?.coldMs;
      const sAnalytics = q8Cold !== undefined ? invScore(q8Cold, Math.min(...q8s), Math.max(...q8s)) : 0;
      const sReady = invScore(e.totalReadyTimeMs, bestReady, worstReady);
      const sDisk = invScore(e.totalDiskMb, bestDisk, worstDisk);
      const sRam = invScore(e.peakContainerRamMb, bestRam, worstRam);
      const overall = Math.round(sFilter * 0.25 + sAnalytics * 0.20 + sReady * 0.20 + sDisk * 0.22 + sRam * 0.13);
      return { engine: e, overall, sFilter, sAnalytics, sReady, sDisk, sRam };
    }).sort((a, b) => b.overall - a.overall);

    const dimensions = [
      { dim: 'Filtro 8 Cols', key: 'sFilter' as const },
      { dim: 'Analítica CPC/Vol', key: 'sAnalytics' as const },
      { dim: 'Carga Rápida', key: 'sReady' as const },
      { dim: 'Ahorro Disco', key: 'sDisk' as const },
      { dim: 'Eficiencia RAM', key: 'sRam' as const },
    ];

    const rData = dimensions.map((d) => {
      const point: Record<string, string | number> = { dimension: d.dim };
      for (const s of scored) {
        point[s.engine.engineId] = s[d.key];
      }
      return point;
    });

    return { radarData: rData, scorecard: scored };
  }, [okEngines]);

  // Scale Projection Chart (linear projection from measured rowCount to slider millions)
  const scaleProjectionData = useMemo(() => {
    if (!suite || okEngines.length === 0) return [];
    const factor = (projectedMillions * 1_000_000) / suite.rowCount;
    return okEngines
      .map((e) => ({
        name: e.engineId,
        diskGb: Number(((e.totalDiskMb * factor) / 1024).toFixed(2)),
        readyMin: Number(((e.totalReadyTimeMs * factor) / 60000).toFixed(2)),
      }))
      .sort((a, b) => a.diskGb - b.diskGb);
  }, [suite, okEngines, projectedMillions]);

  const readyChartData = useMemo(
    () =>
      okEngines.map((e) => ({
        name: e.engineId,
        loadSec: Number((e.loadTimeMs / 1000).toFixed(2)),
        indexSec: Number((e.indexBuildTimeMs / 1000).toFixed(2)),
      })),
    [okEngines]
  );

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

  const scorePill = (score: number) => {
    if (score === 0) return 'bg-rose-950/80 text-rose-300 border-rose-500/30';
    if (score >= 80) return 'bg-emerald-500/20 text-emerald-300 border-emerald-500/40';
    if (score >= 55) return 'bg-sky-500/20 text-sky-300 border-sky-500/40';
    if (score >= 35) return 'bg-amber-500/20 text-amber-300 border-amber-500/40';
    return 'bg-rose-500/20 text-rose-300 border-rose-500/40';
  };

  const perceptionBadge = (ms: number | undefined) => {
    if (ms === undefined) return { label: 'No soportado', cls: 'text-rose-400' };
    if (ms < 100) return { label: 'Instantáneo', cls: 'text-emerald-400' };
    if (ms < 300) return { label: 'Fluido', cls: 'text-amber-300' };
    return { label: 'Se nota espera', cls: 'text-rose-400' };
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
          Run <code className="text-indigo-300">./scripts/run-benchmarks.sh 2000000</code> from the repository root to run the isolated 6-engine benchmark suite.
        </p>
      </div>
    );
  }

  return (
    <div className="space-y-6">
      {/* Suite Header + Business/Technical Mode Switcher */}
      <div className="glass-panel p-4 flex flex-wrap items-center justify-between gap-4">
        <div>
          <div className="flex items-center gap-2">
            <h2 className="text-base font-bold text-white">Benchmark Colosseum Report</h2>
            <span className="font-mono text-xs px-2 py-0.5 rounded bg-indigo-500/20 text-indigo-300 border border-indigo-500/30">
              {suite.rowCount.toLocaleString()} filas · {suite.csvSizeMb} MB CSV
            </span>
          </div>
          <p className="text-xs text-slate-400 font-mono mt-0.5">
            {suite.hardware.os} · {suite.hardware.hostCpuCores} CPUs · Java {suite.hardware.javaVersion} · {suite.hardware.containerLimits}
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          {/* Executive vs Technical toggle */}
          <div className="flex rounded-xl bg-slate-950 p-1 border border-slate-800 text-xs">
            <button
              onClick={() => setViewMode('business')}
              className={`flex items-center gap-1.5 px-3 py-1.5 rounded-lg font-medium transition ${
                viewMode === 'business' ? 'bg-emerald-600 text-white shadow' : 'text-slate-400 hover:text-white'
              }`}
            >
              <Briefcase className="w-3.5 h-3.5" /> Vista Negocio
            </button>
            <button
              onClick={() => setViewMode('technical')}
              className={`flex items-center gap-1.5 px-3 py-1.5 rounded-lg font-medium transition ${
                viewMode === 'technical' ? 'bg-indigo-600 text-white shadow' : 'text-slate-400 hover:text-white'
              }`}
            >
              <Terminal className="w-3.5 h-3.5" /> Vista Técnica
            </button>
          </div>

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

      {/* Executive Winner Cards (always shown) */}
      {winners && (
        <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3">
          <div className="glass-panel p-4 border-amber-500/30 bg-gradient-to-br from-amber-500/10 to-transparent">
            <div className="text-[11px] uppercase tracking-wider text-amber-300 flex items-center gap-1.5">
              <Zap className="w-3.5 h-3.5" /> Datos Listos Más Rápido
            </div>
            <div className="mt-1.5 text-lg font-bold text-white">{winners.fastestReady.engineName}</div>
            <div className="text-xs font-mono text-amber-200 mt-0.5">
              {(winners.fastestReady.totalReadyTimeMs / 1000).toFixed(2)}s en cargar + indexar
            </div>
          </div>

          <div className="glass-panel p-4 border-sky-500/30 bg-gradient-to-br from-sky-500/10 to-transparent">
            <div className="text-[11px] uppercase tracking-wider text-sky-300 flex items-center gap-1.5">
              <HardDrive className="w-3.5 h-3.5" /> Menor Coste en Disco
            </div>
            <div className="mt-1.5 text-lg font-bold text-white">{winners.smallestDisk.engineName}</div>
            <div className="text-xs font-mono text-sky-200 mt-0.5">
              {winners.smallestDisk.totalDiskMb.toFixed(1)} MB (comprime {(suite.csvSizeMb / winners.smallestDisk.totalDiskMb).toFixed(1)}x el CSV)
            </div>
          </div>

          {winners.q4Winner && (
            <div className="glass-panel p-4 border-emerald-500/30 bg-gradient-to-br from-emerald-500/10 to-transparent">
              <div className="text-[11px] uppercase tracking-wider text-emerald-300 flex items-center gap-1.5">
                <Timer className="w-3.5 h-3.5" /> Más Rápido Filtrando 8 Cols
              </div>
              <div className="mt-1.5 text-lg font-bold text-white">{winners.q4Winner.e.engineName}</div>
              <div className="text-xs font-mono text-emerald-200 mt-0.5">
                {winners.q4Winner.q!.warmP50Ms.toFixed(1)} ms de espera (instantáneo)
              </div>
            </div>
          )}

          {winners.q8Winner && (
            <div className="glass-panel p-4 border-purple-500/30 bg-gradient-to-br from-purple-500/10 to-transparent">
              <div className="text-[11px] uppercase tracking-wider text-purple-300 flex items-center gap-1.5">
                <Cpu className="w-3.5 h-3.5" /> Mejor en Analítica (Frío)
              </div>
              <div className="mt-1.5 text-lg font-bold text-white">{winners.q8Winner.e.engineName}</div>
              <div className="text-xs font-mono text-purple-200 mt-0.5">
                {winners.q8Winner.q!.coldMs.toFixed(1)} ms en calcular CPC medio y volumen
              </div>
            </div>
          )}
        </div>
      )}

      {/* ==================== BUSINESS / EXECUTIVE VIEW ==================== */}
      {viewMode === 'business' && (
        <div className="space-y-6">
          {/* Row 1: Radar + Executive Scorecard */}
          <div className="grid grid-cols-1 lg:grid-cols-12 gap-6">
            <div className="lg:col-span-5 glass-panel p-5">
              <h3 className="text-sm font-semibold text-white mb-1">Radar Comparativo de Negocio (0–100)</h3>
              <p className="text-xs text-slate-400 mb-3">Cuanto más grande el área del polígono, más equilibrado es el motor</p>
              <div className="h-80">
                <ResponsiveContainer width="100%" height="100%">
                  <RadarChart data={radarData}>
                    <PolarGrid stroke="#334155" />
                    <PolarAngleAxis dataKey="dimension" stroke="#cbd5e1" fontSize={11} />
                    <PolarRadiusAxis angle={30} domain={[0, 100]} stroke="#475569" fontSize={10} />
                    <Tooltip contentStyle={{ backgroundColor: '#0f172a', border: '1px solid #334155', borderRadius: 8 }} />
                    <Legend />
                    {okEngines.map((e) => (
                      <Radar
                        key={e.engineId}
                        name={e.engineId}
                        dataKey={e.engineId}
                        stroke={ENGINE_COLORS[e.engineId] || '#94a3b8'}
                        fill={ENGINE_COLORS[e.engineId] || '#94a3b8'}
                        fillOpacity={0.14}
                        strokeWidth={2}
                      />
                    ))}
                  </RadarChart>
                </ResponsiveContainer>
              </div>
            </div>

            <div className="lg:col-span-7 glass-panel p-5 flex flex-col justify-between">
              <div>
                <h3 className="text-sm font-semibold text-white mb-1">Semáforo Ejecutivo por Motor</h3>
                <p className="text-xs text-slate-400 mb-4">
                  Puntuación ponderada en lenguaje claro: experiencia de usuario, coste de infraestructura y capacidad analítica
                </p>
                <div className="overflow-x-auto">
                  <table className="w-full text-xs text-left">
                    <thead>
                      <tr className="text-slate-400 border-b border-slate-800">
                        <th className="py-2 px-2">Ranking / Motor</th>
                        <th className="py-2 px-2 text-center">Global</th>
                        <th className="py-2 px-2 text-center">Espera 8 Cols</th>
                        <th className="py-2 px-2 text-center">Analítica</th>
                        <th className="py-2 px-2 text-center">Ahorro Disco</th>
                        <th className="py-2 px-2 text-center">Carga Rápida</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-slate-800/70">
                      {scorecard.map((s, idx) => {
                        const q4ms = s.engine.queries.find((q) => q.queryId === 'Q4' && q.supported)?.warmP50Ms;
                        const ux = perceptionBadge(q4ms);
                        return (
                          <tr key={s.engine.engineId} className="hover:bg-slate-800/40">
                            <td className="py-2.5 px-2">
                              <div className="font-semibold text-white">
                                #{idx + 1} {s.engine.engineName}
                              </div>
                              <div className={`text-[11px] ${ux.cls}`}>
                                UX: {ux.label} ({q4ms !== undefined ? `${q4ms.toFixed(0)} ms` : 'N/A'})
                              </div>
                            </td>
                            <td className="py-2.5 px-2 text-center font-mono">
                              <span className={`px-2.5 py-1 rounded-full border font-bold ${scorePill(s.overall)}`}>
                                {s.overall}/100
                              </span>
                            </td>
                            <td className="py-2.5 px-2 text-center font-mono">
                              <span className={`px-2 py-0.5 rounded border ${scorePill(s.sFilter)}`}>{s.sFilter}</span>
                            </td>
                            <td className="py-2.5 px-2 text-center font-mono">
                              <span className={`px-2 py-0.5 rounded border ${scorePill(s.sAnalytics)}`}>
                                {s.sAnalytics === 0 ? 'N/A' : s.sAnalytics}
                              </span>
                            </td>
                            <td className="py-2.5 px-2 text-center font-mono">
                              <span className={`px-2 py-0.5 rounded border ${scorePill(s.sDisk)}`}>{s.sDisk}</span>
                            </td>
                            <td className="py-2.5 px-2 text-center font-mono">
                              <span className={`px-2 py-0.5 rounded border ${scorePill(s.sReady)}`}>{s.sReady}</span>
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              </div>
              <div className="mt-4 pt-3 border-t border-slate-800 text-[11px] text-slate-400">
                Verde (≥80): Excelente · Azul (55–79): Bueno · Ámbar (35–54): Aceptable · Rojo (&lt;35 / N/A): Cuello de botella o sin soporte
              </div>
            </div>
          </div>

          {/* Row 2: Interactive Scale Cost Projector */}
          <div className="glass-panel p-5 space-y-4">
            <div className="flex flex-wrap items-center justify-between gap-4">
              <div>
                <h3 className="text-sm font-semibold text-white flex items-center gap-2">
                  <Sliders className="w-4 h-4 text-emerald-400" />
                  Simulador de Crecimiento de Negocio: ¿Qué pasa cuando lleguemos a {projectedMillions} millones de filas?
                </h3>
                <p className="text-xs text-slate-400">
                  Mueve el deslizador para proyectar el espacio en disco necesario (GB) y tiempo de preparación (minutos) a partir de los datos reales medidos
                </p>
              </div>
              <div className="flex items-center gap-3 bg-slate-950 px-4 py-2 rounded-xl border border-slate-800">
                <span className="text-xs text-slate-400">Volumen:</span>
                <input
                  type="range"
                  min={2}
                  max={100}
                  step={2}
                  value={projectedMillions}
                  onChange={(e) => setProjectedMillions(Number(e.target.value))}
                  className="w-40 accent-emerald-500"
                />
                <span className="font-mono text-sm font-bold text-emerald-300 w-20 text-right">{projectedMillions}M filas</span>
              </div>
            </div>

            <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
              <div className="h-64">
                <div className="text-xs text-slate-300 font-medium mb-2">Disco Proyectado para {projectedMillions}M filas (GB — menor coste nube)</div>
                <ResponsiveContainer width="100%" height="100%">
                  <BarChart data={scaleProjectionData} layout="vertical" margin={{ top: 4, right: 28, left: 20, bottom: 4 }}>
                    <CartesianGrid strokeDasharray="3 3" stroke="#1e293b" />
                    <XAxis type="number" stroke="#94a3b8" fontSize={11} unit=" GB" />
                    <YAxis type="category" dataKey="name" stroke="#cbd5e1" fontSize={12} width={88} />
                    <Tooltip contentStyle={{ backgroundColor: '#0f172a', border: '1px solid #334155', borderRadius: 8 }} />
                    <Bar dataKey="diskGb" name="Disco proyectado (GB)" fill="#38bdf8" radius={[0, 4, 4, 0]} />
                  </BarChart>
                </ResponsiveContainer>
              </div>

              <div className="h-64">
                <div className="text-xs text-slate-300 font-medium mb-2">Tiempo Proyectado de Carga + Indexado (minutos)</div>
                <ResponsiveContainer width="100%" height="100%">
                  <BarChart data={scaleProjectionData} layout="vertical" margin={{ top: 4, right: 28, left: 20, bottom: 4 }}>
                    <CartesianGrid strokeDasharray="3 3" stroke="#1e293b" />
                    <XAxis type="number" stroke="#94a3b8" fontSize={11} unit=" min" />
                    <YAxis type="category" dataKey="name" stroke="#cbd5e1" fontSize={12} width={88} />
                    <Tooltip contentStyle={{ backgroundColor: '#0f172a', border: '1px solid #334155', borderRadius: 8 }} />
                    <Bar dataKey="readyMin" name="Tiempo preparación (min)" fill="#f59e0b" radius={[0, 4, 4, 0]} />
                  </BarChart>
                </ResponsiveContainer>
              </div>
            </div>
          </div>

          {/* Row 3: Plain-Language Decision Guide */}
          <div className="grid grid-cols-1 md:grid-cols-3 gap-4">
            <div className="glass-panel p-4 border-purple-500/30">
              <div className="text-xs font-bold uppercase tracking-wider text-purple-300">Mejor Opción "Todo en Uno"</div>
              <div className="text-base font-bold text-white mt-1">PostgreSQL + ParadeDB</div>
              <p className="text-xs text-slate-400 mt-1.5 leading-relaxed">
                Mantiene una sola base de datos PostgreSQL (cero complejidad extra de sincronización), consume menos de 1 GB de RAM y ofrece respuestas instantáneas (~22–39 ms) incluso filtrando las 8 columnas a la vez.
              </p>
            </div>
            <div className="glass-panel p-4 border-amber-500/30">
              <div className="text-xs font-bold uppercase tracking-wider text-amber-300">Mejor para Escala Masiva (&gt;50M filas)</div>
              <div className="text-base font-bold text-white mt-1">ClickHouse</div>
              <p className="text-xs text-slate-400 mt-1.5 leading-relaxed">
                Reduce el almacenamiento en disco más de 20 veces frente a Postgres clásico y 70 veces frente a Meilisearch. Ideal cuando el histórico crece a cientos de millones de filas y hay mucha analítica.
              </p>
            </div>
            <div className="glass-panel p-4 border-sky-500/30">
              <div className="text-xs font-bold uppercase tracking-wider text-sky-300">Mejor Coste Mínimo (Sin Servidor)</div>
              <div className="text-base font-bold text-white mt-1">DuckDB + Parquet</div>
              <p className="text-xs text-slate-400 mt-1.5 leading-relaxed">
                Si cada campaña o estudio de cliente se analiza de forma independiente, guardar ficheros Parquet en S3 y consultarlos con DuckDB elimina servidores dedicados con latencias fluidas (~200 ms).
              </p>
            </div>
          </div>
        </div>
      )}

      {/* ==================== TECHNICAL VIEW ==================== */}
      {viewMode === 'technical' && (
        <div className="space-y-6">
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
                    <Bar dataKey="loadSec" name="Bulk Load (s)" stackId="a" fill="#6366f1" />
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

          <div className="glass-panel overflow-hidden">
            <div className="p-4 border-b border-slate-800">
              <h3 className="text-sm font-semibold text-white">Query Latency Heatmap &amp; Match Count Verification</h3>
              <p className="text-xs text-slate-400">
                Green = fastest per query · Match counts shown underneath each latency for semantic verification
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
      )}
    </div>
  );
}

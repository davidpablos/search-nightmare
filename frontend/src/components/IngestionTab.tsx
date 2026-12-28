import { useEffect, useRef, useState } from 'react';
import {
  Activity,
  AlertTriangle,
  ArrowRight,
  CheckCircle2,
  Cpu,
  Database,
  Layers,
  Play,
  Trash2,
  Zap,
} from 'lucide-react';
import { api } from '../api';
import type { EngineStatus, IngestionJobRequest, IngestionStatus, JobSnapshot } from '../types';

interface Props {
  engines: EngineStatus[];
  onDataChanged: () => void;
}

export function IngestionTab({ engines, onDataChanged }: Props) {
  const onlineEngines = engines.filter((e) => e.available);
  const [status, setStatus] = useState<IngestionStatus | null>(null);
  const [jobs, setJobs] = useState<JobSnapshot[]>([]);
  const [activeJob, setActiveJob] = useState<JobSnapshot | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const esRef = useRef<EventSource | null>(null);

  const [form, setForm] = useState<IngestionJobRequest>({
    analysisId: 101,
    preset: 'ecommerce',
    customSeeds: [],
    totalSeeds: 1200,
    variantsPerSeed: 40,
    batchSize: 100,
    workerConcurrency: 8,
    maxApiQps: 120,
    simulatedLatencyMs: 35,
    rateLimit429Pct: 8,
    useCache: true,
    buildIndexesAfterLoad: true,
    targetEngines: ['postgres'],
  });
  const [customSeedsText, setCustomSeedsText] = useState('');

  useEffect(() => {
    if (onlineEngines.length > 0 && !form.targetEngines.some((id) => onlineEngines.some((e) => e.id === id))) {
      setForm((f) => ({ ...f, targetEngines: [onlineEngines[0].id] }));
    }
  }, [onlineEngines]);

  const loadInitial = async () => {
    try {
      const [st, j] = await Promise.all([api.getIngestionStatus(), api.listJobs()]);
      setStatus(st);
      setJobs(j);
      if (j.length > 0 && !activeJob) setActiveJob(j[0]);
    } catch {
      // handled at app level
    }
  };

  useEffect(() => {
    loadInitial();
    return () => esRef.current?.close();
  }, []);

  const toggleTargetEngine = (id: string) => {
    setForm((prev) => {
      const exists = prev.targetEngines.includes(id);
      const next = exists ? prev.targetEngines.filter((x) => x !== id) : [...prev.targetEngines, id];
      return { ...prev, targetEngines: next };
    });
  };

  const launchJob = async () => {
    if (form.targetEngines.length === 0) {
      setError('Select at least one online target engine.');
      return;
    }
    setSubmitting(true);
    setError(null);
    try {
      const customSeeds = customSeedsText
        .split('\n')
        .map((s) => s.trim())
        .filter(Boolean);
      const snap = await api.startJob({ ...form, customSeeds });
      setActiveJob(snap);
      setJobs((prev) => [snap, ...prev]);

      esRef.current?.close();
      esRef.current = api.subscribeJobEvents(
        snap.jobId,
        (updated) => {
          setActiveJob(updated);
          setJobs((prev) => prev.map((x) => (x.jobId === updated.jobId ? updated : x)));
        },
        () => {
          loadInitial();
          onDataChanged();
        }
      );
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to start job');
    } finally {
      setSubmitting(false);
    }
  };

  const handleClearCache = async () => {
    await api.clearCache();
    loadInitial();
  };

  const expectedRows =
    (customSeedsText.trim()
      ? customSeedsText.split('\n').filter((s) => s.trim()).length
      : form.totalSeeds) * form.variantsPerSeed;

  return (
    <div className="space-y-6">
      {/* Architecture Pipeline Ribbon */}
      <div className="glass-panel p-5">
        <div className="flex flex-wrap items-center justify-between gap-2 mb-4">
          <div>
            <h2 className="text-base font-bold text-white flex items-center gap-2">
              <Activity className="w-4 h-4 text-indigo-400" />
              Production-Grade Ingestion Pipeline
            </h2>
            <p className="text-xs text-slate-400">
              Seed Deduplication &amp; 30-Day Cache → RabbitMQ Batching (≤100 seeds/msg) + DLQ → Java 21 Virtual Threads + Token Bucket + 429 Backoff → Micro-Batch Native Bulk Copy
            </p>
          </div>
          <div className="flex items-center gap-2 text-xs font-mono">
            <span className="px-2.5 py-1 rounded-lg bg-slate-950 border border-slate-800 text-slate-300">
              Cache: <strong className="text-emerald-300">{status?.cacheEntries.toLocaleString() ?? 0}</strong> seeds
            </span>
            <button
              onClick={handleClearCache}
              className="flex items-center gap-1 px-2.5 py-1 rounded-lg bg-slate-900 border border-slate-700 text-slate-400 hover:text-rose-300 transition"
            >
              <Trash2 className="w-3.5 h-3.5" /> Clear Cache
            </button>
          </div>
        </div>

        <div className="grid grid-cols-2 md:grid-cols-6 gap-2 items-center text-xs">
          {[
            { title: '1. Seed Splitter', metric: activeJob ? `${activeJob.uniqueSeeds} unique` : 'Dedupes input', active: activeJob?.status === 'SPLITTING' },
            { title: '2. 30d Cache', metric: activeJob ? `${activeJob.cacheHitSeeds} hits saved` : '0 API calls', active: (activeJob?.cacheHitSeeds ?? 0) > 0 },
            { title: '3. RabbitMQ', metric: activeJob ? `${activeJob.completedBatches}/${activeJob.totalBatches} msgs` : status?.rabbitmqAvailable ? 'AMQP Ready' : 'Fallback Queue', active: activeJob?.status === 'INGESTING' },
            { title: '4. Mock Ads API', metric: activeJob ? `${activeJob.apiCallsMade} calls · ${activeJob.retried429Count} 429s` : '≤100 seeds/call', active: activeJob?.status === 'INGESTING' },
            { title: '5. Bulk Flusher', metric: activeJob ? `${activeJob.flushCount} flushes · ${activeJob.rowsIngested.toLocaleString()} rows` : '15k row chunks', active: activeJob?.status === 'INGESTING' },
            { title: '6. Deferred Index', metric: activeJob ? `${activeJob.indexBuildDurationMs} ms` : 'GIN / MergeTree', active: activeJob?.status === 'INDEXING' },
          ].map((stage, idx) => (
            <div
              key={stage.title}
              className={`p-3 rounded-lg border relative ${
                stage.active
                  ? 'bg-indigo-500/15 border-indigo-400/60 shadow-sm shadow-indigo-500/20'
                  : 'bg-slate-950/70 border-slate-800'
              }`}
            >
              <div className="font-semibold text-slate-200 flex items-center justify-between">
                <span>{stage.title}</span>
                {idx < 5 && <ArrowRight className="w-3 h-3 text-slate-600 hidden md:block" />}
              </div>
              <div className="mt-1 font-mono text-[11px] text-indigo-300 truncate">{stage.metric}</div>
            </div>
          ))}
        </div>
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-12 gap-6">
        {/* Left: Job Launcher Form */}
        <div className="lg:col-span-5 glass-panel p-5 space-y-4">
          <h3 className="text-sm font-semibold text-white flex items-center gap-2">
            <Cpu className="w-4 h-4 text-indigo-400" /> Configure &amp; Launch Ingestion Job
          </h3>

          <div className="grid grid-cols-2 gap-3 text-xs">
            <div>
              <label className="block text-slate-400 mb-1">Analysis Partition ID</label>
              <input
                type="number"
                value={form.analysisId}
                onChange={(e) => setForm({ ...form, analysisId: Number(e.target.value) })}
                className="w-full px-3 py-1.5 rounded-lg bg-slate-950 border border-slate-800 text-white font-mono"
              />
            </div>
            <div>
              <label className="block text-slate-400 mb-1">Seed Preset</label>
              <select
                value={form.preset}
                onChange={(e) => setForm({ ...form, preset: e.target.value })}
                className="w-full px-3 py-1.5 rounded-lg bg-slate-950 border border-slate-800 text-white"
              >
                <option value="all">All Marketing Verticals</option>
                <option value="ecommerce">E-Commerce &amp; Tech</option>
                <option value="travel">Travel &amp; Hotels</option>
                <option value="finance">Finance &amp; Insurance</option>
              </select>
            </div>
            <div>
              <label className="block text-slate-400 mb-1">Seed Keywords Count</label>
              <input
                type="number"
                min={10}
                max={200000}
                value={form.totalSeeds}
                onChange={(e) => setForm({ ...form, totalSeeds: Number(e.target.value) })}
                className="w-full px-3 py-1.5 rounded-lg bg-slate-950 border border-slate-800 text-white font-mono"
              />
            </div>
            <div>
              <label className="block text-slate-400 mb-1">Combinatorial Variants / Seed</label>
              <input
                type="number"
                min={1}
                max={500}
                value={form.variantsPerSeed}
                onChange={(e) => setForm({ ...form, variantsPerSeed: Number(e.target.value) })}
                className="w-full px-3 py-1.5 rounded-lg bg-slate-950 border border-slate-800 text-white font-mono"
              />
            </div>
            <div>
              <label className="block text-slate-400 mb-1">Batch Size (API max = 100)</label>
              <input
                type="number"
                min={10}
                max={100}
                value={form.batchSize}
                onChange={(e) => setForm({ ...form, batchSize: Number(e.target.value) })}
                className="w-full px-3 py-1.5 rounded-lg bg-slate-950 border border-slate-800 text-white font-mono"
              />
            </div>
            <div>
              <label className="block text-slate-400 mb-1">Virtual Thread Workers</label>
              <input
                type="number"
                min={1}
                max={32}
                value={form.workerConcurrency}
                onChange={(e) => setForm({ ...form, workerConcurrency: Number(e.target.value) })}
                className="w-full px-3 py-1.5 rounded-lg bg-slate-950 border border-slate-800 text-white font-mono"
              />
            </div>
            <div>
              <label className="block text-slate-400 mb-1">Mock API Latency (ms)</label>
              <input
                type="number"
                min={0}
                max={1000}
                value={form.simulatedLatencyMs}
                onChange={(e) => setForm({ ...form, simulatedLatencyMs: Number(e.target.value) })}
                className="w-full px-3 py-1.5 rounded-lg bg-slate-950 border border-slate-800 text-white font-mono"
              />
            </div>
            <div>
              <label className="block text-slate-400 mb-1">Simulated HTTP 429 (%)</label>
              <input
                type="number"
                min={0}
                max={50}
                value={form.rateLimit429Pct}
                onChange={(e) => setForm({ ...form, rateLimit429Pct: Number(e.target.value) })}
                className="w-full px-3 py-1.5 rounded-lg bg-slate-950 border border-slate-800 text-white font-mono"
              />
            </div>
          </div>

          <div className="text-xs">
            <label className="block text-slate-400 mb-1">Custom Seed List (optional, 1 per line — overrides preset)</label>
            <textarea
              rows={2}
              value={customSeedsText}
              onChange={(e) => setCustomSeedsText(e.target.value)}
              placeholder="zapatillas running nike&#10;portatil gaming asus&#10;hotel todo incluido madrid"
              className="w-full px-3 py-2 rounded-lg bg-slate-950 border border-slate-800 text-slate-200 font-mono text-xs"
            />
          </div>

          <div className="space-y-2">
            <div className="text-xs text-slate-400">Target Storage Engine(s) — fan-out supported:</div>
            <div className="flex flex-wrap gap-2">
              {engines.map((eng) => {
                const selected = form.targetEngines.includes(eng.id);
                return (
                  <button
                    key={eng.id}
                    type="button"
                    disabled={!eng.available}
                    onClick={() => toggleTargetEngine(eng.id)}
                    className={`px-2.5 py-1 rounded-lg text-xs border transition ${
                      selected
                        ? 'bg-indigo-600/30 border-indigo-400 text-white'
                        : eng.available
                        ? 'bg-slate-950 border-slate-800 text-slate-400 hover:border-slate-600'
                        : 'bg-slate-950/30 border-slate-800/50 text-slate-600 cursor-not-allowed'
                    }`}
                  >
                    {eng.id}
                  </button>
                );
              })}
            </div>
          </div>

          <div className="flex flex-wrap gap-4 text-xs text-slate-300 pt-1">
            <label className="flex items-center gap-2 cursor-pointer">
              <input
                type="checkbox"
                checked={form.useCache}
                onChange={(e) => setForm({ ...form, useCache: e.target.checked })}
              />
              Enable 30-day deduplication cache
            </label>
            <label className="flex items-center gap-2 cursor-pointer">
              <input
                type="checkbox"
                checked={form.buildIndexesAfterLoad}
                onChange={(e) => setForm({ ...form, buildIndexesAfterLoad: e.target.checked })}
              />
              Build/refresh indexes after load
            </label>
          </div>

          {error && <div className="text-xs text-rose-300 bg-rose-500/10 border border-rose-500/30 rounded-lg p-2.5">{error}</div>}

          <button
            onClick={launchJob}
            disabled={submitting || onlineEngines.length === 0}
            className="w-full py-2.5 px-4 rounded-xl bg-indigo-600 hover:bg-indigo-500 disabled:opacity-40 text-white font-semibold text-sm flex items-center justify-center gap-2 shadow-lg shadow-indigo-600/20 transition"
          >
            <Play className="w-4 h-4" />
            Launch Pipeline (~{expectedRows.toLocaleString()} combinatorial rows)
          </button>
        </div>

        {/* Right: Live SSE Telemetry Monitor */}
        <div className="lg:col-span-7 space-y-4">
          {activeJob ? (
            <div className="glass-panel p-5 space-y-4">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <div className="flex items-center gap-2">
                    <span className="font-mono text-sm font-bold text-white">{activeJob.jobId}</span>
                    <span
                      className={`text-[11px] font-mono px-2 py-0.5 rounded-full font-semibold ${
                        activeJob.status === 'COMPLETED'
                          ? 'bg-emerald-500/15 text-emerald-300 border border-emerald-500/30'
                          : activeJob.status === 'FAILED'
                          ? 'bg-rose-500/15 text-rose-300 border border-rose-500/30'
                          : 'bg-indigo-500/20 text-indigo-300 border border-indigo-500/40 animate-pulse'
                      }`}
                    >
                      {activeJob.status}
                    </span>
                    <span className="text-xs text-slate-400 font-mono">via {activeJob.transportMode}</span>
                  </div>
                </div>
                <div className="text-right font-mono">
                  <span className="text-xl font-bold text-emerald-300">{activeJob.currentRowsPerSec.toLocaleString()}</span>
                  <span className="text-xs text-slate-400 ml-1">rows/s</span>
                </div>
              </div>

              {/* Progress Bar */}
              <div className="space-y-1">
                <div className="flex justify-between text-xs font-mono text-slate-400">
                  <span>Progress</span>
                  <span>{activeJob.progressPct.toFixed(1)}%</span>
                </div>
                <div className="w-full h-2.5 rounded-full bg-slate-950 overflow-hidden border border-slate-800">
                  <div
                    className={`h-full transition-all duration-300 ${
                      activeJob.status === 'FAILED' ? 'bg-rose-500' : 'bg-gradient-to-r from-indigo-500 to-emerald-400'
                    }`}
                    style={{ width: `${activeJob.progressPct}%` }}
                  />
                </div>
              </div>

              {/* KPI Grid */}
              <div className="grid grid-cols-2 sm:grid-cols-4 gap-3 font-mono">
                <div className="p-3 rounded-lg bg-slate-950/80 border border-slate-800">
                  <div className="text-[10px] text-slate-400 uppercase">Rows Ingested</div>
                  <div className="text-lg font-bold text-white mt-0.5">{activeJob.rowsIngested.toLocaleString()}</div>
                  <div className="text-[10px] text-emerald-400">{activeJob.rowsFromCache.toLocaleString()} from cache</div>
                </div>
                <div className="p-3 rounded-lg bg-slate-950/80 border border-slate-800">
                  <div className="text-[10px] text-slate-400 uppercase">API Calls / 429s</div>
                  <div className="text-lg font-bold text-sky-300 mt-0.5">
                    {activeJob.apiCallsMade} <span className="text-amber-400 text-sm">/ {activeJob.retried429Count}</span>
                  </div>
                  <div className="text-[10px] text-slate-500">DLQ: {activeJob.dlqBatches} batches</div>
                </div>
                <div className="p-3 rounded-lg bg-slate-950/80 border border-slate-800">
                  <div className="text-[10px] text-slate-400 uppercase">DB Write Time</div>
                  <div className="text-lg font-bold text-indigo-300 mt-0.5">{activeJob.dbWriteDurationMs} ms</div>
                  <div className="text-[10px] text-slate-500">{activeJob.flushCount} bulk flushes</div>
                </div>
                <div className="p-3 rounded-lg bg-slate-950/80 border border-slate-800">
                  <div className="text-[10px] text-slate-400 uppercase">Total / Index</div>
                  <div className="text-lg font-bold text-purple-300 mt-0.5">
                    {(activeJob.totalDurationMs / 1000).toFixed(2)}s
                  </div>
                  <div className="text-[10px] text-slate-500">Index: {activeJob.indexBuildDurationMs} ms</div>
                </div>
              </div>

              {/* Event Log */}
              <div>
                <div className="text-xs font-semibold text-slate-400 mb-1.5">Live Pipeline Telemetry Log (SSE)</div>
                <div className="bg-slate-950 border border-slate-800 rounded-lg p-3 h-48 overflow-y-auto font-mono text-[11px] space-y-1 text-slate-300">
                  {activeJob.recentEvents.map((ev, i) => (
                    <div key={i} className={ev.includes('429') ? 'text-amber-300' : ev.includes('COMPLETED') ? 'text-emerald-300' : ''}>
                      {ev}
                    </div>
                  ))}
                </div>
              </div>
            </div>
          ) : (
            <div className="glass-panel p-10 text-center text-slate-400 space-y-2">
              <Layers className="w-8 h-8 mx-auto text-slate-600" />
              <div className="text-sm font-medium text-slate-300">No ingestion jobs launched in this session yet</div>
              <p className="text-xs text-slate-500">
                Launch a pipeline on the left to watch real-time RabbitMQ batching, 429 exponential backoff, 30-day cache savings, and bulk COPY writes over SSE.
              </p>
            </div>
          )}

          {/* Recent Jobs Table */}
          {jobs.length > 0 && (
            <div className="glass-panel p-4">
              <h4 className="text-xs font-semibold uppercase tracking-wider text-slate-400 mb-3">Session Job History</h4>
              <div className="overflow-x-auto">
                <table className="w-full text-xs text-left font-mono">
                  <thead className="text-slate-500 border-b border-slate-800">
                    <tr>
                      <th className="py-1.5 px-2">Job</th>
                      <th className="py-1.5 px-2">Engines</th>
                      <th className="py-1.5 px-2">Status</th>
                      <th className="py-1.5 px-2 text-right">Rows</th>
                      <th className="py-1.5 px-2 text-right">Cache Hits</th>
                      <th className="py-1.5 px-2 text-right">429 Retries</th>
                      <th className="py-1.5 px-2 text-right">Duration</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-800/60">
                    {jobs.map((j) => (
                      <tr
                        key={j.jobId}
                        onClick={() => setActiveJob(j)}
                        className="hover:bg-slate-800/50 cursor-pointer"
                      >
                        <td className="py-2 px-2 text-indigo-300">{j.jobId}</td>
                        <td className="py-2 px-2 text-slate-300">{j.targetEngines.join(', ')}</td>
                        <td className="py-2 px-2">
                          <span className="inline-flex items-center gap-1">
                            {j.status === 'COMPLETED' ? (
                              <CheckCircle2 className="w-3.5 h-3.5 text-emerald-400" />
                            ) : j.status === 'FAILED' ? (
                              <AlertTriangle className="w-3.5 h-3.5 text-rose-400" />
                            ) : (
                              <Zap className="w-3.5 h-3.5 text-amber-400 animate-pulse" />
                            )}
                            {j.status}
                          </span>
                        </td>
                        <td className="py-2 px-2 text-right text-white">{j.rowsIngested.toLocaleString()}</td>
                        <td className="py-2 px-2 text-right text-emerald-300">{j.cacheHitSeeds}</td>
                        <td className="py-2 px-2 text-right text-amber-300">{j.retried429Count}</td>
                        <td className="py-2 px-2 text-right text-slate-300">{(j.totalDurationMs / 1000).toFixed(2)}s</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}

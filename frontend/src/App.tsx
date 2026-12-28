import { useCallback, useEffect, useState } from 'react';
import { BarChart3, Database, Flame, RefreshCw, Search, Workflow } from 'lucide-react';
import { api } from './api';
import type { EngineStatus } from './types';
import { ExplorerTab } from './components/ExplorerTab';
import { IngestionTab } from './components/IngestionTab';
import { BenchmarkTab } from './components/BenchmarkTab';

type Tab = 'explorer' | 'ingestion' | 'benchmarks';

export default function App() {
  const [activeTab, setActiveTab] = useState<Tab>('benchmarks');
  const [engines, setEngines] = useState<EngineStatus[]>([]);
  const [rabbitUp, setRabbitUp] = useState(false);
  const [valkeyUp, setValkeyUp] = useState(false);
  const [loadingStatus, setLoadingStatus] = useState(true);
  const [backendError, setBackendError] = useState<string | null>(null);

  const refreshEngines = useCallback(async () => {
    setLoadingStatus(true);
    try {
      const overview = await api.getEngines();
      setEngines(overview.engines);
      setRabbitUp(overview.rabbitmqAvailable);
      setValkeyUp(Boolean(overview.valkeyAvailable));
      setBackendError(null);
    } catch (err) {
      setBackendError(err instanceof Error ? err.message : 'Backend unreachable');
    } finally {
      setLoadingStatus(false);
    }
  }, []);

  useEffect(() => {
    refreshEngines();
    const timer = setInterval(refreshEngines, 15000);
    return () => clearInterval(timer);
  }, [refreshEngines]);

  const onlineCount = engines.filter((e) => e.available).length;

  return (
    <div className="min-h-screen flex flex-col bg-slate-950 text-slate-100">
      {/* Top Bar */}
      <header className="sticky top-0 z-30 border-b border-slate-800/90 bg-slate-950/90 backdrop-blur-md">
        <div className="max-w-[1600px] mx-auto px-4 sm:px-6 h-16 flex items-center justify-between gap-4">
          <div className="flex items-center gap-3">
            <div className="w-9 h-9 rounded-lg bg-gradient-to-br from-indigo-500 via-purple-500 to-rose-500 flex items-center justify-center shadow-lg shadow-indigo-500/20">
              <Flame className="w-5 h-5 text-white" />
            </div>
            <div>
              <div className="flex items-center gap-2">
                <h1 className="text-base font-bold tracking-tight text-white">search-nightmare</h1>
                <span className="text-[11px] font-mono px-1.5 py-0.5 rounded bg-indigo-500/15 text-indigo-300 border border-indigo-500/30">
                  8 COLS · 6 ENGINES
                </span>
              </div>
              <p className="text-xs text-slate-400 hidden sm:block">
                8 years later rematch — Marketing Combinatorics, RabbitMQ Ingestion &amp; DB Colosseum
              </p>
            </div>
          </div>

          {/* Navigation Tabs */}
          <nav className="flex items-center gap-1 bg-slate-900 p-1 rounded-xl border border-slate-800">
            <button
              onClick={() => setActiveTab('explorer')}
              className={`flex items-center gap-2 px-3.5 py-1.5 rounded-lg text-sm font-medium transition ${
                activeTab === 'explorer'
                  ? 'bg-indigo-600 text-white shadow-sm'
                  : 'text-slate-400 hover:text-slate-200 hover:bg-slate-800/70'
              }`}
            >
              <Search className="w-4 h-4" />
              <span>8-Col Explorer</span>
            </button>
            <button
              onClick={() => setActiveTab('ingestion')}
              className={`flex items-center gap-2 px-3.5 py-1.5 rounded-lg text-sm font-medium transition ${
                activeTab === 'ingestion'
                  ? 'bg-indigo-600 text-white shadow-sm'
                  : 'text-slate-400 hover:text-slate-200 hover:bg-slate-800/70'
              }`}
            >
              <Workflow className="w-4 h-4" />
              <span>Ingestion Studio</span>
            </button>
            <button
              onClick={() => setActiveTab('benchmarks')}
              className={`flex items-center gap-2 px-3.5 py-1.5 rounded-lg text-sm font-medium transition ${
                activeTab === 'benchmarks'
                  ? 'bg-indigo-600 text-white shadow-sm'
                  : 'text-slate-400 hover:text-slate-200 hover:bg-slate-800/70'
              }`}
            >
              <BarChart3 className="w-4 h-4" />
              <span>Benchmark Colosseum</span>
            </button>
          </nav>

          {/* Status Indicator */}
          <div className="flex items-center gap-3">
            <div className="hidden lg:flex items-center gap-2 text-xs font-mono">
              <span className="flex items-center gap-1.5 px-2.5 py-1 rounded-lg bg-slate-900 border border-slate-800">
                <Database className="w-3.5 h-3.5 text-indigo-400" />
                <span className="text-slate-300">
                  {onlineCount}/{engines.length || 6} engines
                </span>
              </span>
              <span
                className={`flex items-center gap-1.5 px-2.5 py-1 rounded-lg border ${
                  rabbitUp
                    ? 'bg-emerald-500/10 border-emerald-500/30 text-emerald-300'
                    : 'bg-slate-900 border-slate-800 text-slate-400'
                }`}
              >
                <span className={`w-2 h-2 rounded-full ${rabbitUp ? 'bg-emerald-400 animate-pulse' : 'bg-slate-600'}`} />
                RabbitMQ
              </span>
              <span
                className={`flex items-center gap-1.5 px-2.5 py-1 rounded-lg border ${
                  valkeyUp
                    ? 'bg-emerald-500/10 border-emerald-500/30 text-emerald-300'
                    : 'bg-slate-900 border-slate-800 text-slate-400'
                }`}
              >
                <span className={`w-2 h-2 rounded-full ${valkeyUp ? 'bg-emerald-400 animate-pulse' : 'bg-slate-600'}`} />
                Valkey
              </span>
            </div>
            <button
              onClick={refreshEngines}
              title="Refresh engine health"
              className="p-2 rounded-lg bg-slate-900 border border-slate-800 text-slate-400 hover:text-white hover:border-slate-700 transition"
            >
              <RefreshCw className={`w-4 h-4 ${loadingStatus ? 'animate-spin' : ''}`} />
            </button>
          </div>
        </div>
      </header>

      {backendError && (
        <div className="max-w-[1600px] w-full mx-auto px-4 sm:px-6 pt-4">
          <div className="rounded-xl bg-rose-500/10 border border-rose-500/30 px-4 py-3 text-sm text-rose-200">
            Backend API unavailable ({backendError}). Start the Java 21 Spring Boot backend on port 8080.
          </div>
        </div>
      )}

      {/* Main Content */}
      <main className="flex-1 max-w-[1600px] w-full mx-auto px-4 sm:px-6 py-6">
        {activeTab === 'explorer' && <ExplorerTab engines={engines} />}
        {activeTab === 'ingestion' && <IngestionTab engines={engines} onDataChanged={refreshEngines} />}
        {activeTab === 'benchmarks' && <BenchmarkTab engines={engines} />}
      </main>
    </div>
  );
}

import type {
  BenchmarkSuiteResult,
  EnginesOverview,
  IngestionJobRequest,
  IngestionStatus,
  JobSnapshot,
  RaceEntry,
  SearchFilter,
  SearchResult,
} from './types';

const API_BASE = import.meta.env.VITE_API_BASE || '';

async function handleJson<T>(res: Response): Promise<T> {
  if (!res.ok) {
    let msg = `HTTP ${res.status}`;
    try {
      const body = await res.json();
      if (body?.error) msg = body.error;
    } catch {
      // ignore
    }
    throw new Error(msg);
  }
  return (await res.json()) as T;
}

export const api = {
  getEngines: (): Promise<EnginesOverview> =>
    fetch(`${API_BASE}/api/engines`).then((r) => handleJson<EnginesOverview>(r)),

  search: (engineId: string, filter: SearchFilter, signal?: AbortSignal, useCache = false): Promise<SearchResult> =>
    fetch(`${API_BASE}/api/search/${engineId}?useCache=${useCache}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(filter),
      signal,
    }).then((r) => handleJson<SearchResult>(r)),

  race: (filter: SearchFilter, signal?: AbortSignal): Promise<RaceEntry[]> =>
    fetch(`${API_BASE}/api/search/race`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(filter),
      signal,
    }).then((r) => handleJson<RaceEntry[]>(r)),

  exportCsv: async (engineId: string, filter: SearchFilter, maxRows = 100000): Promise<void> => {
    const res = await fetch(`${API_BASE}/api/search/${engineId}/export?maxRows=${maxRows}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(filter),
    });
    if (!res.ok) throw new Error(`Export failed: HTTP ${res.status}`);
    const blob = await res.blob();
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `search-nightmare-${engineId}.csv`;
    a.click();
    URL.revokeObjectURL(url);
  },

  getIngestionStatus: (): Promise<IngestionStatus> =>
    fetch(`${API_BASE}/api/ingestion/status`).then((r) => handleJson<IngestionStatus>(r)),

  listJobs: (): Promise<JobSnapshot[]> =>
    fetch(`${API_BASE}/api/ingestion/jobs`).then((r) => handleJson<JobSnapshot[]>(r)),

  startJob: (req: IngestionJobRequest): Promise<JobSnapshot> =>
    fetch(`${API_BASE}/api/ingestion/jobs`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(req),
    }).then((r) => handleJson<JobSnapshot>(r)),

  clearCache: (): Promise<{ cleared: boolean; cacheEntries: number }> =>
    fetch(`${API_BASE}/api/ingestion/cache/clear`, { method: 'POST' }).then((r) =>
      handleJson<{ cleared: boolean; cacheEntries: number }>(r)
    ),

  subscribeJobEvents: (jobId: string, onSnapshot: (snap: JobSnapshot) => void, onDone?: () => void): EventSource => {
    const es = new EventSource(`${API_BASE}/api/ingestion/jobs/${jobId}/events`);
    es.addEventListener('snapshot', (ev) => {
      try {
        const snap: JobSnapshot = JSON.parse((ev as MessageEvent).data);
        onSnapshot(snap);
        if (snap.status === 'COMPLETED' || snap.status === 'FAILED') {
          es.close();
          onDone?.();
        }
      } catch {
        // ignore malformed frame
      }
    });
    es.onerror = () => {
      es.close();
      onDone?.();
    };
    return es;
  },

  getLatestBenchmark: (): Promise<BenchmarkSuiteResult | { hasResults: false }> =>
    fetch(`${API_BASE}/api/benchmarks/latest`).then((r) =>
      handleJson<BenchmarkSuiteResult | { hasResults: false }>(r)
    ),

  listBenchmarks: (): Promise<BenchmarkSuiteResult[]> =>
    fetch(`${API_BASE}/api/benchmarks/runs`).then((r) => handleJson<BenchmarkSuiteResult[]>(r)),

  getBenchmarkStatus: (): Promise<{ running: boolean; message: string }> =>
    fetch(`${API_BASE}/api/benchmarks/status`).then((r) =>
      handleJson<{ running: boolean; message: string }>(r)
    ),

  triggerBenchmark: (rows: number, engines: string[]): Promise<{ runId: string; status: string }> =>
    fetch(`${API_BASE}/api/benchmarks/run`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ rows, numAnalyses: 5, warmIterations: 5, engines }),
    }).then((r) => handleJson<{ runId: string; status: string }>(r)),
};

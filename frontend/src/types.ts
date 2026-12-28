export interface EngineStatus {
  id: string;
  displayName: string;
  category: string;
  matchSemantics: string;
  available: boolean;
  rowCount: number;
  totalMb: number;
  supportsAggregates: boolean;
}

export interface EnginesOverview {
  engines: EngineStatus[];
  rabbitmqAvailable: boolean;
  valkeyAvailable?: boolean;
  cacheTierMode?: string;
}

export interface KeywordRecord {
  id: number;
  analysisId: number;
  keyword: string;
  seedTerm: string;
  categoryPath: string;
  brand: string;
  geoTarget: string;
  campaignTag: string;
  landingUrl: string;
  adSnippet: string;
  searchVolume: number;
  cpcCents: number;
  competition: number;
  estimatedClicks: number;
}

export interface SearchFilter {
  analysisId: number | null;
  keyword: string;
  seedTerm: string;
  categoryPath: string;
  brand: string;
  geoTarget: string;
  campaignTag: string;
  landingUrl: string;
  adSnippet: string;
  sortBy: string;
  sortDir: 'ASC' | 'DESC';
  limit: number;
  offset: number;
  includeCount: boolean;
  includeAggregates: boolean;
  includeExplain: boolean;
}

export interface AggregateStats {
  matchedCount: number;
  avgCpcCents: number;
  totalSearchVolume: number;
  totalEstimatedClicks: number;
  avgCompetition: number;
}

export interface SearchResult {
  engineId: string;
  engineName: string;
  rows: KeywordRecord[];
  totalMatches: number;
  exactTotal: boolean;
  queryTimeMs: number;
  aggregates: AggregateStats | null;
  executedQuery: string;
  explainPlan: string | null;
}

export interface RaceEntry {
  engineId: string;
  engineName: string;
  category: string;
  matchSemantics: string;
  success: boolean;
  queryTimeMs: number;
  totalMatches: number;
  exactTotal: boolean;
  aggregates: AggregateStats | null;
  executedQuery: string | null;
  error: string | null;
}

export interface IngestionJobRequest {
  analysisId: number;
  preset: string;
  customSeeds: string[];
  totalSeeds: number;
  variantsPerSeed: number;
  batchSize: number;
  workerConcurrency: number;
  maxApiQps: number;
  simulatedLatencyMs: number;
  rateLimit429Pct: number;
  useCache: boolean;
  buildIndexesAfterLoad: boolean;
  targetEngines: string[];
}

export interface JobSnapshot {
  jobId: string;
  analysisId: number;
  status: 'QUEUED' | 'SPLITTING' | 'INGESTING' | 'INDEXING' | 'COMPLETED' | 'FAILED';
  transportMode: string;
  targetEngines: string[];
  totalSeedsInput: number;
  uniqueSeeds: number;
  cacheHitSeeds: number;
  seedsToFetch: number;
  batchSize: number;
  totalBatches: number;
  completedBatches: number;
  retried429Count: number;
  dlqBatches: number;
  rowsIngested: number;
  rowsFromCache: number;
  rowsFromApi: number;
  apiCallsMade: number;
  flushCount: number;
  currentRowsPerSec: number;
  apiDurationMs: number;
  dbWriteDurationMs: number;
  indexBuildDurationMs: number;
  totalDurationMs: number;
  progressPct: number;
  startedAt: string;
  finishedAt: string | null;
  errorMessage: string | null;
  recentEvents: string[];
}

export interface IngestionStatus {
  rabbitmqAvailable: boolean;
  cacheEntries: number;
  mockApiTotalCalls: number;
  mockApiTotal429s: number;
}

export interface QueryBenchmarkResult {
  queryId: string;
  name: string;
  description: string;
  category: string;
  supported: boolean;
  coldMs: number;
  warmMinMs: number;
  warmP50Ms: number;
  warmP95Ms: number;
  warmAvgMs: number;
  warmMaxMs: number;
  matchedRows: number;
  exactTotal: boolean;
  executedQuery: string;
  notes: string | null;
}

export interface EngineBenchmarkResult {
  engineId: string;
  engineName: string;
  category: string;
  matchSemantics: string;
  status: 'SUCCESS' | 'FAILED' | 'SKIPPED';
  errorMessage: string | null;
  rowsLoaded: number;
  loadTimeMs: number;
  loadRowsPerSec: number;
  indexBuildTimeMs: number;
  totalReadyTimeMs: number;
  dataSizeMb: number;
  indexSizeMb: number;
  totalDiskMb: number;
  peakContainerRamMb: number;
  queries: QueryBenchmarkResult[];
}

export interface BenchmarkSuiteResult {
  runId: string;
  timestamp: string;
  rowCount: number;
  numAnalyses: number;
  csvSizeMb: number;
  warmIterations: number;
  hardware: {
    os: string;
    hostCpuCores: number;
    hostTotalRamMb: number;
    javaVersion: string;
    containerLimits: string;
  };
  engines: EngineBenchmarkResult[];
}

#!/usr/bin/env python3
"""
Generates crisp, executive-friendly vector SVG charts directly from
benchmarks/results/latest.json so both technical and business stakeholders
can understand the 6-engine benchmark results at a glance (including on GitHub).
100% data-driven — works cleanly for 1M, 2M, 5M, 10M+ row runs.
Zero third-party dependencies — pure Python standard library.
"""

import json
import math
from pathlib import Path
from xml.sax.saxutils import escape

ROOT = Path(__file__).resolve().parent.parent
RESULTS_FILE = ROOT / "benchmarks" / "results" / "latest.json"
OUT_DIR = ROOT / "benchmarks" / "charts"

COLORS = {
    "paradedb": "#8b5cf6",
    "clickhouse": "#f59e0b",
    "postgres": "#3b82f6",
    "duckdb": "#06b6d4",
    "opensearch": "#10b981",
    "meilisearch": "#ec4899",
}

SHORT_NAMES = {
    "paradedb": "PostgreSQL + ParadeDB",
    "clickhouse": "ClickHouse",
    "postgres": "PostgreSQL 17 (pg_trgm)",
    "duckdb": "DuckDB + Parquet",
    "opensearch": "OpenSearch 2.18",
    "meilisearch": "Meilisearch 1.12",
}


def load_data():
    with open(RESULTS_FILE, "r", encoding="utf-8") as f:
        return json.load(f)


def query_val(engine, qid, field="warmP50Ms"):
    for q in engine.get("queries", []):
        if q["queryId"] == qid and q["supported"]:
            return q[field]
    return None


def fmt_size(mb):
    if mb >= 1024:
        return f"{mb / 1024.0:.2f} GB"
    return f"{mb:.1f} MB"


def fmt_rows_label(row_count):
    if row_count >= 1_000_000 and row_count % 1_000_000 == 0:
        m = row_count // 1_000_000
        return f"{m} millones de filas", f"{m}M"
    if row_count >= 1_000_000:
        m = row_count / 1_000_000.0
        return f"{m:.1f} millones de filas", f"{m:.1f}M"
    return f"{row_count:,} filas", f"{row_count // 1000}k"


def svg_header(width, height, title, subtitle):
    return f"""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {width} {height}" width="{width}" height="{height}" role="img" aria-label="{escape(title)}">
  <defs>
    <style>
      .bg {{ fill: #0f172a; }}
      .title {{ font: 700 20px 'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif; fill: #f8fafc; }}
      .subtitle {{ font: 400 13px 'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif; fill: #94a3b8; }}
      .label {{ font: 600 13px 'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif; fill: #e2e8f0; }}
      .val {{ font: 700 12px 'JetBrains Mono', ui-monospace, monospace; }}
      .muted {{ font: 400 11px 'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif; fill: #94a3b8; }}
      .axis {{ font: 600 10.5px 'JetBrains Mono', ui-monospace, monospace; fill: #94a3b8; }}
    </style>
  </defs>
  <rect class="bg" x="0" y="0" width="{width}" height="{height}" rx="14"/>
  <text class="title" x="32" y="40">{escape(title)}</text>
  <text class="subtitle" x="32" y="62">{escape(subtitle)}</text>
"""


def generate_wait_time_chart(suite):
    """Chart 1: Analyst waiting time for 3-col typical vs 8-col extreme filter with clean legend & UX zones."""
    engines = [e for e in suite["engines"] if e["status"] == "SUCCESS"]
    engines.sort(key=lambda e: (query_val(e, "Q4") or 99999))
    rows_long, _ = fmt_rows_label(suite["rowCount"])

    width, height = 960, 470
    left_pad, right_pad, top_y = 230, 155, 134
    chart_w = width - left_pad - right_pad
    max_ms = max(max((query_val(e, "Q2") or 0), (query_val(e, "Q4") or 0)) for e in engines)
    step = 100.0 if max_ms <= 1200 else 250.0 if max_ms <= 3000 else 500.0
    scale_max = max(400.0, math.ceil(max_ms / step) * step)
    bottom_y = top_y + len(engines) * 48 - 6

    def x_pos(ms):
        return left_pad + (ms / scale_max) * chart_w

    parts = [svg_header(
        width, height,
        f"¿Cuánto espera un analista al filtrar {rows_long}?",
        "Tiempo de respuesta real (Warm p50): filtro extremo de 8 columnas (barra sólida) vs. filtro diario de 3 columnas (barra tenue)."
    )]

    # Clean dedicated legend bar below subtitle (y=86)
    parts.append('  <rect x="32" y="78" width="12" height="12" rx="3" fill="#10b981" opacity="0.35" stroke="#34d399" stroke-width="1"/>')
    parts.append('  <text class="muted" x="50" y="88" style="fill:#6ee7b7">&lt;100 ms: Instantáneo</text>')
    parts.append('  <rect x="195" y="78" width="12" height="12" rx="3" fill="#f59e0b" opacity="0.28" stroke="#fbbf24" stroke-width="1"/>')
    parts.append('  <text class="muted" x="213" y="88" style="fill:#fcd34d">100–300 ms: Fluido</text>')
    parts.append('  <rect x="350" y="78" width="12" height="12" rx="3" fill="#f43f5e" opacity="0.22" stroke="#fb7185" stroke-width="1"/>')
    parts.append('  <text class="muted" x="368" y="88" style="fill:#fda4af">&gt;300 ms: Se nota espera</text>')

    parts.append('  <rect x="570" y="80" width="22" height="9" rx="3" fill="#94a3b8"/>')
    parts.append('  <text class="muted" x="598" y="88">8 columnas</text>')
    parts.append('  <rect x="680" y="80" width="22" height="9" rx="3" fill="#94a3b8" opacity="0.4"/>')
    parts.append('  <text class="muted" x="708" y="88">3 columnas</text>')

    # Background perception zones
    instant_x = min(x_pos(100), left_pad + chart_w)
    fluid_x = min(x_pos(300), left_pad + chart_w)
    parts.append(f'  <rect x="{left_pad}" y="{top_y - 12}" width="{instant_x - left_pad:.1f}" height="{bottom_y - top_y + 16}" fill="#10b981" opacity="0.09"/>')
    parts.append(f'  <rect x="{instant_x:.1f}" y="{top_y - 12}" width="{max(0, fluid_x - instant_x):.1f}" height="{bottom_y - top_y + 16}" fill="#f59e0b" opacity="0.06"/>')

    # Vertical threshold lines with non-overlapping ticks
    parts.append(f'  <line x1="{left_pad}" y1="{top_y - 12}" x2="{left_pad}" y2="{bottom_y + 4}" stroke="#334155" stroke-width="1"/>')
    if instant_x - left_pad >= 24:
        parts.append(f'  <line x1="{instant_x:.1f}" y1="{top_y - 12}" x2="{instant_x:.1f}" y2="{bottom_y + 4}" stroke="#10b981" stroke-dasharray="4 3" stroke-width="1.2" opacity="0.8"/>')
        parts.append(f'  <text class="axis" x="{instant_x:.1f}" y="{top_y - 18}" text-anchor="middle" style="fill:#34d399">100ms</text>')
    if fluid_x - instant_x >= 44:
        parts.append(f'  <line x1="{fluid_x:.1f}" y1="{top_y - 12}" x2="{fluid_x:.1f}" y2="{bottom_y + 4}" stroke="#f59e0b" stroke-dasharray="4 3" stroke-width="1.2" opacity="0.8"/>')
        parts.append(f'  <text class="axis" x="{fluid_x:.1f}" y="{top_y - 18}" text-anchor="middle" style="fill:#fbbf24">300ms</text>')

    # Dynamic upper ticks
    tick_step = max(300, int(math.ceil((scale_max / 3.0) / 100.0) * 100))
    t = tick_step
    while t <= scale_max:
        tx = x_pos(t)
        if tx - fluid_x >= 55:
            label_t = f"{t / 1000:.1f}s" if t >= 1000 else f"{t}ms"
            parts.append(f'  <line x1="{tx:.1f}" y1="{top_y - 12}" x2="{tx:.1f}" y2="{bottom_y + 4}" stroke="#334155" stroke-dasharray="3 4" stroke-width="1" opacity="0.6"/>')
            parts.append(f'  <text class="axis" x="{tx:.1f}" y="{top_y - 18}" text-anchor="middle">{label_t}</text>')
        t += tick_step

    row_h = 48
    for i, e in enumerate(engines):
        y = top_y + i * row_h
        q2 = query_val(e, "Q2") or 0
        q4 = query_val(e, "Q4") or 0
        color = COLORS.get(e["engineId"], "#6366f1")
        name = SHORT_NAMES.get(e["engineId"], e["engineName"])

        parts.append(f'  <text class="label" x="{left_pad - 16}" y="{y + 20}" text-anchor="end">{escape(name)}</text>')

        w4 = max(5, (q4 / scale_max) * chart_w)
        tx4 = left_pad + w4 + 8
        parts.append(f'  <rect x="{left_pad}" y="{y + 2}" width="{w4:.1f}" height="15" rx="4" fill="{color}"/>')
        parts.append(f'  <rect x="{tx4 - 3:.1f}" y="{y + 1}" width="128" height="16" rx="3" fill="#0f172a" opacity="0.85"/>')
        parts.append(f'  <text class="val" x="{tx4:.1f}" y="{y + 14}" style="fill:#f8fafc">{q4:.1f} ms (8 cols)</text>')

        w2 = max(5, (q2 / scale_max) * chart_w)
        tx2 = left_pad + w2 + 8
        parts.append(f'  <rect x="{left_pad}" y="{y + 21}" width="{w2:.1f}" height="11" rx="3" fill="{color}" opacity="0.45"/>')
        parts.append(f'  <rect x="{tx2 - 3:.1f}" y="{y + 19}" width="118" height="14" rx="3" fill="#0f172a" opacity="0.85"/>')
        parts.append(f'  <text class="muted" x="{tx2:.1f}" y="{y + 30}">{q2:.1f} ms (3 cols)</text>')

    parts.append(f'  <text class="muted" x="32" y="{height - 18}">Fuente: Search Nightmare Colosseum · {suite["rowCount"]:,} filas · contenedores aislados 6 GB RAM / 8 CPUs · Warm p50</text>')
    parts.append("</svg>\n")
    (OUT_DIR / "01-analyst-wait-time.svg").write_text("\n".join(parts), encoding="utf-8")


def generate_storage_chart(suite):
    """Chart 2: Disk footprint + dynamic business projection (10x rows)."""
    engines = [e for e in suite["engines"] if e["status"] == "SUCCESS"]
    engines.sort(key=lambda e: e["totalDiskMb"])
    rows_long, _ = fmt_rows_label(suite["rowCount"])
    proj_rows = suite["rowCount"] * 10
    _, proj_short = fmt_rows_label(proj_rows)

    width, height = 960, 445
    left_pad, right_pad, top_y = 230, 210, 114
    chart_w = width - left_pad - right_pad
    max_mb = max(e["totalDiskMb"] for e in engines)
    bottom_y = top_y + len(engines) * 48 - 8

    csv_mb = suite["csvSizeMb"]
    parts = [svg_header(
        width, height,
        f"Coste de Almacenamiento: Disco Real vs. Proyección a {proj_short} filas",
        f"Partiendo del mismo archivo CSV de {fmt_size(csv_mb)} ({rows_long}). Impacto directo en costes cloud y backups."
    )]

    csv_x = left_pad + (csv_mb / max_mb) * chart_w
    parts.append(f'  <line x1="{left_pad}" y1="{top_y - 10}" x2="{left_pad}" y2="{bottom_y + 4}" stroke="#334155" stroke-width="1"/>')
    parts.append(f'  <line x1="{csv_x:.1f}" y1="{top_y - 10}" x2="{csv_x:.1f}" y2="{bottom_y + 4}" stroke="#94a3b8" stroke-dasharray="4 4" stroke-width="1.2" opacity="0.55"/>')
    parts.append(f'  <rect x="{csv_x - 6:.1f}" y="{top_y - 32}" width="174" height="18" rx="4" fill="#1e293b" stroke="#475569" stroke-width="1"/>')
    parts.append(f'  <text class="axis" x="{csv_x + 2:.1f}" y="{top_y - 19}" style="fill:#cbd5e1">CSV original: {fmt_size(csv_mb)}</text>')

    row_h = 48
    for i, e in enumerate(engines):
        y = top_y + i * row_h
        mb = e["totalDiskMb"]
        proj_gb = (mb * 10.0) / 1024.0
        color = COLORS.get(e["engineId"], "#6366f1")
        name = SHORT_NAMES.get(e["engineId"], e["engineName"])
        w = max(8, (mb / max_mb) * chart_w)
        tx = left_pad + w + 10

        parts.append(f'  <text class="label" x="{left_pad - 16}" y="{y + 22}" text-anchor="end">{escape(name)}</text>')
        parts.append(f'  <rect x="{left_pad}" y="{y + 5}" width="{w:.1f}" height="24" rx="5" fill="{color}"/>')

        parts.append(f'  <rect x="{tx - 4:.1f}" y="{y + 2}" width="155" height="32" rx="4" fill="#0f172a" opacity="0.92"/>')
        parts.append(f'  <text class="val" x="{tx:.1f}" y="{y + 17}" style="fill:#f8fafc">{fmt_size(mb)}</text>')
        parts.append(f'  <text class="muted" x="{tx:.1f}" y="{y + 31}">≈ {proj_gb:.1f} GB en {proj_short} filas</text>')

    smallest = engines[0]
    largest = engines[-1]
    ratio = largest["totalDiskMb"] / smallest["totalDiskMb"]
    second = engines[1] if len(engines) > 1 else smallest
    parts.append(f'  <text class="muted" x="32" y="{height - 18}">{SHORT_NAMES[smallest["engineId"]]} ({fmt_size(smallest["totalDiskMb"])}) y {SHORT_NAMES[second["engineId"]]} ({fmt_size(second["totalDiskMb"])}) comprimen ~8–9x el CSV; {SHORT_NAMES[largest["engineId"]]} ({fmt_size(largest["totalDiskMb"])}) ocupa {ratio:.0f}x más.</text>')
    parts.append("</svg>\n")
    (OUT_DIR / "02-storage-cost-scale.svg").write_text("\n".join(parts), encoding="utf-8")


def generate_readiness_chart(suite):
    """Chart 3: Time-to-Ready (Bulk Load + Index Build) with dedicated non-overlapping legend row."""
    engines = [e for e in suite["engines"] if e["status"] == "SUCCESS"]
    engines.sort(key=lambda e: e["totalReadyTimeMs"])
    _, rows_short = fmt_rows_label(suite["rowCount"])

    width, height = 960, 455
    left_pad, right_pad, top_y = 230, 185, 122
    chart_w = width - left_pad - right_pad
    max_s = max(e["totalReadyTimeMs"] / 1000.0 for e in engines)
    bottom_y = top_y + len(engines) * 48 - 8

    parts = [svg_header(
        width, height,
        f"¿Cuánto tarda un estudio de {rows_short} de keywords en estar listo?",
        "Tiempo total desde que llegan los datos hasta que el analista puede filtrar: Carga Masiva + Construcción de Índices."
    )]

    parts.append('  <rect x="32" y="78" width="14" height="12" rx="3" fill="#6366f1"/>')
    parts.append('  <text class="muted" x="52" y="88" style="fill:#cbd5e1">Carga masiva (Bulk Load)</text>')
    parts.append('  <rect x="230" y="78" width="14" height="12" rx="3" fill="#f59e0b"/>')
    parts.append('  <text class="muted" x="250" y="88" style="fill:#cbd5e1">Construcción / materialización de índices</text>')

    parts.append(f'  <line x1="{left_pad}" y1="{top_y - 8}" x2="{left_pad}" y2="{bottom_y + 4}" stroke="#334155" stroke-width="1"/>')

    row_h = 48
    for i, e in enumerate(engines):
        y = top_y + i * row_h
        load_s = e["loadTimeMs"] / 1000.0
        idx_s = e["indexBuildTimeMs"] / 1000.0
        tot_s = e["totalReadyTimeMs"] / 1000.0
        name = SHORT_NAMES.get(e["engineId"], e["engineName"])

        w_load = max(5, (load_s / max_s) * chart_w)
        w_idx = (idx_s / max_s) * chart_w

        parts.append(f'  <text class="label" x="{left_pad - 16}" y="{y + 22}" text-anchor="end">{escape(name)}</text>')
        parts.append(f'  <rect x="{left_pad}" y="{y + 6}" width="{w_load:.1f}" height="22" rx="4" fill="#6366f1"/>')
        if w_idx >= 1.5:
            parts.append(f'  <rect x="{left_pad + w_load:.1f}" y="{y + 6}" width="{w_idx:.1f}" height="22" rx="4" fill="#f59e0b"/>')
        end_x = left_pad + w_load + w_idx
        parts.append(f'  <text class="val" x="{end_x + 10:.1f}" y="{y + 18}" style="fill:#f8fafc">{tot_s:.1f} s</text>')
        parts.append(f'  <text class="muted" x="{end_x + 10:.1f}" y="{y + 32}">({load_s:.1f}s carga + {idx_s:.1f}s idx)</text>')

    # Dynamic footer insight comparing ParadeDB vs Postgres index build
    by_id = {e["engineId"]: e for e in engines}
    footer = f"Dataset: {suite['rowCount']:,} filas ({fmt_size(suite['csvSizeMb'])} CSV) en contenedores aislados de 6 GB RAM / 8 CPUs."
    if "paradedb" in by_id and "postgres" in by_id and by_id["paradedb"]["indexBuildTimeMs"] > 0:
        pdb_s = by_id["paradedb"]["indexBuildTimeMs"] / 1000.0
        pg_s = by_id["postgres"]["indexBuildTimeMs"] / 1000.0
        speedup = pg_s / pdb_s
        footer = f"ParadeDB construye su índice BM25 en {pdb_s:.1f} s ({speedup:.1f}x más rápido que crear 8 índices GIN en PostgreSQL clásico: {pg_s:.1f} s)."
    parts.append(f'  <text class="muted" x="32" y="{height - 18}">{escape(footer)}</text>')
    parts.append("</svg>\n")
    (OUT_DIR / "03-time-to-ready.svg").write_text("\n".join(parts), encoding="utf-8")


def generate_executive_scorecard(suite):
    """Chart 4: Traffic-light Executive Scorecard with generous column widths and proper colored pill text."""
    engines = [e for e in suite["engines"] if e["status"] == "SUCCESS"]
    _, rows_short = fmt_rows_label(suite["rowCount"])

    def inv_score(val, best, worst):
        if val is None:
            return 0
        if worst <= best:
            return 100
        ratio = (math.log1p(val) - math.log1p(best)) / (math.log1p(worst) - math.log1p(best))
        return max(15, min(100, int(round(100 - ratio * 80))))

    best_ready = min(e["totalReadyTimeMs"] for e in engines)
    worst_ready = max(e["totalReadyTimeMs"] for e in engines)
    best_disk = min(e["totalDiskMb"] for e in engines)
    worst_disk = max(e["totalDiskMb"] for e in engines)
    best_ram = min(e["peakContainerRamMb"] for e in engines)
    worst_ram = max(e["peakContainerRamMb"] for e in engines)
    q4_vals = [query_val(e, "Q4") for e in engines if query_val(e, "Q4") is not None]
    q8_vals = [query_val(e, "Q8", "coldMs") for e in engines if query_val(e, "Q8", "coldMs") is not None]

    rows = []
    for e in engines:
        s_ready = inv_score(e["totalReadyTimeMs"], best_ready, worst_ready)
        s_disk = inv_score(e["totalDiskMb"], best_disk, worst_disk)
        s_ram = inv_score(e["peakContainerRamMb"], best_ram, worst_ram)
        s_filter = inv_score(query_val(e, "Q4"), min(q4_vals), max(q4_vals))
        q8_cold = query_val(e, "Q8", "coldMs")
        s_analytics = inv_score(q8_cold, min(q8_vals), max(q8_vals)) if q8_cold is not None else 0
        overall = int(round(s_ready * 0.20 + s_disk * 0.22 + s_ram * 0.13 + s_filter * 0.25 + s_analytics * 0.20))
        rows.append((e, overall, [s_filter, s_analytics, s_ready, s_disk, s_ram]))

    rows.sort(key=lambda r: r[1], reverse=True)

    width, height = 960, 450
    parts = [svg_header(
        width, height,
        f"Cuadro de Mando Ejecutivo ({rows_short} filas) — Puntuación Global (0–100)",
        "Evaluación ponderada: Filtro 8 Cols (25%), Analítica CPC/Vol (20%), Ahorro Disco (22%), Carga Rápida (20%), RAM (13%)."
    )]

    headers = ["Motor", "Global", "Filtro 8 Cols", "Analítica", "Carga Rápida", "Ahorro Disco", "Eficiencia RAM"]
    col_x = [36, 325, 435, 540, 645, 755, 865]
    y_hdr = 104
    for hx, htext in zip(col_x, headers):
        anchor = "start" if hx == 36 else "middle"
        parts.append(f'  <text class="muted" x="{hx}" y="{y_hdr}" text-anchor="{anchor}" style="font-weight:700;fill:#cbd5e1">{htext}</text>')
    parts.append(f'  <line x1="32" y1="{y_hdr + 11}" x2="{width - 32}" y2="{y_hdr + 11}" stroke="#334155" stroke-width="1"/>')

    def badge_color(score):
        if score == 0:
            return ("#450a0a", "#fca5a5", "N/A")
        if score >= 80:
            return ("#064e3b", "#6ee7b7", str(score))
        if score >= 55:
            return ("#1e3a5f", "#7dd3fc", str(score))
        if score >= 35:
            return ("#451a03", "#fcd34d", str(score))
        return ("#4c0519", "#fda4af", str(score))

    row_h = 49
    for idx, (e, overall, scores) in enumerate(rows):
        y = y_hdr + 26 + idx * row_h
        name = SHORT_NAMES.get(e["engineId"], e["engineName"])
        color = COLORS.get(e["engineId"], "#6366f1")

        parts.append(f'  <rect x="28" y="{y - 8}" width="{width - 56}" height="40" rx="8" fill="#1e293b" opacity="{0.88 if idx == 0 else 0.48}"/>')
        parts.append(f'  <circle cx="46" cy="{y + 12}" r="5" fill="{color}"/>')
        parts.append(f'  <text class="label" x="60" y="{y + 16}">#{idx + 1} {escape(name)}</text>')

        bg, fg, txt = badge_color(overall)
        parts.append(f'  <rect x="{col_x[1] - 36}" y="{y}" width="72" height="24" rx="12" fill="{bg}" stroke="{fg}" stroke-opacity="0.45"/>')
        parts.append(f'  <text class="val" x="{col_x[1]}" y="{y + 16}" text-anchor="middle" style="fill:{fg}">{txt}/100</text>')

        for c_i, sc in enumerate(scores):
            bg, fg, txt = badge_color(sc)
            cx = col_x[c_i + 2]
            parts.append(f'  <rect x="{cx - 28}" y="{y + 1}" width="56" height="22" rx="6" fill="{bg}"/>')
            parts.append(f'  <text class="val" x="{cx}" y="{y + 16}" text-anchor="middle" style="fill:{fg}">{txt}</text>')

    parts.append(f'  <text class="muted" x="32" y="{height - 18}">Verde (≥80): Excelente · Azul (55–79): Bueno · Ámbar (35–54): Aceptable · Rojo (&lt;35 / N/A): Cuello de botella o no soportado</text>')
    parts.append("</svg>\n")
    (OUT_DIR / "04-executive-scorecard.svg").write_text("\n".join(parts), encoding="utf-8")


def main():
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    suite = load_data()
    generate_wait_time_chart(suite)
    generate_storage_chart(suite)
    generate_readiness_chart(suite)
    generate_executive_scorecard(suite)
    print(f"Generated 4 executive SVG charts in {OUT_DIR}")


if __name__ == "__main__":
    main()

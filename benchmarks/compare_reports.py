"""Compare 2+ TexasMind JSON benchmark reports and render a Markdown table."""

from __future__ import annotations

import argparse
import json
from pathlib import Path
from typing import Any, Sequence


def _format_delta(current: float, baseline: float) -> str:
    """Format percentage delta vs. baseline (e.g., '+12.5%', '-8.0%')."""
    if baseline == 0:
        return ""
    pct = ((current - baseline) / baseline) * 100.0
    sign = "+" if pct >= 0 else ""
    return f" ({sign}{pct:.1f}%)"


def _format_metric_cell(
    value: float,
    baseline: float | None,
    *,
    decimals: int = 2,
    show_delta: bool = True,
) -> str:
    text = f"{value:.{decimals}f}"
    if show_delta and baseline is not None:
        text += _format_delta(value, baseline)
    return text


def _config_signature(report: dict[str, Any]) -> tuple[Any, ...]:
    cfg = report.get("config", {})
    return (
        cfg.get("rooms"),
        cfg.get("bots_per_room"),
        cfg.get("bot_type"),
        cfg.get("hands_per_room"),
        cfg.get("seed"),
    )


def render_comparison_markdown(
    reports: Sequence[dict[str, Any]],
    *,
    title: str | None = None,
) -> str:
    """Render a side-by-side GitHub-Flavored Markdown comparison table for 2+ reports."""
    if len(reports) < 2:
        raise ValueError("At least 2 benchmark reports are required for comparison.")

    lines: list[str] = []
    if title:
        lines.append(f"## {title}")
        lines.append("")

    # Show workload configuration line (or note differences).
    signatures = {_config_signature(r) for r in reports}
    if len(signatures) == 1:
        cfg = reports[0].get("config", {})
        lines.append(
            f"**Workload:** {cfg.get('rooms')} rooms, "
            f"{cfg.get('bots_per_room')} `{cfg.get('bot_type')}` bots/room, "
            f"{cfg.get('hands_per_room')} hands/room, seed={cfg.get('seed')}"
        )
    else:
        lines.append(
            "**Note:** Reports were collected with different workload configurations; "
            "compare throughput and latency carefully."
        )
    lines.append("")

    labels = [str(r.get("label") or f"run-{idx + 1}") for idx, r in enumerate(reports)]
    header_cells = ["Metric"] + [f"{lbl} (baseline)" if i == 0 else lbl for i, lbl in enumerate(labels)]
    lines.append("| " + " | ".join(header_cells) + " |")
    lines.append("| " + " | ".join(["---"] + ["---:"] * len(labels)) + " |")

    def add_row(name: str, values: list[str]) -> None:
        lines.append("| " + " | ".join([name] + values) + " |")

    # Completion counts
    add_row(
        "Rooms Completed",
        [
            f"{r['summary']['rooms_completed']} / {r['summary']['rooms_requested']}"
            for r in reports
        ],
    )
    add_row(
        "Hands Completed",
        [
            f"{r['summary']['hands_completed']} / {r['summary']['hands_requested']}"
            for r in reports
        ],
    )
    add_row(
        "Actions Completed",
        [str(r["summary"]["actions_completed"]) for r in reports],
    )

    # Numeric rows with percentage delta relative to baseline (first report)
    numeric_rows: list[tuple[str, list[float], int]] = [
        (
            "Total Duration (s)",
            [float(r["summary"]["duration_sec"]) for r in reports],
            2,
        ),
        (
            "Throughput (hands/s)",
            [float(r["summary"]["hands_per_sec"]) for r in reports],
            2,
        ),
        (
            "Throughput (actions/s)",
            [float(r["summary"]["actions_per_sec"]) for r in reports],
            2,
        ),
        (
            "Action RTT P50 (ms)",
            [float(r["latency"]["action_rtt_ms"]["p50_ms"]) for r in reports],
            2,
        ),
        (
            "Action RTT P95 (ms)",
            [float(r["latency"]["action_rtt_ms"]["p95_ms"]) for r in reports],
            2,
        ),
        (
            "Action RTT P99 (ms)",
            [float(r["latency"]["action_rtt_ms"]["p99_ms"]) for r in reports],
            2,
        ),
        (
            "Action RTT Max (ms)",
            [float(r["latency"]["action_rtt_ms"]["max_ms"]) for r in reports],
            2,
        ),
        (
            "Auth Latency P50 (ms)",
            [float(r["latency"]["auth_ms"]["p50_ms"]) for r in reports],
            2,
        ),
        (
            "Auth Latency P95 (ms)",
            [float(r["latency"]["auth_ms"]["p95_ms"]) for r in reports],
            2,
        ),
    ]

    for row_name, vals, decimals in numeric_rows:
        base = vals[0]
        formatted = [
            _format_metric_cell(v, None if idx == 0 else base, decimals=decimals)
            for idx, v in enumerate(vals)
        ]
        add_row(row_name, formatted)

    add_row("Errors", [str(r["summary"]["error_count"]) for r in reports])
    add_row("Timeouts", [str(r["summary"]["timeout_count"]) for r in reports])

    return "\n".join(lines) + "\n"


def load_reports(paths: Sequence[Path]) -> list[dict[str, Any]]:
    """Load JSON benchmark reports from disk."""
    reports: list[dict[str, Any]] = []
    for path in paths:
        data = json.loads(path.read_text(encoding="utf-8"))
        reports.append(data)
    return reports


def parse_args(argv: Sequence[str] | None = None) -> argparse.Namespace:
    """Parse CLI arguments."""
    parser = argparse.ArgumentParser(
        description="Compare 2+ TexasMind benchmark JSON reports and print a Markdown table."
    )
    parser.add_argument(
        "reports",
        nargs="+",
        type=Path,
        help="Paths to 2 or more JSON benchmark report files (first file is baseline)",
    )
    parser.add_argument(
        "--title",
        default="TexasMind Concurrency Benchmark Comparison",
        help="Optional Markdown section title",
    )
    parser.add_argument(
        "--output",
        type=Path,
        default=None,
        help="Optional path to write the Markdown table",
    )
    return parser.parse_args(argv)


def main(argv: Sequence[str] | None = None) -> int:
    """CLI entrypoint."""
    args = parse_args(argv)
    if len(args.reports) < 2:
        raise SystemExit("Please provide at least 2 JSON report paths to compare.")

    reports = load_reports(args.reports)
    markdown = render_comparison_markdown(reports, title=args.title)
    print(markdown, end="")

    if args.output is not None:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(markdown, encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

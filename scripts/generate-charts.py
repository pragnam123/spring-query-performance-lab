import csv
from collections import defaultdict
from pathlib import Path
import matplotlib.pyplot as plt
import numpy as np


CASES = [
    ("n_plus_one", "N+1 vs DTO\nProjection"),
    ("missing_index", "Missing Index vs\nComposite Index"),
    ("pagination", "Offset vs Keyset\nPagination"),
]


def load_averages(csv_path: Path):
    grouped = defaultdict(list)
    with csv_path.open("r", newline="", encoding="utf-8") as f:
        reader = csv.DictReader(f)
        for row in reader:
            if row["run_label"] == "warmup":
                continue
            key = (row["case_name"], row["variant"])
            grouped[key].append(
                {
                    "p50": float(row["p50_ms"]),
                    "p95": float(row["p95_ms"]),
                    "queries": float(row["query_count"]),
                }
            )

    summary = {}
    for key, rows in grouped.items():
        summary[key] = {
            "p50": float(np.mean([r["p50"] for r in rows])),
            "p95": float(np.mean([r["p95"] for r in rows])),
            "queries": float(np.mean([r["queries"] for r in rows])),
        }
    return summary


def add_labels(ax, bars, fmt="{:.2f}"):
    for bar in bars:
        height = bar.get_height()
        label = fmt.format(height) if height < 100 else f"{height:.1f}"
        ax.annotate(
            label,
            xy=(bar.get_x() + bar.get_width() / 2, height),
            xytext=(0, 4),
            textcoords="offset points",
            ha="center",
            va="bottom",
            fontsize=9,
            fontweight="bold",
        )


def plot_latency(summary, out_path: Path):
    labels = [label for _, label in CASES]
    x = np.arange(len(CASES))
    width = 0.35

    slow_p50 = [summary[(c, "slow")]["p50"] for c, _ in CASES]
    fixed_p50 = [summary[(c, "fixed")]["p50"] for c, _ in CASES]
    slow_p95 = [summary[(c, "slow")]["p95"] for c, _ in CASES]
    fixed_p95 = [summary[(c, "fixed")]["p95"] for c, _ in CASES]

    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(12, 5))

    b1 = ax1.bar(x - width / 2, slow_p50, width, label="Before (Slow)", color="#d9534f")
    b2 = ax1.bar(x + width / 2, fixed_p50, width, label="After (Fixed)", color="#2e8b57")
    ax1.set_title("Median Latency (p50) - Lower is Better")
    ax1.set_ylabel("Latency (ms)")
    ax1.set_xticks(x)
    ax1.set_xticklabels(labels)
    ax1.set_ylim(0, max(slow_p50 + fixed_p50) * 1.22)
    ax1.grid(axis="y", linestyle="--", alpha=0.4)
    ax1.legend()
    add_labels(ax1, b1)
    add_labels(ax1, b2)

    b3 = ax2.bar(x - width / 2, slow_p95, width, label="Before (Slow)", color="#d9534f")
    b4 = ax2.bar(x + width / 2, fixed_p95, width, label="After (Fixed)", color="#2e8b57")
    ax2.set_title("95th Percentile Latency (p95) - Lower is Better")
    ax2.set_ylabel("Latency (ms)")
    ax2.set_xticks(x)
    ax2.set_xticklabels(labels)
    ax2.set_ylim(0, max(slow_p95 + fixed_p95) * 1.22)
    ax2.grid(axis="y", linestyle="--", alpha=0.4)
    ax2.legend()
    add_labels(ax2, b3)
    add_labels(ax2, b4)

    fig.suptitle("Spring Query Performance Lab - Latency Before vs After (3-Repeat Mean)", fontsize=13, fontweight="bold")
    fig.tight_layout()
    out_path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(out_path, dpi=150)
    plt.close(fig)


def plot_query_count(summary, out_path: Path):
    labels = [label for _, label in CASES]
    x = np.arange(len(CASES))
    width = 0.35

    slow_q = [summary[(c, "slow")]["queries"] for c, _ in CASES]
    fixed_q = [summary[(c, "fixed")]["queries"] for c, _ in CASES]

    fig, ax = plt.subplots(figsize=(8, 5))
    b1 = ax.bar(x - width / 2, slow_q, width, label="Before (Slow)", color="#d9534f")
    b2 = ax.bar(x + width / 2, fixed_q, width, label="After (Fixed)", color="#2e8b57")

    ax.set_title("SQL Queries Executed per HTTP Request - Lower is Better", fontweight="bold")
    ax.set_ylabel("SQL Queries / Request")
    ax.set_xticks(x)
    ax.set_xticklabels(labels)
    ax.set_ylim(0, max(slow_q + fixed_q) * 1.2)
    ax.grid(axis="y", linestyle="--", alpha=0.4)
    ax.legend()
    add_labels(ax, b1, fmt="{:.0f}")
    add_labels(ax, b2, fmt="{:.0f}")

    fig.tight_layout()
    out_path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(out_path, dpi=150)
    plt.close(fig)


def main():
    root = Path(__file__).resolve().parent.parent
    csv_path = root / "results" / "benchmark_results.csv"
    charts_dir = root / "docs" / "charts"

    summary = load_averages(csv_path)
    plot_latency(summary, charts_dir / "latency_p50_p95.png")
    plot_query_count(summary, charts_dir / "query_count.png")
    print(f"Generated charts in {charts_dir}")


if __name__ == "__main__":
    main()

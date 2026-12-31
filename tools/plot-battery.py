"""Plot matched, unplugged battery readings. This tool is separate from WinClipSync."""

import csv
import math
import sys
from collections import defaultdict
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt


def readings(path):
    devices = defaultdict(dict)
    pc_states = set()
    with path.open(encoding="utf-8-sig", newline="") as stream:
        for row in csv.DictReader(stream):
            device, condition = row["device"].strip(), row["condition"].strip()
            start, end = int(row["start_pct"]), int(row["end_pct"])
            hours = float(row["hours"])
            if not device or condition not in ("stopped", "enabled") or condition in devices[device]:
                raise ValueError("Use one stopped and one enabled row for each device.")
            if not 0 <= end <= start <= 100 or not math.isfinite(hours) or hours < 7.5:
                raise ValueError("Use valid unplugged levels and intervals of at least 7.5 hours.")
            pc_states.add(row["pc_state"].strip())
            devices[device][condition] = start, end, hours
    if not devices:
        raise ValueError("The CSV contains no battery readings.")
    if pc_states not in ({"off"}, {"awake"}):
        raise ValueError("Use the same PC state, off or awake, for every row in the figure.")
    for pair in devices.values():
        if set(pair) != {"stopped", "enabled"}:
            raise ValueError("Every device needs both measured conditions.")
        stopped, enabled = pair["stopped"], pair["enabled"]
        if abs(stopped[0] - enabled[0]) > 5 or abs(stopped[2] - enabled[2]) > 0.5:
            raise ValueError("Match starting charge within 5 points and durations within 30 minutes.")
    return devices, pc_states.pop()


def plot(devices, pc_state, output):
    plt.rcParams["svg.fonttype"] = "none"
    figure, axes = plt.subplots(1, len(devices), figsize=(4.5 * len(devices), 4.2), sharey=True, squeeze=False)
    pc_label = "PC shut down" if pc_state == "off" else "PC awake"
    figure.suptitle(f"Unplugged, screen-off battery drain · {pc_label}")
    for axis, (device, pair) in zip(axes[0], devices.items()):
        values = [pair["stopped"], pair["enabled"]]
        rates = [(start - end) * 8 / hours for start, end, hours in values]
        bars = axis.bar(["WinClipSync stopped", "WinClipSync enabled"], rates, color=["#637381", "#1769aa"], width=0.55)
        labels = [f"{rate:.1f} pp\n{start}% → {end}% · {hours:.2f} h"
                  for rate, (start, end, hours) in zip(rates, values)]
        axis.bar_label(bars, labels=labels, padding=4, fontsize=9)
        axis.set_title(device)
        axis.grid(axis="y", alpha=0.25)
        axis.set_axisbelow(True)
    axes[0][0].set_ylabel("Percentage points per 8 hours")
    largest = max((start - end) * 8 / hours for pair in devices.values() for start, end, hours in pair.values())
    axes[0][0].set_ylim(0, max(1, largest * 1.35))
    figure.tight_layout()
    figure.savefig(output)
    plt.close(figure)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit("Usage: python tools/plot-battery.py readings.csv battery-drain.svg")
    try:
        plot(*readings(Path(sys.argv[1])), Path(sys.argv[2]))
    except (ValueError, KeyError, OSError) as failure:
        sys.exit(f"Battery plot: {failure}")

// MultiFace by Naimat: Benchmark mode and the Autopilot Test Feed.
//
// Opens the self-driving test feed inside the profile, then samples CPU and
// RAM of the profile's processes (and, if asked, of another app by process
// name, such as ixBrowser) once a second until Stop.

import * as React from "react";
import { LuActivity, LuCopy, LuPlay, LuSquare } from "react-icons/lu";
import { SectionHeader } from "@/components/profile-info/draft-save-bar";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/checkbox";
import { Input } from "@/components/ui/input";
import {
  autoscrollStart,
  autoscrollStatus,
  autoscrollStop,
  type BenchResult,
  type BenchSample,
  type BenchStatus,
  type BenchSummary,
  benchError,
  benchHistory,
  benchStart,
  benchStatus,
  benchStop,
  feedBase,
  feedUrl,
} from "@/lib/multiface";
import { showErrorToast, showSuccessToast } from "@/lib/toast-utils";

function hms(s: number) {
  const h = Math.floor(s / 3600);
  const m = Math.floor(s / 60) % 60;
  return `${h}:${String(m).padStart(2, "0")}:${String(s % 60).padStart(2, "0")}`;
}

function Spark({
  data,
  pick,
  className,
}: {
  data: BenchSample[];
  pick: (s: BenchSample) => number;
  className: string;
}) {
  if (data.length < 2) return <div className="h-12" />;
  const vals = data.map(pick);
  const max = Math.max(...vals, 1);
  const pts = vals
    .map((v, i) => `${(i / (vals.length - 1)) * 300},${48 - (v / max) * 44}`)
    .join(" ");
  return (
    <svg
      viewBox="0 0 300 48"
      className="h-12 w-full"
      preserveAspectRatio="none"
      role="img"
      aria-label="graph"
    >
      <polyline
        points={pts}
        fill="none"
        strokeWidth={1.5}
        className={className}
      />
    </svg>
  );
}

function Stat({ label, value }: { label: string; value: string }) {
  return (
    <div className="flex flex-col rounded-md bg-foreground/5 px-3 py-2">
      <span className="text-muted-foreground text-xs">{label}</span>
      <span className="font-semibold tabular-nums">{value}</span>
    </div>
  );
}

function SummaryGrid({ s }: { s: BenchSummary }) {
  const fit =
    s.fit_by_ram != null && s.fit_by_cpu != null
      ? String(Math.min(s.fit_by_ram, s.fit_by_cpu))
      : (s.fit_by_ram ?? s.fit_by_cpu ?? "–").toString();
  return (
    <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
      <Stat label="CPU avg / p95" value={`${s.cpu_avg}% / ${s.cpu_p95}%`} />
      <Stat label="CPU max" value={`${s.cpu_max}%`} />
      <Stat label="RAM avg" value={`${Math.round(s.ram_avg_mb)} MB`} />
      <Stat label="RAM peak" value={`${Math.round(s.ram_peak_mb)} MB`} />
      <Stat
        label="RAM growth"
        value={`${s.ram_growth_mb >= 0 ? "+" : ""}${Math.round(s.ram_growth_mb)} MB`}
      />
      <Stat label="Processes" value={String(s.procs_max)} />
      <Stat label="Duration" value={hms(s.duration_s)} />
      <Stat label="Profiles that fit" value={fit} />
    </div>
  );
}

export function BenchmarkPanel({
  profileId,
  isRunning,
  openInProfile,
}: {
  profileId: string;
  isRunning: boolean;
  openInProfile: (url: string) => Promise<void>;
}) {
  const [mode, setMode] = React.useState<"yt" | "fb" | "mix">("yt");
  const [seed, setSeed] = React.useState(12345);
  const [wmin, setWmin] = React.useState(20);
  const [wmax, setWmax] = React.useState(180);
  const [mins, setMins] = React.useState(0);
  const [hd, setHd] = React.useState(false);
  const [measureThis, setMeasureThis] = React.useState(true);
  const [other, setOther] = React.useState("");
  const [label, setLabel] = React.useState("");
  const [status, setStatus] = React.useState<BenchStatus | null>(null);
  const [result, setResult] = React.useState<BenchResult | null>(null);
  const [history, setHistory] = React.useState<BenchSummary[]>([]);

  const [base, setBase] = React.useState("");
  const [scrollSpeed, setScrollSpeed] = React.useState(2);
  const [scrollPauses, setScrollPauses] = React.useState(true);
  const [scrolling, setScrolling] = React.useState<string | null>(null);
  React.useEffect(() => {
    void feedBase()
      .then(setBase)
      .catch(() => {});
    const t = window.setInterval(
      () =>
        void autoscrollStatus()
          .then(setScrolling)
          .catch(() => {}),
      1000,
    );
    return () => window.clearInterval(t);
  }, []);

  const url = feedUrl(base, {
    mode,
    seed,
    wmin,
    wmax,
    mins,
    q: hd ? "1080" : "720",
    autostart: true,
  });

  const refresh = React.useCallback(async () => {
    try {
      setStatus(await benchStatus());
    } catch {
      /* polling only */
    }
  }, []);

  React.useEffect(() => {
    void refresh();
    void benchHistory()
      .then(setHistory)
      .catch(() => {});
    const id = window.setInterval(() => void refresh(), 1000);
    return () => window.clearInterval(id);
  }, [refresh]);

  const start = async () => {
    try {
      setResult(null);
      await benchStart(
        measureThis ? [profileId] : [],
        other.trim() || null,
        label.trim() || null,
      );
      await refresh();
    } catch (e) {
      showErrorToast(benchError(e));
    }
  };

  const stop = async () => {
    try {
      const r = await benchStop();
      setResult(r);
      setHistory(await benchHistory());
      await refresh();
    } catch (e) {
      showErrorToast(benchError(e));
    }
  };

  const copy = async (text: string) => {
    await navigator.clipboard.writeText(text);
    showSuccessToast("Copied");
  };

  const running = status?.running ?? false;
  const recent = status?.recent ?? [];

  return (
    <div className="flex flex-col gap-3">
      <SectionHeader
        icon={<LuActivity className="size-4" />}
        title="Benchmark + Autopilot Test Feed"
      />
      <div className="flex flex-col gap-3 rounded-lg border bg-card p-3">
        <p className="text-muted-foreground text-sm">
          A self-driving test site: scrolls a feed, opens a random video,
          watches a random time, goes back, again. The same seed gives the same
          steps in every browser, so open the same link in ixBrowser (on this
          PC, while MultiFace is open) for a fair comparison.
        </p>
        <div className="grid grid-cols-2 gap-2 text-sm sm:grid-cols-3">
          <label className="flex flex-col gap-1">
            Mode
            <select
              className="h-9 rounded-md bg-foreground/5 px-2"
              value={mode}
              onChange={(e) => setMode(e.target.value as "yt" | "fb" | "mix")}
            >
              <option value="yt">YouTube-style</option>
              <option value="fb">Facebook-style</option>
              <option value="mix">Mixed</option>
            </select>
          </label>
          <div className="flex flex-col gap-1">
            Seed
            <Input
              type="number"
              value={seed}
              onChange={(e) => setSeed(Number(e.target.value) || 0)}
            />
          </div>
          <div className="flex flex-col gap-1">
            Stop after (min, 0 = never)
            <Input
              type="number"
              min={0}
              value={mins}
              onChange={(e) => setMins(Math.max(0, Number(e.target.value)))}
            />
          </div>
          <div className="flex flex-col gap-1">
            Watch min (s)
            <Input
              type="number"
              min={5}
              value={wmin}
              onChange={(e) => setWmin(Math.max(5, Number(e.target.value)))}
            />
          </div>
          <div className="flex flex-col gap-1">
            Watch max (s)
            <Input
              type="number"
              min={5}
              value={wmax}
              onChange={(e) => setWmax(Math.max(5, Number(e.target.value)))}
            />
          </div>
          <div className="flex items-center gap-2 pt-6">
            <Checkbox checked={hd} onCheckedChange={(v) => setHd(v === true)} />
            1080p videos
          </div>
        </div>
        <div className="flex flex-wrap gap-2">
          <Button
            size="sm"
            onClick={() => void openInProfile(url)}
            disabled={!isRunning}
            title={isRunning ? undefined : "Launch the profile first"}
          >
            <LuPlay className="size-4" /> Open feed in this profile
          </Button>
          <Button size="sm" variant="outline" onClick={() => void copy(url)}>
            <LuCopy className="size-4" /> Copy link (for ixBrowser)
          </Button>
        </div>

        <div className="flex flex-col gap-2 rounded-md bg-foreground/5 p-3 text-sm">
          <div className="font-medium">Auto-scroll (any page)</div>
          <p className="text-muted-foreground text-xs">
            Scrolls whatever page is open in this profile with the mouse wheel,
            like a person reading. Press Esc or Stop to end it. Windows only.
          </p>
          <div className="flex flex-wrap items-center gap-2">
            <select
              className="h-8 rounded-md bg-foreground/5 px-2"
              value={scrollSpeed}
              onChange={(e) => setScrollSpeed(Number(e.target.value))}
            >
              <option value={1}>Slow</option>
              <option value={2}>Medium</option>
              <option value={3}>Fast</option>
            </select>
            <div className="flex items-center gap-2">
              <Checkbox
                checked={scrollPauses}
                onCheckedChange={(v) => setScrollPauses(v === true)}
              />
              Random pauses
            </div>
            {scrolling === profileId ? (
              <Button
                size="sm"
                variant="destructive"
                onClick={() => void autoscrollStop()}
              >
                <LuSquare className="size-4" /> Stop scrolling
              </Button>
            ) : (
              <Button
                size="sm"
                disabled={!isRunning}
                onClick={async () => {
                  try {
                    await autoscrollStart(profileId, scrollSpeed, scrollPauses);
                  } catch (e) {
                    showErrorToast(String(e));
                  }
                }}
              >
                <LuPlay className="size-4" /> Start scrolling
              </Button>
            )}
          </div>
        </div>

        <div className="mt-2 grid grid-cols-1 gap-2 text-sm sm:grid-cols-3">
          <div className="flex items-center gap-2">
            <Checkbox
              checked={measureThis}
              onCheckedChange={(v) => setMeasureThis(v === true)}
            />
            Measure this profile
          </div>
          <Input
            placeholder="Also measure app by process name, e.g. ixbrowser"
            value={other}
            onChange={(e) => setOther(e.target.value)}
          />
          <Input
            placeholder="Run name, e.g. MultiFace 3 tabs"
            value={label}
            onChange={(e) => setLabel(e.target.value)}
          />
        </div>
        <div className="flex flex-wrap items-center gap-2">
          {running ? (
            <Button size="sm" variant="destructive" onClick={() => void stop()}>
              <LuSquare className="size-4" /> Stop and summarise
            </Button>
          ) : (
            <Button size="sm" onClick={() => void start()}>
              <LuActivity className="size-4" /> Start measuring
            </Button>
          )}
          {running && status && (
            <span className="text-muted-foreground text-sm tabular-nums">
              {status.label} · {hms(status.elapsed_s)} · CPU{" "}
              {status.last?.cpu_pct.toFixed(1) ?? "–"}% · RAM{" "}
              {Math.round(status.last?.ram_mb ?? 0)} MB ·{" "}
              {status.last?.procs ?? 0} processes
            </span>
          )}
        </div>

        {running && (
          <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
            <div>
              <span className="text-muted-foreground text-xs">
                CPU % (last 5 min)
              </span>
              <Spark
                data={recent}
                pick={(s) => s.cpu_pct}
                className="stroke-chart-1"
              />
            </div>
            <div>
              <span className="text-muted-foreground text-xs">
                RAM MB (last 5 min)
              </span>
              <Spark
                data={recent}
                pick={(s) => s.ram_mb}
                className="stroke-chart-2"
              />
            </div>
          </div>
        )}
        {running && status?.summary && <SummaryGrid s={status.summary} />}

        {result && (
          <div className="flex flex-col gap-2">
            <SummaryGrid s={result.summary} />
            <div className="flex flex-wrap gap-2">
              <Button
                size="sm"
                variant="outline"
                onClick={() => void copy(result.report)}
              >
                <LuCopy className="size-4" /> Copy report
              </Button>
              <Button
                size="sm"
                variant="outline"
                onClick={() => void copy(result.csv)}
              >
                <LuCopy className="size-4" /> Copy CSV
              </Button>
            </div>
            {result.saved_to && (
              <span className="text-muted-foreground break-all text-xs">
                Saved: {result.saved_to}
              </span>
            )}
          </div>
        )}

        {history.length > 0 && (
          <div className="flex flex-col gap-1 text-sm">
            <span className="text-muted-foreground text-xs">Earlier runs</span>
            <table className="w-full text-left tabular-nums">
              <thead className="text-muted-foreground text-xs">
                <tr>
                  <th>Run</th>
                  <th>Time</th>
                  <th>CPU avg</th>
                  <th>RAM avg</th>
                  <th>RAM peak</th>
                </tr>
              </thead>
              <tbody>
                {history.map((h, i) => (
                  <tr key={`${h.label}-${i}`}>
                    <td>{h.label}</td>
                    <td>{hms(h.duration_s)}</td>
                    <td>{h.cpu_avg}%</td>
                    <td>{Math.round(h.ram_avg_mb)} MB</td>
                    <td>{Math.round(h.ram_peak_mb)} MB</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </div>
  );
}

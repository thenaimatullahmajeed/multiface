// MultiFace by Naimat: Repost. The office's Instagram or TikTok videos,
// ready every day, inserted with one click inside YouTube Studio and
// Facebook's reel composer (the panel there comes from this profile's
// MultiFace extension). Publishing stays manual.

import { open as openDialog } from "@tauri-apps/plugin-dialog";
import * as React from "react";
import {
  LuChevronDown,
  LuDownload,
  LuFolderOpen,
  LuLogIn,
  LuPlus,
  LuRefreshCw,
  LuRepeat,
  LuTrash2,
} from "react-icons/lu";
import { SectionHeader } from "@/components/profile-info/draft-save-bar";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/checkbox";
import { Input } from "@/components/ui/input";
import {
  type AccountCheck,
  type GlobalView,
  globalGet,
  globalSet,
  groqAddKey,
  groqRemoveKey,
  groqTestKey,
  PRESET_LABEL,
  type Preset,
  progressLabel,
  type RepostProgress,
  type RepostSettings,
  type RepostView,
  repostCheckAccount,
  repostError,
  repostGet,
  repostRefresh,
  repostSet,
} from "@/lib/repost";
import { showErrorToast, showSuccessToast } from "@/lib/toast-utils";

const CHAINS: Record<Preset, Preset[]> = {
  recent: ["recent", "recent_hits", "all_time"],
  recent_hits: ["recent_hits", "recent", "all_time"],
  all_time: ["all_time", "recent_hits", "recent"],
  hidden_gems: ["hidden_gems", "recent_hits", "all_time"],
};

function AllProfilesSettings() {
  const [open, setOpen] = React.useState(false);
  const [g, setG] = React.useState<GlobalView | null>(null);
  const [label, setLabel] = React.useState("");
  const [key, setKey] = React.useState("");

  React.useEffect(() => {
    void globalGet().then(setG);
  }, []);
  if (!g) return null;

  return (
    <div className="rounded-lg border bg-card text-sm">
      <button
        type="button"
        className="flex w-full items-center justify-between p-3 font-medium"
        onClick={() => setOpen(!open)}
      >
        Settings for all profiles (videos folder, Groq keys)
        <LuChevronDown
          className={`size-4 transition-transform ${open ? "rotate-180" : ""}`}
        />
      </button>
      {open && (
        <div className="flex flex-col gap-2 border-t p-3">
          <div className="flex items-center gap-2">
            <span className="min-w-0 flex-1 truncate text-muted-foreground">
              Videos are saved in: {g.root}\MultiFace Videos
            </span>
            <Button
              size="sm"
              variant="outline"
              onClick={async () => {
                const picked = await openDialog({ directory: true });
                if (typeof picked === "string")
                  setG(await globalSet(picked, g.groq_model, g.shortcut));
              }}
            >
              <LuFolderOpen className="size-4" /> Change
            </Button>
          </div>
          <div className="mt-2 font-medium">
            Groq keys{" "}
            <span className="font-normal text-muted-foreground text-xs">
              (optional — better titles; without a key the caption is used)
            </span>
          </div>
          {g.groq_keys.map((k, i) => (
            <div key={`${k.label}-${i}`} className="flex items-center gap-2">
              <span className="flex-1">
                {k.label}{" "}
                <span className="text-muted-foreground text-xs">
                  {k.resting_until * 1000 > Date.now()
                    ? `· limit reached, back at ${new Date(k.resting_until * 1000).toLocaleTimeString()}`
                    : k.last_error
                      ? `· ${k.last_error}`
                      : "· ready"}
                </span>
              </span>
              <Button
                size="sm"
                variant="outline"
                className="h-7"
                onClick={async () => {
                  try {
                    await groqTestKey(i);
                    showSuccessToast(`${k.label}: key works`);
                  } catch (e) {
                    showErrorToast(repostError(e));
                  }
                }}
              >
                Test
              </Button>
              <Button
                size="sm"
                variant="outline"
                className="h-7"
                onClick={async () => setG(await groqRemoveKey(i))}
              >
                <LuTrash2 className="size-3" />
              </Button>
            </div>
          ))}
          <div className="grid grid-cols-1 gap-2 sm:grid-cols-[1fr_2fr_auto]">
            <Input
              placeholder="Name (e.g. Naimat)"
              value={label}
              onChange={(e) => setLabel(e.target.value)}
            />
            <Input
              type="password"
              placeholder="gsk_… key"
              value={key}
              onChange={(e) => setKey(e.target.value)}
            />
            <Button
              size="sm"
              disabled={!key}
              onClick={async () => {
                try {
                  setG(await groqAddKey(label, key));
                  setLabel("");
                  setKey("");
                } catch (e) {
                  showErrorToast(repostError(e));
                }
              }}
            >
              <LuPlus className="size-4" /> Add key
            </Button>
          </div>
        </div>
      )}
    </div>
  );
}

function ProgressCard({
  progress,
  error,
}: {
  progress: RepostProgress;
  error: string | null;
}) {
  const label = progressLabel(progress);
  const active = ["checking", "reading", "preparing"].includes(progress.stage);
  if (!label && !error) return null;
  return (
    <div className="flex flex-col gap-1.5">
      {label && (
        <div className="flex items-center justify-between gap-2 text-xs">
          <span
            className={
              progress.stage === "ready"
                ? "text-success"
                : progress.stage === "open_profile"
                  ? "text-warning"
                  : "text-foreground"
            }
          >
            {label}
          </span>
          {progress.stage !== "open_profile" && (
            <span className="text-muted-foreground tabular-nums">
              {progress.percent}%
            </span>
          )}
        </div>
      )}
      {progress.stage !== "open_profile" &&
        progress.stage !== "error" &&
        label && (
          <div className="h-1.5 overflow-hidden rounded-full bg-foreground/10">
            <div
              className={`h-full rounded-full transition-all duration-500 ${progress.stage === "ready" ? "bg-success" : "bg-primary"} ${active ? "animate-pulse" : ""}`}
              style={{
                width: `${Math.max(progress.percent, active ? 4 : 0)}%`,
              }}
            />
          </div>
        )}
      {error && (
        <p
          className={`text-xs ${error.includes("WAIT_BROWSER") ? "text-muted-foreground" : "text-destructive"}`}
        >
          {repostError(error)}
        </p>
      )}
    </div>
  );
}

export function RepostPanel({
  profileId,
  openInProfile,
}: {
  profileId: string;
  openInProfile: (url: string) => Promise<void>;
}) {
  const [view, setView] = React.useState<RepostView | null>(null);
  const [draft, setDraft] = React.useState<RepostSettings | null>(null);
  const [dirty, setDirty] = React.useState(false);
  const [check, setCheck] = React.useState<AccountCheck | null>(null);
  const [checking, setChecking] = React.useState(false);
  const source = draft?.source ?? "instagram";
  const username = draft?.username ?? "";

  React.useEffect(() => {
    if (!username.trim()) {
      setCheck(null);
      return;
    }
    let live = true;
    const t = window.setTimeout(async () => {
      setChecking(true);
      try {
        const r = await repostCheckAccount(profileId, source, username);
        if (live) setCheck(r);
      } finally {
        if (live) setChecking(false);
      }
    }, 900);
    return () => {
      live = false;
      window.clearTimeout(t);
    };
  }, [source, username, profileId]);

  // The open browser answers within half a minute: ask again until it has.
  const waitingForBrowser = Boolean(check?.error?.includes("_IN_BROWSER"));
  React.useEffect(() => {
    if (!waitingForBrowser || !username.trim()) return;
    const id = window.setInterval(async () => {
      const r = await repostCheckAccount(profileId, source, username);
      setCheck(r);
    }, 5000);
    return () => window.clearInterval(id);
  }, [waitingForBrowser, source, username, profileId]);

  // Found in the browser: Repost turns on by itself and starts at once.
  const started = React.useRef("");
  React.useEffect(() => {
    if (!check?.found || !draft || !view) return;
    if (started.current === check.username) return;
    if (view.settings.enabled && view.settings.username === check.username)
      return;
    if (!draft.youtube && !draft.facebook) return;
    started.current = check.username;
    void repostSet(profileId, {
      ...draft,
      username: check.username,
      enabled: true,
    })
      .then((v) => {
        setView(v);
        setDraft(v.settings);
        setDirty(false);
      })
      .catch((e) => showErrorToast(repostError(e)));
  }, [check, draft, view, profileId]);

  const load = React.useCallback(async () => {
    const v = await repostGet(profileId);
    setView(v);
    setDraft((d) => d ?? v.settings);
  }, [profileId]);

  React.useEffect(() => {
    void load();
    const id = window.setInterval(() => void load(), 2000);
    return () => window.clearInterval(id);
  }, [load]);

  if (!view || !draft) return null;
  const set = (patch: Partial<RepostSettings>) => {
    setDraft({ ...draft, ...patch });
    setDirty(true);
  };
  const first = draft.rule.chain[0] ?? "recent";
  const site = draft.source === "tiktok" ? "TikTok" : "Instagram";
  const loginUrl =
    draft.source === "tiktok"
      ? "https://www.tiktok.com/login"
      : "https://www.instagram.com/accounts/login/";
  const ready = view.queue.filter(
    (q) => q.stage === "ready" && q.checker_ok,
  ).length;

  const save = async (next: RepostSettings) => {
    try {
      const v = await repostSet(profileId, next);
      setView(v);
      setDraft(v.settings);
      setDirty(false);
      showSuccessToast("Saved");
    } catch (e) {
      showErrorToast(repostError(e));
    }
  };

  return (
    <div className="flex flex-col gap-3">
      <SectionHeader icon={<LuRepeat className="size-4" />} title="Repost" />

      <div className="flex flex-col gap-3 rounded-lg border bg-card p-4 text-sm">
        <div className="flex flex-col gap-1">
          <span className="font-medium">Office Instagram / TikTok account</span>
          <Input
            placeholder="Paste the account link or @username"
            value={draft.username}
            onChange={(e) => {
              const v = e.target.value;
              set({
                username: v,
                source: /tiktok\.com/i.test(v)
                  ? "tiktok"
                  : /instagram\.com/i.test(v)
                    ? "instagram"
                    : draft.source,
              });
            }}
          />
          {draft.username.trim() && (
            <div className="text-xs">
              {checking ? (
                <span className="text-muted-foreground">Checking…</span>
              ) : check?.found ? (
                <span className="text-success">
                  ✓ Found {site} @{check.username}
                  {check.full_name ? ` — ${check.full_name}` : ""}
                  {check.posts ? ` · ${check.posts} posts` : ""}
                  {check.is_private && !check.followed
                    ? " · private: the testing account must follow it"
                    : ""}
                </span>
              ) : check?.error ? (
                <span
                  className={`flex flex-wrap items-center gap-2 ${check.error.includes("_IN_BROWSER") ? "text-muted-foreground" : "text-destructive"}`}
                >
                  {repostError(check.error)}
                  {check.error.includes("NOT_SIGNED_IN") && (
                    <Button
                      size="sm"
                      variant="outline"
                      className="h-7"
                      onClick={() => void openInProfile(loginUrl)}
                    >
                      <LuLogIn className="size-3" /> Sign in to {site}
                    </Button>
                  )}
                </span>
              ) : null}
            </div>
          )}
        </div>

        <div className="flex flex-wrap items-center gap-4">
          <span className="font-medium">Post to</span>
          <div className="flex items-center gap-2">
            <Checkbox
              checked={draft.youtube}
              onCheckedChange={(v) => set({ youtube: v === true })}
            />
            YouTube
          </div>
          <div className="flex items-center gap-2">
            <Checkbox
              checked={draft.facebook}
              onCheckedChange={(v) => set({ facebook: v === true })}
            />
            Facebook
          </div>
          <select
            className="h-8 rounded-md bg-foreground/5 px-2"
            value={draft.rule.per_day}
            onChange={(e) =>
              set({ rule: { ...draft.rule, per_day: Number(e.target.value) } })
            }
          >
            {[1, 2, 3, 4, 5, 6, 8, 10].map((n) => (
              <option key={n} value={n}>
                {n} a day
              </option>
            ))}
          </select>
        </div>

        <details>
          <summary className="cursor-pointer select-none text-muted-foreground text-xs">
            Options (which videos, Shorts only, title style)
          </summary>
          <div className="mt-2 flex flex-col gap-2">
            <select
              className="h-9 rounded-md bg-foreground/5 px-2"
              value={first}
              onChange={(e) =>
                set({
                  rule: {
                    ...draft.rule,
                    chain: CHAINS[e.target.value as Preset],
                  },
                })
              }
            >
              {(Object.keys(PRESET_LABEL) as Preset[]).map((p) => (
                <option key={p} value={p}>
                  {PRESET_LABEL[p]}
                </option>
              ))}
            </select>
            <div className="flex flex-wrap gap-4">
              <div className="flex items-center gap-2">
                <Checkbox
                  checked={draft.rule.shorts_only}
                  onCheckedChange={(v) =>
                    set({ rule: { ...draft.rule, shorts_only: v === true } })
                  }
                />
                Only Shorts (≤ 3 min)
              </div>
              <div className="flex items-center gap-2">
                <Checkbox
                  checked={draft.rule.mix}
                  onCheckedChange={(v) =>
                    set({ rule: { ...draft.rule, mix: v === true } })
                  }
                />
                Mix (one of each kind)
              </div>
            </div>
            <Input
              placeholder="Title style (optional), e.g. Tech tutorials, friendly"
              value={draft.style}
              onChange={(e) => set({ style: e.target.value })}
            />
          </div>
        </details>
      </div>

      <div className="flex flex-wrap items-center gap-2">
        <Button
          disabled={
            !draft.username.trim() || (!draft.youtube && !draft.facebook)
          }
          onClick={() => void save({ ...draft, enabled: true })}
        >
          {view.settings.enabled
            ? dirty
              ? "Save changes"
              : "Saved ✓"
            : "Turn on Repost"}
        </Button>
        {view.settings.enabled && (
          <Button
            variant="outline"
            onClick={() => void save({ ...draft, enabled: false })}
          >
            Turn off
          </Button>
        )}
        {view.settings.enabled && (
          <Button
            variant="outline"
            disabled={view.busy}
            onClick={async () => {
              try {
                setView(await repostRefresh(profileId, true));
              } catch (e) {
                showErrorToast(repostError(e));
              }
            }}
          >
            {view.busy ? (
              <LuRefreshCw className="size-4 animate-spin" />
            ) : (
              <LuDownload className="size-4" />
            )}{" "}
            Get today's videos now
          </Button>
        )}
      </div>

      {(view.settings.enabled || draft.username.trim()) && (
        <div className="flex flex-col gap-2 rounded-lg border bg-card p-3 text-sm">
          <div className="font-medium">
            Today: {ready} ready of {view.queue.length}
            <span className="font-normal text-muted-foreground text-xs">
              {" "}
              · {view.known_posts} posts known
            </span>
          </div>
          <ProgressCard progress={view.progress} error={view.last_error} />
          <div className="mt-2 flex flex-col gap-1">
            {view.queue.map((q) => (
              <div key={q.id} className="flex items-center gap-2 text-xs">
                <span className="min-w-0 flex-1 truncate">{q.title}</span>
                <span
                  className={
                    q.stage === "ready" && q.checker_ok
                      ? "text-success"
                      : q.stage === "failed"
                        ? "text-destructive"
                        : "text-warning"
                  }
                >
                  {q.stage === "ready" && q.checker_ok
                    ? "ready"
                    : q.stage === "failed"
                      ? repostError(q.error ?? "failed")
                      : q.stage === "downloading"
                        ? `${Math.round(q.progress * 100)}%`
                        : q.stage}
                </span>
                <span className="text-muted-foreground">
                  {q.uploaded
                    .map((d) => (d === "youtube" ? "YT✓" : "FB✓"))
                    .join(" ")}
                </span>
              </div>
            ))}
          </div>
        </div>
      )}

      <AllProfilesSettings />
    </div>
  );
}

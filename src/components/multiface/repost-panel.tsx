// MultiFace by Naimat: Repost. Today's videos from the office's Instagram or
// TikTok, cleaned of every trace of where they came from, ready to drag into
// YouTube Studio or Facebook's reel composer. Uploading stays manual.

import { startDrag } from "@crabnebula/tauri-plugin-drag";
import { invoke } from "@tauri-apps/api/core";
import { open as openDialog } from "@tauri-apps/plugin-dialog";
import * as React from "react";
import {
  LuCheck,
  LuCopy,
  LuDownload,
  LuFolderOpen,
  LuGripVertical,
  LuPlus,
  LuRefreshCw,
  LuRepeat,
  LuTrash2,
  LuUndo2,
} from "react-icons/lu";
import { SectionHeader } from "@/components/profile-info/draft-save-bar";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/checkbox";
import { Input } from "@/components/ui/input";
import {
  type Destination,
  type GlobalView,
  globalGet,
  globalSet,
  groqAddKey,
  groqRemoveKey,
  groqTestKey,
  PRESET_LABEL,
  type Preset,
  type QueueItem,
  type RepostSettings,
  type RepostView,
  repostChooseTitle,
  repostError,
  repostGet,
  repostMark,
  repostRefresh,
  repostSet,
  repostThumb,
} from "@/lib/repost";
import { showErrorToast, showSuccessToast } from "@/lib/toast-utils";

const CHAINS: Record<Preset, Preset[]> = {
  recent: ["recent", "recent_hits", "all_time"],
  recent_hits: ["recent_hits", "recent", "all_time"],
  all_time: ["all_time", "recent_hits", "recent"],
  hidden_gems: ["hidden_gems", "recent_hits", "all_time"],
};

async function copy(text: string, what: string) {
  await navigator.clipboard.writeText(text);
  showSuccessToast(`${what} copied`);
}

function Thumb({ path }: { path: string | null }) {
  const [src, setSrc] = React.useState<string | null>(null);
  React.useEffect(() => {
    if (!path) return;
    void repostThumb(path).then(setSrc);
  }, [path]);
  return src ? (
    <img src={src} alt="" className="h-24 w-16 rounded-md object-cover" />
  ) : (
    <div className="h-24 w-16 rounded-md bg-foreground/10" />
  );
}

export function RepostQueue({
  profileId,
  view,
  onView,
}: {
  profileId: string;
  view: RepostView;
  onView: (v: RepostView) => void;
}) {
  const enabled: Destination[] = [
    ...(view.settings.youtube ? (["youtube"] as const) : []),
    ...(view.settings.facebook ? (["facebook"] as const) : []),
  ];
  const [showUploaded, setShowUploaded] = React.useState(false);
  const items = view.queue.filter(
    (q) => showUploaded || !enabled.every((d) => q.uploaded.includes(d)),
  );

  const drag = async (q: QueueItem) => {
    if (!q.file || !q.checker_ok) return;
    try {
      await startDrag({ item: [q.file], icon: q.thumb_file ?? q.file });
    } catch (e) {
      showErrorToast(String(e));
    }
  };

  const mark = async (q: QueueItem, d: Destination, on: boolean) => {
    try {
      onView(await repostMark(profileId, q.id, d, on));
    } catch (e) {
      showErrorToast(repostError(e));
    }
  };

  return (
    <div className="flex flex-col gap-2">
      <div className="flex items-center gap-2 text-muted-foreground text-xs">
        <Checkbox
          checked={showUploaded}
          onCheckedChange={(v) => setShowUploaded(v === true)}
        />
        Show uploaded
      </div>
      {items.length === 0 && (
        <p className="text-muted-foreground text-sm">
          No videos waiting. They come when the profile opens, once a day.
        </p>
      )}
      {items.map((q) => {
        const ready = q.stage === "ready" && q.checker_ok;
        return (
          <div key={q.id} className="flex gap-3 rounded-lg border bg-card p-2">
            <button
              type="button"
              title="Drag into YouTube or Facebook"
              className={`flex items-center rounded-md px-1 ${ready ? "cursor-grab hover:bg-foreground/5" : "opacity-30"}`}
              disabled={!ready}
              onMouseDown={(e) => {
                e.preventDefault();
                void drag(q);
              }}
            >
              <LuGripVertical className="size-4" />
            </button>
            <Thumb path={q.thumb_file} />
            <div className="flex min-w-0 flex-1 flex-col gap-1 text-sm">
              <div className="truncate font-medium">{q.title}</div>
              <div className="text-muted-foreground text-xs">
                {q.views.toLocaleString()} views · {Math.round(q.duration_s)}s
                {q.duration_s <= 180 ? " · Shorts" : ""}
                {q.picked_day ? ` · ${q.picked_day}` : ""}
              </div>
              {q.stage === "downloading" && (
                <div className="h-1.5 w-full overflow-hidden rounded bg-foreground/10">
                  <div
                    className="h-full bg-primary"
                    style={{ width: `${Math.round(q.progress * 100)}%` }}
                  />
                </div>
              )}
              <div className="text-xs">
                {q.stage === "ready" && q.checker_ok && (
                  <span className="text-success">
                    ✓ Clean — drag into YouTube / Facebook
                  </span>
                )}
                {q.stage === "cleaning" && <span>Cleaning metadata…</span>}
                {q.stage === "waiting" && (
                  <span className="text-muted-foreground">Waiting…</span>
                )}
                {q.stage === "downloading" && (
                  <span>Downloading {Math.round(q.progress * 100)}%</span>
                )}
                {q.stage === "failed" && (
                  <span className="text-destructive">
                    {repostError(q.error ?? "")}
                  </span>
                )}
              </div>
              {q.titles.length > 1 && (
                <select
                  className="h-8 rounded-md bg-foreground/5 px-2 text-xs"
                  value={q.title}
                  onChange={async (e) => {
                    try {
                      onView(
                        await repostChooseTitle(
                          profileId,
                          q.id,
                          e.target.value,
                        ),
                      );
                    } catch (err) {
                      showErrorToast(repostError(err));
                    }
                  }}
                >
                  {q.titles.map((t) => (
                    <option key={t} value={t}>
                      {t}
                    </option>
                  ))}
                </select>
              )}
              <div className="flex flex-wrap gap-1">
                <Button
                  size="sm"
                  variant="outline"
                  className="h-7 px-2 text-xs"
                  onClick={() => void copy(q.title, "Title")}
                >
                  <LuCopy className="size-3" /> Title
                </Button>
                <Button
                  size="sm"
                  variant="outline"
                  className="h-7 px-2 text-xs"
                  onClick={() =>
                    void copy(q.youtube_description, "YouTube description")
                  }
                >
                  <LuCopy className="size-3" /> YT description
                </Button>
                <Button
                  size="sm"
                  variant="outline"
                  className="h-7 px-2 text-xs"
                  onClick={() => void copy(q.facebook_title, "Facebook title")}
                >
                  <LuCopy className="size-3" /> FB title
                </Button>
                <Button
                  size="sm"
                  variant="outline"
                  className="h-7 px-2 text-xs"
                  onClick={() =>
                    void copy(q.facebook_description, "Facebook description")
                  }
                >
                  <LuCopy className="size-3" /> FB description
                </Button>
                {q.hashtags.length > 0 && (
                  <Button
                    size="sm"
                    variant="outline"
                    className="h-7 px-2 text-xs"
                    onClick={() => void copy(q.hashtags.join(" "), "Hashtags")}
                  >
                    <LuCopy className="size-3" /> #
                  </Button>
                )}
              </div>
              <div className="flex flex-wrap gap-1">
                {enabled.map((d) => {
                  const on = q.uploaded.includes(d);
                  return (
                    <Button
                      key={d}
                      size="sm"
                      variant={on ? "default" : "outline"}
                      className="h-7 px-2 text-xs"
                      disabled={!ready && !on}
                      onClick={() => void mark(q, d, !on)}
                    >
                      {on ? (
                        <LuUndo2 className="size-3" />
                      ) : (
                        <LuCheck className="size-3" />
                      )}{" "}
                      {d === "youtube" ? "YT" : "FB"}{" "}
                      {on ? "uploaded" : "mark uploaded"}
                    </Button>
                  );
                })}
              </div>
            </div>
          </div>
        );
      })}
    </div>
  );
}

function GlobalSettings() {
  const [g, setG] = React.useState<GlobalView | null>(null);
  const [label, setLabel] = React.useState("");
  const [key, setKey] = React.useState("");
  const [model, setModel] = React.useState("");
  const [models, setModels] = React.useState<string[]>([]);

  React.useEffect(() => {
    void globalGet().then((v) => {
      setG(v);
      setModel(v.groq_model);
    });
  }, []);
  if (!g) return null;

  const save = async (root: string, m: string) => {
    try {
      setG(await globalSet(root, m, g.shortcut));
    } catch (e) {
      showErrorToast(repostError(e));
    }
  };

  return (
    <div className="flex flex-col gap-2 rounded-lg border bg-card p-3 text-sm">
      <div className="font-medium">All profiles</div>
      <div className="flex items-center gap-2">
        <span className="min-w-0 flex-1 truncate text-muted-foreground">
          Videos folder: {g.root ? `${g.root}\\MultiFace Videos` : "not chosen"}
        </span>
        <Button
          size="sm"
          variant="outline"
          onClick={async () => {
            const picked = await openDialog({ directory: true });
            if (typeof picked === "string") await save(picked, model);
          }}
        >
          <LuFolderOpen className="size-4" /> Choose
        </Button>
      </div>
      <div className="mt-1 font-medium">Groq keys (better titles)</div>
      {g.groq_keys.map((k, i) => (
        <div key={`${k.label}-${i}`} className="flex items-center gap-2">
          <span className="flex-1">
            {k.label}{" "}
            <span className="text-muted-foreground text-xs">
              {k.resting_until * 1000 > Date.now()
                ? `· resting until ${new Date(k.resting_until * 1000).toLocaleTimeString()}`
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
                const list = await groqTestKey(i);
                setModels(list);
                showSuccessToast(`${k.label} works (${list.length} models)`);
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
          <LuPlus className="size-4" /> Add
        </Button>
      </div>
      <div className="flex items-center gap-2">
        <span className="text-muted-foreground text-xs">Model</span>
        <select
          className="h-8 flex-1 rounded-md bg-foreground/5 px-2 text-xs"
          value={model}
          onChange={async (e) => {
            setModel(e.target.value);
            await save(g.root, e.target.value);
          }}
        >
          <option value="">Automatic</option>
          {[...new Set([model, ...models].filter(Boolean))].map((m) => (
            <option key={m} value={m}>
              {m}
            </option>
          ))}
        </select>
      </div>
      <p className="text-muted-foreground text-xs">
        When a key hits its limit the next one is used. No key or no answer: the
        cleaned caption is used.
      </p>
    </div>
  );
}

export function RepostPanel({ profileId }: { profileId: string }) {
  const [view, setView] = React.useState<RepostView | null>(null);
  const [draft, setDraft] = React.useState<RepostSettings | null>(null);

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
  const set = (patch: Partial<RepostSettings>) =>
    setDraft({ ...draft, ...patch });
  const first = draft.rule.chain[0] ?? "recent";

  return (
    <div className="flex flex-col gap-3">
      <SectionHeader
        icon={<LuRepeat className="size-4" />}
        title="Repost (Instagram / TikTok → YouTube / Facebook)"
      />
      <GlobalSettings />
      <div className="flex flex-col gap-2 rounded-lg border bg-card p-3 text-sm">
        <div className="flex items-center gap-2 font-medium">
          <Checkbox
            checked={draft.enabled}
            onCheckedChange={(v) => set({ enabled: v === true })}
          />
          Prepare videos when this profile opens
        </div>
        <div className="grid grid-cols-1 gap-2 sm:grid-cols-3">
          <select
            className="h-9 rounded-md bg-foreground/5 px-2"
            value={draft.source}
            onChange={(e) =>
              set({ source: e.target.value as RepostSettings["source"] })
            }
          >
            <option value="instagram">Instagram</option>
            <option value="tiktok">TikTok</option>
          </select>
          <Input
            placeholder="Office account username"
            value={draft.username}
            onChange={(e) => set({ username: e.target.value })}
          />
          <select
            className="h-9 rounded-md bg-foreground/5 px-2"
            value={draft.rule.per_day}
            onChange={(e) =>
              set({ rule: { ...draft.rule, per_day: Number(e.target.value) } })
            }
          >
            {[1, 2, 3, 4, 5].map((n) => (
              <option key={n} value={n}>
                {n} video{n > 1 ? "s" : ""} a day
              </option>
            ))}
          </select>
        </div>
        <div className="flex flex-wrap gap-4">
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
          <div className="flex items-center gap-2">
            <Checkbox
              checked={draft.rule.mix}
              onCheckedChange={(v) =>
                set({ rule: { ...draft.rule, mix: v === true } })
              }
            />
            Mix (one from each rule)
          </div>
          <div className="flex items-center gap-2">
            <Checkbox
              checked={draft.rule.shorts_only}
              onCheckedChange={(v) =>
                set({ rule: { ...draft.rule, shorts_only: v === true } })
              }
            />
            Shorts only (≤ 3 min)
          </div>
        </div>
        <div className="grid grid-cols-1 gap-2 sm:grid-cols-3">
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
          <Input
            type="number"
            min={0}
            placeholder="Min views"
            value={draft.rule.min_views || ""}
            onChange={(e) =>
              set({
                rule: {
                  ...draft.rule,
                  min_views: Math.max(0, Number(e.target.value) || 0),
                },
              })
            }
          />
          <Input
            placeholder="Skip words (comma separated)"
            value={draft.rule.skip_words.join(", ")}
            onChange={(e) =>
              set({
                rule: {
                  ...draft.rule,
                  skip_words: e.target.value
                    .split(",")
                    .map((w) => w.trim())
                    .filter(Boolean),
                },
              })
            }
          />
        </div>
        <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
          <Input
            placeholder="Channel style for titles (e.g. Tech tutorials, friendly)"
            value={draft.style}
            onChange={(e) => set({ style: e.target.value })}
          />
          <Input
            placeholder="Title language (empty = caption's language)"
            value={draft.language}
            onChange={(e) => set({ language: e.target.value })}
          />
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <Button
            size="sm"
            onClick={async () => {
              const v = await repostSet(profileId, draft);
              setView(v);
              setDraft(v.settings);
              showSuccessToast("Repost settings saved");
            }}
          >
            Save
          </Button>
          <Button
            size="sm"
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
            Get videos now
          </Button>
          <Button
            size="sm"
            variant="outline"
            onClick={() => void invoke("multiface_panel_open", { profileId })}
          >
            Open side panel
          </Button>
          <span className="text-muted-foreground text-xs">
            {view.known_posts} posts known
            {view.folder ? ` · ${view.folder}` : ""}
          </span>
        </div>
        <p className="text-muted-foreground text-xs">
          Uses this profile's own login (open the site once in this profile and
          sign in with the testing account) and its proxy. Every file is cleaned
          and checked before it can be dragged.
        </p>
      </div>
      <RepostQueue profileId={profileId} view={view} onView={setView} />
    </div>
  );
}

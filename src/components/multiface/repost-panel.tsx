// MultiFace by Naimat: Repost. Open the office's own Instagram or TikTok in
// the profile, choose YouTube, Facebook or both on a video, and it waits in
// the upload page with its title, description and hashtags. This panel shows
// what was sent, what was published, and whether the profile is ready to work.

import { open as openDialog } from "@tauri-apps/plugin-dialog";
import * as React from "react";
import {
  LuChevronDown,
  LuExternalLink,
  LuFacebook,
  LuFolderOpen,
  LuInstagram,
  LuMusic2,
  LuPlus,
  LuTrash2,
  LuX,
  LuYoutube,
} from "react-icons/lu";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/checkbox";
import { Input } from "@/components/ui/input";
import { useVisibleInterval } from "@/hooks/use-visible-interval";
import {
  accountAdd,
  accountLink,
  accountRemove,
  type GlobalView,
  globalGet,
  globalSet,
  groqAddKey,
  groqRemoveKey,
  groqTestKey,
  type QueueItem,
  type RecordLine,
  type RepostSettings,
  type RepostView,
  repostError,
  repostGet,
  repostRecord,
  repostRemove,
  repostSet,
  weekly,
} from "@/lib/repost";
import { showErrorToast, showSuccessToast } from "@/lib/toast-utils";

function Fold({
  title,
  children,
}: {
  title: string;
  children: React.ReactNode;
}) {
  const [open, setOpen] = React.useState(false);
  return (
    <div className="rounded-xl border bg-card text-sm">
      <button
        type="button"
        aria-expanded={open}
        className="flex w-full items-center justify-between p-3 font-medium"
        onClick={() => setOpen(!open)}
      >
        {title}
        <LuChevronDown
          className={`size-4 transition-transform ${open ? "rotate-180" : ""}`}
        />
      </button>
      {open && (
        <div className="flex flex-col gap-3 border-t p-3">{children}</div>
      )}
    </div>
  );
}

function AllProfilesSettings() {
  const [g, setG] = React.useState<GlobalView | null>(null);
  const [account, setAccount] = React.useState("");
  const [label, setLabel] = React.useState("");
  const [key, setKey] = React.useState("");

  React.useEffect(() => {
    void globalGet().then(setG);
  }, []);
  if (!g) return null;

  const add = async () => {
    setG(await accountAdd(account));
    setAccount("");
  };

  return (
    <>
      <div className="flex flex-col gap-2">
        <div className="font-medium">
          Office accounts{" "}
          <span className="font-normal text-muted-foreground text-xs">
            only their videos can be sent
          </span>
        </div>
        <div className="flex flex-wrap gap-2">
          {g.accounts.length === 0 && (
            <span className="text-muted-foreground text-xs">
              None yet. The first click on a video asks and adds it.
            </span>
          )}
          {g.accounts.map((a) => (
            <span
              key={a}
              className="flex items-center gap-1 rounded-full bg-primary/10 py-1 pr-1 pl-3 text-xs"
            >
              {accountLink(a).tiktok ? "TikTok " : "Instagram "}
              {accountLink(a).name}
              <button
                type="button"
                aria-label={`Remove @${a}`}
                className="rounded-full p-1 hover:bg-foreground/10"
                onClick={async () => setG(await accountRemove(a))}
              >
                <LuX className="size-3" />
              </button>
            </span>
          ))}
        </div>
        <form
          className="flex gap-2"
          onSubmit={(e) => {
            e.preventDefault();
            if (account.trim()) void add();
          }}
        >
          <Input
            placeholder="Link of your office's own Instagram or TikTok account"
            value={account}
            onChange={(e) => setAccount(e.target.value)}
          />
          <Button type="submit" size="sm" disabled={!account.trim()}>
            <LuPlus className="size-4" /> Add
          </Button>
        </form>
      </div>
      <div className="flex flex-col gap-2">
        <div className="font-medium">
          Groq keys{" "}
          <span className="font-normal text-muted-foreground text-xs">
            titles, descriptions and hashtags; without a key the caption is used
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
              setG(await globalSet(picked, g.groq_model));
          }}
        >
          <LuFolderOpen className="size-4" /> Change
        </Button>
      </div>
    </>
  );
}

function RecordView({ openLink }: { openLink: (url: string) => void }) {
  const [record, setRecord] = React.useState<RecordLine[] | null>(null);
  useVisibleInterval(() => void repostRecord().then(setRecord), 10_000);
  if (!record) return null;
  const week = weekly(record, 7, Date.now());
  if (record.length === 0)
    return (
      <p className="text-muted-foreground text-xs">
        Nothing published yet. Each video you publish is written here by itself.
      </p>
    );
  return (
    <>
      <div className="flex flex-col gap-1">
        <div className="font-medium">Last 7 days</div>
        {week.length === 0 && (
          <span className="text-muted-foreground text-xs">Nothing.</span>
        )}
        {week.map((w) => (
          <div key={w.name} className="flex justify-between gap-2 text-xs">
            <span className="min-w-0 truncate">{w.name}</span>
            <span className="text-muted-foreground tabular-nums">
              {w.youtube} YouTube
              {w.facebook ? ` · ${w.facebook} Facebook` : ""}
            </span>
          </div>
        ))}
      </div>
      <div className="flex max-h-72 flex-col gap-1.5 overflow-auto">
        {record.slice(0, 200).map((r) => (
          <div
            key={`${r.item}-${r.destination}-${r.profile_id}`}
            className="flex items-center gap-2 text-xs"
          >
            <span className="w-24 shrink-0 text-muted-foreground tabular-nums">
              {new Date(r.at * 1000).toLocaleDateString(undefined, {
                day: "numeric",
                month: "short",
                hour: "2-digit",
                minute: "2-digit",
              })}
            </span>
            <span className="min-w-0 flex-1 truncate" title={r.title}>
              {r.title || r.code}
            </span>
            <span className="shrink-0 text-muted-foreground">
              {r.profile_name}
            </span>
            {r.url ? (
              <button
                type="button"
                aria-label="Open the published video"
                className="shrink-0 rounded p-1 hover:bg-foreground/10"
                onClick={() => openLink(r.url)}
              >
                <LuExternalLink className="size-3" />
              </button>
            ) : (
              <span className="shrink-0">
                {r.destination === "youtube" ? "YT" : "FB"}
              </span>
            )}
          </div>
        ))}
      </div>
    </>
  );
}

function ago(at: number) {
  const m = Math.max(0, Math.round(Date.now() / 1000 - at) / 60);
  if (m < 60) return `${Math.max(1, Math.round(m))} min ago`;
  if (m < 48 * 60) return `${Math.round(m / 60)} h ago`;
  return `${Math.round(m / 1440)} days ago`;
}

/** Whether each site was signed in when the profile last opened it. */
function Health({ view }: { view: RepostView }) {
  const sites = [
    ["instagram", "Instagram"],
    ["youtube", "YouTube"],
    ...(view.settings.facebook ? [["facebook", "Facebook"]] : []),
  ] as ["instagram" | "youtube" | "facebook", string][];
  return (
    <div className="flex flex-wrap gap-2 text-xs">
      {sites.map(([id, name]) => {
        const l = view.logins[id];
        const tone = !l
          ? "bg-foreground/5 text-muted-foreground"
          : l.signed_in
            ? "bg-success/10 text-success"
            : "bg-destructive/10 text-destructive";
        return (
          <span key={id} className={`rounded-full px-2.5 py-1 ${tone}`}>
            {!l
              ? `${name}: not opened yet`
              : l.signed_in
                ? `✓ ${name} signed in · ${ago(l.at)}`
                : `${name}: sign in again`}
          </span>
        );
      })}
      <span
        className={`rounded-full px-2.5 py-1 ${view.has_groq_key ? "bg-success/10 text-success" : "bg-foreground/5 text-muted-foreground"}`}
      >
        {view.has_groq_key ? "✓ Groq ready" : "Groq: no key"}
      </span>
    </div>
  );
}

function VideoRow({ q, onRemove }: { q: QueueItem; onRemove: () => void }) {
  const working = ["waiting", "downloading", "cleaning"].includes(q.stage);
  const percent =
    q.stage === "cleaning" ? 90 : Math.round(5 + 80 * (q.progress || 0));
  return (
    <div className="flex flex-col gap-1.5 rounded-lg bg-foreground/5 px-3 py-2">
      <div className="flex items-center gap-2 text-xs">
        <span className="min-w-0 flex-1 truncate font-medium" title={q.title}>
          {q.title || q.code}
        </span>
        <span
          className={
            q.published.length
              ? "text-success"
              : q.stage === "failed"
                ? "text-destructive"
                : working
                  ? "text-warning"
                  : "text-muted-foreground"
          }
        >
          {q.published.length
            ? "✓ published"
            : q.stage === "failed"
              ? "failed"
              : q.stage === "cleaning"
                ? "cleaning"
                : working
                  ? `${Math.round((q.progress || 0) * 100)}%`
                  : q.uploaded.length
                    ? "in upload page"
                    : "ready"}
        </span>
        {!working && (
          <button
            type="button"
            aria-label="Remove from the list"
            className="rounded p-1 text-muted-foreground hover:bg-foreground/10"
            onClick={onRemove}
          >
            <LuTrash2 className="size-3" />
          </button>
        )}
      </div>
      {working && (
        <div className="h-1.5 overflow-hidden rounded-full bg-foreground/10">
          <div
            className="h-full rounded-full bg-primary transition-all duration-500"
            style={{ width: `${percent}%` }}
          />
        </div>
      )}
      {q.stage === "failed" && q.error && (
        <span className="text-destructive text-xs">{repostError(q.error)}</span>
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
  const [style, setStyle] = React.useState<string | null>(null);

  const working = view?.queue.some((q) =>
    ["waiting", "downloading", "cleaning"].includes(q.stage),
  );
  useVisibleInterval(
    () => void repostGet(profileId).then(setView),
    working ? 1000 : 4000,
  );

  if (!view) return null;
  const save = async (patch: Partial<RepostSettings>) => {
    try {
      setView(await repostSet(profileId, { ...view.settings, ...patch }));
    } catch (e) {
      showErrorToast(repostError(e));
    }
  };
  const accounts = view.accounts.length
    ? view.accounts.slice(0, 6).map(accountLink)
    : [
        {
          key: "ig",
          name: "Open Instagram",
          url: "https://www.instagram.com/",
          tiktok: false,
        },
        {
          key: "tt",
          name: "Open TikTok",
          url: "https://www.tiktok.com/",
          tiktok: true,
        },
      ];
  const recent = [...view.queue].reverse().slice(0, 6);

  return (
    <div className="flex flex-col gap-3">
      <div className="flex flex-col gap-3 rounded-xl border border-primary/30 bg-gradient-to-br from-primary/15 to-transparent p-4">
        <div>
          <div className="font-semibold">
            Instagram or TikTok → YouTube and Facebook, one click
          </div>
          <p className="mt-1 text-muted-foreground text-xs">
            Open your office's account in this profile, put the mouse on a video
            and choose <b className="text-foreground">YouTube</b>,{" "}
            <b className="text-foreground">Facebook</b> or{" "}
            <b className="text-foreground">Both</b>. It is cleaned, titled and
            put into the upload page. You press Publish.
          </p>
        </div>
        <div className="flex flex-wrap gap-2">
          {accounts.map((a) => (
            <Button
              key={a.key}
              size="sm"
              onClick={() => void openInProfile(a.url)}
            >
              {a.tiktok ? (
                <LuMusic2 className="size-4" />
              ) : (
                <LuInstagram className="size-4" />
              )}
              {a.name}
            </Button>
          ))}
          <Button
            size="sm"
            variant="outline"
            onClick={() => void openInProfile("https://www.youtube.com/upload")}
          >
            <LuYoutube className="size-4" /> YouTube upload
          </Button>
          {view.settings.facebook && (
            <Button
              size="sm"
              variant="outline"
              onClick={() =>
                void openInProfile(
                  "https://business.facebook.com/latest/reels_composer",
                )
              }
            >
              <LuFacebook className="size-4" /> Facebook upload
            </Button>
          )}
        </div>
        <Health view={view} />
      </div>

      {recent.length > 0 && (
        <div className="flex flex-col gap-1.5">
          {recent.map((q) => (
            <VideoRow
              key={q.id}
              q={q}
              onRemove={() => void repostRemove(profileId, q.id).then(setView)}
            />
          ))}
        </div>
      )}

      <Fold title="Published videos and weekly report">
        <RecordView openLink={(url) => void openInProfile(url)} />
      </Fold>

      <Fold title="Settings (office accounts, Groq keys, title style)">
        <div className="flex items-center gap-2">
          <Checkbox
            id="multiface-facebook"
            checked={view.settings.facebook}
            onCheckedChange={(v) => void save({ facebook: v === true })}
          />
          <label htmlFor="multiface-facebook">
            Show the Facebook buttons too (this profile)
          </label>
        </div>
        <Input
          placeholder="Title style of this channel, e.g. Scholarships for students, friendly"
          value={style ?? view.settings.style}
          onChange={(e) => setStyle(e.target.value)}
          onBlur={() => {
            if (style !== null && style !== view.settings.style)
              void save({ style });
          }}
        />
        <AllProfilesSettings />
      </Fold>
    </div>
  );
}

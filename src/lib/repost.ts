// MultiFace by Naimat: Repost. Typed calls to the `multiface_repost_*` and
// `multiface_groq_*` backend commands.

import { invoke } from "@tauri-apps/api/core";

export type Destination = "youtube" | "facebook";

export interface RepostSettings {
  facebook: boolean;
  style: string;
  language: string;
}

export interface QueueItem {
  id: string;
  code: string;
  user: string;
  duration_s: number;
  picked_at: number;
  stage: "waiting" | "downloading" | "cleaning" | "ready" | "failed";
  progress: number;
  error: string | null;
  file: string | null;
  title: string;
  ai_text: boolean;
  uploaded: Destination[];
  published: Destination[];
  checker_ok: boolean;
}

export interface Login {
  signed_in: boolean;
  at: number;
}

export interface RepostView {
  settings: RepostSettings;
  queue: QueueItem[];
  accounts: string[];
  logins: Partial<Record<"instagram" | "youtube" | "facebook", Login>>;
  has_groq_key: boolean;
}

export interface GroqKey {
  label: string;
  resting_until: number;
  last_error: string | null;
}

export interface GlobalView {
  root: string;
  groq_keys: GroqKey[];
  groq_model: string;
  accounts: string[];
}

export interface RecordLine {
  item: string;
  code: string;
  user: string;
  title: string;
  destination: Destination;
  profile_id: string;
  profile_name: string;
  url: string;
  at: number;
}

export const repostGet = (profileId: string) =>
  invoke<RepostView>("multiface_repost_get", { profileId });
export const repostSet = (profileId: string, settings: RepostSettings) =>
  invoke<RepostView>("multiface_repost_set", { profileId, settings });
export const repostRemove = (profileId: string, itemId: string) =>
  invoke<RepostView>("multiface_repost_remove", { profileId, itemId });
export const repostRecord = () =>
  invoke<RecordLine[]>("multiface_repost_record");
export const accountAdd = (username: string) =>
  invoke<GlobalView>("multiface_repost_account_add", { username });
export const accountRemove = (username: string) =>
  invoke<GlobalView>("multiface_repost_account_remove", { username });
export const globalGet = () =>
  invoke<GlobalView>("multiface_repost_global_get");
export const globalSet = (root: string, groqModel: string) =>
  invoke<GlobalView>("multiface_repost_global_set", { root, groqModel });
export const groqAddKey = (label: string, key: string) =>
  invoke<GlobalView>("multiface_groq_add_key", { label, key });
export const groqRemoveKey = (index: number) =>
  invoke<GlobalView>("multiface_groq_remove_key", { index });
export const groqTestKey = (index: number) =>
  invoke<string[]>("multiface_groq_test_key", { index });

const MESSAGES: Record<string, string> = {
  MULTIFACE_REPOST_DOWNLOAD_FAILED:
    "The download did not finish. Click the button on the video again.",
  MULTIFACE_REPOST_INTERRUPTED:
    "It was cut off. Click the button on the video again.",
  MULTIFACE_REPOST_FFMPEG_CHECKSUM:
    "The video tool is missing. Install MultiFace again.",
  MULTIFACE_GROQ_KEY_EMPTY: "Paste a Groq key.",
  MULTIFACE_GROQ_KEY_BAD: "Groq refused this key.",
};

export function repostError(e: unknown): string {
  const s =
    typeof e === "string" ? e : e instanceof Error ? e.message : String(e);
  try {
    const code = (JSON.parse(s) as { code?: string }).code;
    if (code && MESSAGES[code]) return MESSAGES[code];
  } catch {
    /* not JSON */
  }
  return s;
}

/** An office account's name and page: `name` is Instagram, `tiktok:name`
 * TikTok. */
export function accountLink(key: string) {
  const tiktok = key.startsWith("tiktok:");
  const user = tiktok ? key.slice(7) : key;
  return {
    key,
    name: `@${user}`,
    url: tiktok
      ? `https://www.tiktok.com/@${user}`
      : `https://www.instagram.com/${user}/reels/`,
    tiktok,
  };
}

/** Published videos of the last `days` days, counted per profile. */
export function weekly(record: RecordLine[], days: number, now: number) {
  const from = now / 1000 - days * 86_400;
  const by = new Map<
    string,
    { name: string; youtube: number; facebook: number }
  >();
  for (const r of record) {
    if (r.at < from) continue;
    const row = by.get(r.profile_id) ?? {
      name: r.profile_name || "Profile",
      youtube: 0,
      facebook: 0,
    };
    row[r.destination] += 1;
    by.set(r.profile_id, row);
  }
  return [...by.values()].sort(
    (a, b) => b.youtube + b.facebook - (a.youtube + a.facebook),
  );
}

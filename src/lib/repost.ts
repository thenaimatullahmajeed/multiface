import { invoke } from "@tauri-apps/api/core";

export type Source = "instagram" | "tiktok";
export type Destination = "youtube" | "facebook";
export type Preset = "recent" | "recent_hits" | "all_time" | "hidden_gems";

export interface Rule {
  per_day: number;
  chain: Preset[];
  mix: boolean;
  hits_days: number;
  shorts_only: boolean;
  min_views: number;
  skip_words: string[];
}

export interface RepostSettings {
  enabled: boolean;
  source: Source;
  username: string;
  youtube: boolean;
  facebook: boolean;
  rule: Rule;
  style: string;
  language: string;
}

export interface QueueItem {
  id: string;
  caption: string;
  thumb: string;
  views: number;
  likes: number;
  posted_at: number;
  duration_s: number;
  picked_day: string;
  stage: "waiting" | "downloading" | "cleaning" | "ready" | "failed";
  progress: number;
  error: string | null;
  file: string | null;
  titles: string[];
  title: string;
  youtube_description: string;
  facebook_title: string;
  facebook_description: string;
  hashtags: string[];
  uploaded: Destination[];
  checker_ok: boolean;
  thumb_file: string | null;
}

export interface RepostView {
  settings: RepostSettings;
  queue: QueueItem[];
  folder: string;
  known_posts: number;
  last_fetch: number;
  busy: boolean;
  last_error: string | null;
  progress: RepostProgress;
  account: AccountCheck | null;
}

/** What is happening now and how far it got, for the progress bar. */
export interface RepostProgress {
  stage:
    | "idle"
    | "open_profile"
    | "checking"
    | "reading"
    | "preparing"
    | "ready"
    | "error";
  done: number;
  total: number;
  posts: number;
  percent: number;
  browser_open: boolean;
}

export function progressLabel(p: RepostProgress): string {
  switch (p.stage) {
    case "open_profile":
      return "Open this profile — MultiFace starts inside its browser";
    case "checking":
      return "Finding the account…";
    case "reading":
      return `Reading posts… page ${Math.min(p.done + 1, p.total)} of ${p.total} · ${p.posts} videos found`;
    case "preparing":
      return `Preparing videos ${p.done} of ${p.total} (download → clean → check)`;
    case "ready":
      return `✓ ${p.done} video${p.done === 1 ? "" : "s"} ready — open YouTube or Facebook upload`;
    default:
      return "";
  }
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
  shortcut: string;
  ffmpeg_installed: boolean;
}

export const repostGet = (profileId: string) =>
  invoke<RepostView>("multiface_repost_get", { profileId });
export const repostSet = (profileId: string, settings: RepostSettings) =>
  invoke<RepostView>("multiface_repost_set", { profileId, settings });
export const repostRefresh = (profileId: string, forceFetch: boolean) =>
  invoke<RepostView>("multiface_repost_refresh", { profileId, forceFetch });
export const repostMark = (
  profileId: string,
  itemId: string,
  destination: Destination,
  uploaded: boolean,
) =>
  invoke<RepostView>("multiface_repost_mark", {
    profileId,
    itemId,
    destination,
    uploaded,
  });
export const repostChooseTitle = (
  profileId: string,
  itemId: string,
  title: string,
) =>
  invoke<RepostView>("multiface_repost_choose_title", {
    profileId,
    itemId,
    title,
  });
export const globalGet = () =>
  invoke<GlobalView>("multiface_repost_global_get");
export const globalSet = (root: string, groqModel: string, shortcut: string) =>
  invoke<GlobalView>("multiface_repost_global_set", {
    root,
    groqModel,
    shortcut,
  });
export const groqAddKey = (label: string, key: string) =>
  invoke<GlobalView>("multiface_groq_add_key", { label, key });
export const groqRemoveKey = (index: number) =>
  invoke<GlobalView>("multiface_groq_remove_key", { index });
export const groqTestKey = (index: number) =>
  invoke<string[]>("multiface_groq_test_key", { index });

const MESSAGES: Record<string, string> = {
  MULTIFACE_REPOST_NO_USERNAME: "Type the account's username first.",
  MULTIFACE_REPOST_NO_FOLDER:
    "Choose the videos folder first (Repost settings, top).",
  MULTIFACE_REPOST_PROXY_UNSUPPORTED:
    "This profile's proxy type can't be used for fetching. Use an HTTP or SOCKS proxy.",
  MULTIFACE_REPOST_NOT_SIGNED_IN:
    "Sign in to the testing account in this profile first (open the site in the profile and log in).",
  MULTIFACE_REPOST_FETCH_BLOCKED:
    "Instagram/TikTok did not give the posts. Open the site in this profile, make sure you are signed in, then press Get today's videos now.",
  MULTIFACE_REPOST_ACCOUNT_NOT_FOUND: "That account was not found.",
  MULTIFACE_REPOST_PRIVATE:
    "That account is private. Follow it from the signed-in account first.",
  MULTIFACE_REPOST_CHECK_IN_BROWSER:
    "Checking inside the profile's browser… (open the profile if it is closed)",
  MULTIFACE_REPOST_WAIT_BROWSER:
    "Open this profile once: MultiFace reads the account inside the browser and gets today's videos (about a minute).",
  MULTIFACE_REPOST_NOTHING_FOUND: "No videos found on that account.",
  MULTIFACE_REPOST_NO_VIDEO: "This post has no video file.",
  MULTIFACE_REPOST_DOWNLOAD_FAILED: "The download failed. Try again later.",
  MULTIFACE_REPOST_FFMPEG_CHECKSUM:
    "The video tool download was damaged. Check the internet and try again.",
  MULTIFACE_REPOST_COOKIES_WAIT:
    "This profile is open: MultiFace takes the sign-in from the open browser within a minute. Wait a moment and try again (or close the profile once).",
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

export const PRESET_LABEL: Record<Preset, string> = {
  recent: "Recent (recommended)",
  recent_hits: "Recent hits",
  all_time: "All-time best",
  hidden_gems: "Hidden gems",
};
export const repostThumb = (path: string) =>
  invoke<string | null>("multiface_repost_thumb", { path });

export interface AccountCheck {
  found: boolean;
  username: string;
  full_name: string;
  posts: number;
  is_private: boolean;
  followed: boolean;
  error: string | null;
}

export const repostCheckAccount = (
  profileId: string,
  source: Source,
  username: string,
) =>
  invoke<AccountCheck>("multiface_repost_check_account", {
    profileId,
    source,
    username,
  });

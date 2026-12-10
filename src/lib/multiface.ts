// MultiFace by Naimat: typed calls to the `multiface_*` backend commands.
// The rules behind them live in the Rust crate `multiface-core`.

import { invoke } from "@tauri-apps/api/core";

export type ProxyScheme = "http" | "https" | "socks4" | "socks5";

export interface MultifaceProxy {
  scheme: ProxyScheme | null;
  host: string;
  port: number;
  username: string | null;
  password: string | null;
}

export interface MultifaceParsedLine {
  line: number;
  input: string;
  // serde's `Result`: exactly one of the two is present.
  result: { Ok: MultifaceProxy } | { Err: { code: string; detail?: string } };
}

export interface StartLink {
  label: string;
  url: string;
}

export interface MultifaceSettings {
  upload_folder: string | null;
  reset_upload_folder_on_launch: boolean;
  start_links: StartLink[];
}

export type CheckLevel = "ok" | "info" | "warn" | "fail";

export interface ValidityCheck {
  id: string;
  level: CheckLevel;
  title: string;
  detail: string;
}

export interface ValidityReport {
  score: number;
  worst: CheckLevel;
  checks: ValidityCheck[];
}

export interface ExitInfo {
  ip: string | null;
  country_code: string | null;
  city: string | null;
  timezone: string | null;
  latitude: number | null;
  longitude: number | null;
}

export interface HostGpu {
  name: string;
  vendor: "nvidia" | "amd" | "intel" | "other";
  device_id: string | null;
}

export interface ProfileCheck {
  report: ValidityReport;
  exit: ExitInfo | null;
  host_gpus: HostGpu[];
}

export interface MakeUniqueOutcome {
  devices_drawn: number;
  warning: string | null;
  check: ProfileCheck | null;
}

export interface DuplicateGroup {
  kind: "canvas_seed" | "full_signature" | "location";
  value: string;
  profiles: string[];
}

export const emptySettings: MultifaceSettings = {
  upload_folder: null,
  reset_upload_folder_on_launch: true,
  start_links: [],
};

export function parseProxies(text: string) {
  return invoke<MultifaceParsedLine[]>("multiface_parse_proxies", { text });
}

/** The first line that parsed, in the shape the proxy form keeps. */
export async function parseOneProxy(text: string) {
  const lines = await parseProxies(text);
  for (const line of lines) {
    if ("Ok" in line.result) {
      const p = line.result.Ok;
      return {
        proxy_type: p.scheme ?? "http",
        host: p.host,
        port: p.port,
        username: p.username,
        password: p.password,
        vless_uri: null as string | null,
      };
    }
  }
  return null;
}

export function getSettings(profileId: string) {
  return invoke<MultifaceSettings>("multiface_get_settings", { profileId });
}

export function setSettings(profileId: string, settings: MultifaceSettings) {
  return invoke<MultifaceSettings>("multiface_set_settings", {
    profileId,
    settings,
  });
}

export function hostGpus() {
  return invoke<HostGpu[]>("multiface_host_gpus");
}

export function checkProfile(profileId: string) {
  return invoke<ProfileCheck>("multiface_check_profile", { profileId });
}

export function findDuplicates() {
  return invoke<DuplicateGroup[]>("multiface_find_duplicates");
}

export function makeUnique(profileId: string) {
  return invoke<MakeUniqueOutcome>("multiface_make_unique", { profileId });
}

/** Pages that show how a profile looks to anti-bot checks. */
export const TEST_PAGES = [
  { label: "CreepJS", url: "https://abrahamjuliot.github.io/creepjs/" },
  { label: "BrowserLeaks WebRTC", url: "https://browserleaks.com/webrtc" },
  { label: "BrowserLeaks DNS", url: "https://browserleaks.com/dns" },
  { label: "Pixelscan", url: "https://pixelscan.net/" },
] as const;

// MultiFace by Naimat: the Google backup's state, in words.

import { invoke } from "@tauri-apps/api/core";

export interface DriveStatus {
  client_id: string;
  email: string;
  built_in_client: boolean;
  has_secret: boolean;
  authorized: boolean;
  has_password: boolean;
  enabled: boolean;
  running: boolean;
  rclone_installed: boolean;
  last_error: string | null;
  phase:
    | "off"
    | "starting"
    | "restoring"
    | "backing_up"
    | "pending"
    | "offline"
    | "done";
  last_backup: number;
  pending: boolean;
}

export const driveStatus = () => invoke<DriveStatus>("multiface_drive_status");

export function backupLine(s: DriveStatus): {
  text: string;
  className: string;
} {
  const when = s.last_backup
    ? new Date(s.last_backup * 1000).toLocaleString(undefined, {
        day: "numeric",
        month: "short",
        hour: "2-digit",
        minute: "2-digit",
      })
    : "";
  switch (s.phase) {
    case "off":
      return { text: "Backup is off.", className: "text-muted-foreground" };
    case "starting":
      return {
        text: s.rclone_installed
          ? "Starting the backup…"
          : "Downloading the Drive helper (first time only)…",
        className: "text-warning",
      };
    case "restoring":
      return {
        text: "Getting your data from Google Drive. The first time takes a few minutes; keep MultiFace open.",
        className: "text-warning",
      };
    case "offline":
      return {
        text: `No connection to Google Drive. Your data is safe here and goes up when the internet is back.${when ? ` Last backup: ${when}.` : ""}`,
        className: "text-warning",
      };
    case "backing_up":
    case "pending":
      return s.pending || !when
        ? {
            text: "Backing up your latest changes… keep MultiFace open.",
            className: "text-warning",
          }
        : {
            text: `✓ Everything is backed up (${when}).`,
            className: "text-success",
          };
    default:
      return {
        text: `✓ Everything is backed up (${when}).`,
        className: "text-success",
      };
  }
}

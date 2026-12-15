// MultiFace by Naimat: Google Drive sync.
//
// Three steps, once per PC: connect Google (OAuth client from the user's own
// Google Cloud project), set the backup password (the same on every PC), and
// turn sync on. After that every profile syncs through Donut's sync engine.

import { invoke } from "@tauri-apps/api/core";
import * as React from "react";
import {
  LuCheck,
  LuCloud,
  LuKeyRound,
  LuLogOut,
  LuPower,
} from "react-icons/lu";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { showErrorToast, showSuccessToast } from "@/lib/toast-utils";

interface DriveStatus {
  client_id: string;
  has_secret: boolean;
  authorized: boolean;
  has_password: boolean;
  enabled: boolean;
  running: boolean;
  rclone_installed: boolean;
  last_error: string | null;
}

const MESSAGES: Record<string, string> = {
  MULTIFACE_DRIVE_CLIENT_MISSING:
    "Paste both the Client ID and the Client secret.",
  MULTIFACE_DRIVE_STATE_MISMATCH: "The Google answer did not match. Try again.",
  MULTIFACE_DRIVE_DENIED: "Google access was not allowed.",
  MULTIFACE_DRIVE_TIMEOUT: "No answer from Google in 5 minutes. Try again.",
  MULTIFACE_DRIVE_TOKEN_FAILED:
    "Google refused the sign-in. Check the Client ID and secret (Desktop app type).",
  MULTIFACE_DRIVE_NO_REFRESH:
    "Google gave no long-term key. Remove MultiFace from your Google account's third-party access, then connect again.",
  MULTIFACE_DRIVE_PASSWORD_SHORT:
    "The backup password needs at least 8 characters.",
  MULTIFACE_DRIVE_NOT_AUTHORIZED: "Connect Google Drive first.",
  MULTIFACE_DRIVE_NO_PASSWORD: "Set the backup password first.",
  MULTIFACE_DRIVE_RCLONE_CHECKSUM:
    "The Drive helper download was damaged. Check the internet and try again.",
  MULTIFACE_DRIVE_RCLONE_FAILED:
    "The Drive helper did not start. Check the internet and try again.",
  MULTIFACE_DRIVE_STORAGE_FAILED:
    "Could not reach your Drive storage. If this PC is new, check that the backup password is the same as on your other PC.",
};

function message(e: unknown): string {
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

function Step({
  n,
  done,
  title,
  children,
}: {
  n: number;
  done: boolean;
  title: string;
  children: React.ReactNode;
}) {
  return (
    <div className="flex gap-3 rounded-lg border bg-card p-4">
      <div
        className={`flex size-7 shrink-0 items-center justify-center rounded-full text-sm font-semibold ${
          done ? "bg-success text-success-foreground" : "bg-foreground/10"
        }`}
      >
        {done ? <LuCheck className="size-4" /> : n}
      </div>
      <div className="flex min-w-0 flex-1 flex-col gap-2">
        <div className="font-medium">{title}</div>
        {children}
      </div>
    </div>
  );
}

export function DriveSyncPanel() {
  const [status, setStatus] = React.useState<DriveStatus | null>(null);
  const [clientId, setClientId] = React.useState("");
  const [secret, setSecret] = React.useState("");
  const [pw, setPw] = React.useState("");
  const [pw2, setPw2] = React.useState("");
  const [busy, setBusy] = React.useState<string | null>(null);

  const refresh = React.useCallback(async () => {
    const s = await invoke<DriveStatus>("multiface_drive_status");
    setStatus(s);
    setClientId((c) => c || s.client_id);
  }, []);

  React.useEffect(() => {
    void refresh();
    const id = window.setInterval(() => void refresh(), 3000);
    return () => window.clearInterval(id);
  }, [refresh]);

  const run = async (key: string, fn: () => Promise<unknown>, ok?: string) => {
    setBusy(key);
    try {
      await fn();
      if (ok) showSuccessToast(ok);
    } catch (e) {
      showErrorToast(message(e));
    } finally {
      setBusy(null);
      void refresh();
    }
  };

  if (!status) return null;

  return (
    <div className="flex flex-col gap-3">
      <div className="flex items-center gap-2 text-sm">
        <LuCloud className="size-4" />
        <span>
          Every profile (logins, cookies, bookmarks, history, proxies, settings)
          syncs between your PCs through your own Google Drive, locked with your
          backup password. A profile can be open on one PC at a time.
        </span>
      </div>

      <Step n={1} done={status.authorized} title="Connect Google Drive">
        <p className="text-muted-foreground text-xs">
          From your Google Cloud project: OAuth client of type “Desktop app”.
          MultiFace only gets its own hidden app folder in your Drive.
        </p>
        <Input
          placeholder="Client ID (…apps.googleusercontent.com)"
          value={clientId}
          onChange={(e) => setClientId(e.target.value)}
        />
        <Input
          type="password"
          placeholder={
            status.has_secret ? "Client secret (saved)" : "Client secret"
          }
          value={secret}
          onChange={(e) => setSecret(e.target.value)}
        />
        <div className="flex gap-2">
          <Button
            size="sm"
            disabled={busy !== null || !clientId || !secret}
            onClick={() =>
              void run(
                "auth",
                () =>
                  invoke("multiface_drive_authorize", {
                    clientId,
                    clientSecret: secret,
                  }),
                "Google Drive connected",
              )
            }
          >
            {busy === "auth"
              ? "Waiting for Google in your browser…"
              : status.authorized
                ? "Connect again"
                : "Connect Google Drive"}
          </Button>
          {status.authorized && (
            <Button
              size="sm"
              variant="outline"
              disabled={busy !== null}
              onClick={() =>
                void run("out", () => invoke("multiface_drive_sign_out"))
              }
            >
              <LuLogOut className="size-4" /> Disconnect
            </Button>
          )}
        </div>
      </Step>

      <Step n={2} done={status.has_password} title="Backup password">
        <p className="text-muted-foreground text-xs">
          Use the same password on every PC. Without it the backup can't be
          opened — not even by Google, and not by MultiFace.
        </p>
        <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
          <Input
            type="password"
            placeholder={status.has_password ? "Password (saved)" : "Password"}
            value={pw}
            onChange={(e) => setPw(e.target.value)}
          />
          <Input
            type="password"
            placeholder="Repeat password"
            value={pw2}
            onChange={(e) => setPw2(e.target.value)}
          />
        </div>
        <div>
          <Button
            size="sm"
            variant="outline"
            disabled={busy !== null || pw.length < 8 || pw !== pw2}
            onClick={() =>
              void run(
                "pw",
                async () => {
                  await invoke("multiface_drive_set_password", {
                    password: pw,
                  });
                  setPw("");
                  setPw2("");
                },
                "Backup password saved",
              )
            }
          >
            <LuKeyRound className="size-4" /> Save password
          </Button>
        </div>
      </Step>

      <Step n={3} done={status.running} title="Sync">
        <div className="flex flex-wrap items-center gap-2 text-sm">
          {status.running ? (
            <span className="text-success">On — profiles sync with Drive.</span>
          ) : status.enabled ? (
            <span className="text-warning">Starting…</span>
          ) : (
            <span className="text-muted-foreground">Off</span>
          )}
          {status.last_error && (
            <span className="text-destructive">
              {message(status.last_error)}
            </span>
          )}
        </div>
        <div className="flex gap-2">
          {status.enabled ? (
            <Button
              size="sm"
              variant="outline"
              disabled={busy !== null}
              onClick={() =>
                void run("off", () => invoke("multiface_drive_disable"))
              }
            >
              <LuPower className="size-4" /> Turn off
            </Button>
          ) : (
            <Button
              size="sm"
              disabled={
                busy !== null || !status.authorized || !status.has_password
              }
              onClick={() =>
                void run(
                  "on",
                  () => invoke("multiface_drive_enable"),
                  "Drive sync is on",
                )
              }
            >
              <LuPower className="size-4" />{" "}
              {busy === "on"
                ? status.rclone_installed
                  ? "Starting…"
                  : "Downloading the Drive helper…"
                : "Turn on"}
            </Button>
          )}
        </div>
        <p className="text-muted-foreground text-xs">
          On a new PC: install MultiFace, do these three steps with the same
          Google account and password, and your profiles come back.
        </p>
      </Step>
    </div>
  );
}

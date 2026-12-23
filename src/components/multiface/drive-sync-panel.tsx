// MultiFace by Naimat: Sign in with Google. Every profile (logins, cookies,
// bookmarks, history, proxies, settings) is backed up to the person's own
// Google Drive, in an app-only folder, and comes back on any PC after the
// same sign-in.

import { invoke } from "@tauri-apps/api/core";
import * as React from "react";
import { LuChevronDown, LuCloud, LuLogOut } from "react-icons/lu";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { useVisibleInterval } from "@/hooks/use-visible-interval";
import { backupLine, type DriveStatus, driveStatus } from "@/lib/backup";
import { showErrorToast, showSuccessToast } from "@/lib/toast-utils";

const MESSAGES: Record<string, string> = {
  MULTIFACE_DRIVE_CLIENT_MISSING:
    "This build has no Google sign-in set up. Use Advanced below, or install the official build.",
  MULTIFACE_DRIVE_STATE_MISMATCH: "The Google answer did not match. Try again.",
  MULTIFACE_DRIVE_DENIED: "Google access was not allowed.",
  MULTIFACE_DRIVE_TIMEOUT: "No answer from Google in 5 minutes. Try again.",
  MULTIFACE_DRIVE_TOKEN_FAILED: "Google refused the sign-in. Try again.",
  MULTIFACE_DRIVE_NO_REFRESH:
    "Google gave no long-term access. Remove MultiFace from your Google account's third-party access, then sign in again.",
  MULTIFACE_DRIVE_NOT_AUTHORIZED: "Sign in with Google first.",
  MULTIFACE_DRIVE_NO_PASSWORD: "Sign in with Google again.",
  MULTIFACE_DRIVE_RCLONE_CHECKSUM:
    "The Drive helper download was damaged. Check the internet and try again.",
  MULTIFACE_DRIVE_RCLONE_FAILED:
    "The Drive helper did not start. Check the internet and try again.",
  MULTIFACE_DRIVE_STORAGE_FAILED:
    "Could not reach your Google Drive. Check the internet and try again.",
  MULTIFACE_DRIVE_OFFLINE:
    "Google Drive could not be reached. Your data is safe on this PC and goes up as soon as the internet is back.",
  MULTIFACE_DRIVE_NOT_RUNNING: "The backup is still starting. Wait a moment.",
};

function message(e: unknown): string {
  const s =
    typeof e === "string" ? e : e instanceof Error ? e.message : String(e);
  try {
    const parsed = JSON.parse(s) as {
      code?: string;
      params?: { reason?: string };
    };
    const reason = parsed.params?.reason;
    if (parsed.code && MESSAGES[parsed.code])
      return reason
        ? `${MESSAGES[parsed.code]} (Google: ${reason})`
        : MESSAGES[parsed.code];
  } catch {
    /* not JSON */
  }
  return s;
}

export function DriveSyncPanel() {
  const [status, setStatus] = React.useState<DriveStatus | null>(null);
  const [busy, setBusy] = React.useState(false);
  const [advanced, setAdvanced] = React.useState(false);
  const [clientId, setClientId] = React.useState("");
  const [secret, setSecret] = React.useState("");

  const refresh = React.useCallback(async () => {
    setStatus(await driveStatus());
  }, []);

  useVisibleInterval(() => void refresh(), 3000);

  const run = async (fn: () => Promise<unknown>, ok?: string) => {
    setBusy(true);
    try {
      await fn();
      if (ok) showSuccessToast(ok);
    } catch (e) {
      showErrorToast(message(e));
    } finally {
      setBusy(false);
      void refresh();
    }
  };

  if (!status) return null;
  const signedIn = status.authorized && status.has_password;
  const line = backupLine(status);

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-col gap-3 rounded-lg border bg-card p-5">
        <div className="flex items-center gap-2 font-semibold">
          <LuCloud className="size-5" /> Backup &amp; sync with Google
        </div>
        <p className="text-muted-foreground text-sm">
          Sign in with your Gmail once. Your profiles with their logins,
          cookies, bookmarks and history, plus proxies, groups, office accounts,
          Groq keys and the published record, are kept in your own Google Drive
          (a hidden, encrypted folder only MultiFace uses). On a new PC or after
          a fresh Windows, sign in with the same Gmail and all of it comes back.
          Videos are not included. A profile can be open on one PC at a time.
        </p>

        {!signedIn ? (
          <div>
            <Button
              size="lg"
              disabled={busy}
              onClick={() =>
                void run(
                  () => invoke("multiface_drive_sign_in"),
                  "Signed in — sync is on",
                )
              }
            >
              {busy
                ? "Finish signing in in your browser…"
                : "Sign in with Google"}
            </Button>
          </div>
        ) : (
          <div className="flex flex-col gap-2 text-sm">
            <div>
              Signed in as <b>{status.email || "your Google account"}</b>
            </div>
            <div>
              <span className={line.className}>{line.text}</span>
            </div>
            {status.last_error && (
              <div className="text-destructive">
                {message(status.last_error)}
              </div>
            )}
            <div className="flex flex-wrap gap-2">
              {!status.enabled && (
                <Button
                  size="sm"
                  disabled={busy}
                  onClick={() =>
                    void run(
                      () => invoke("multiface_drive_enable"),
                      "Sync is on",
                    )
                  }
                >
                  Turn sync on
                </Button>
              )}
              {status.running && (
                <Button
                  size="sm"
                  disabled={busy || status.phase === "restoring"}
                  onClick={() =>
                    void run(
                      () => invoke("multiface_drive_backup_now"),
                      "Everything is backed up",
                    )
                  }
                >
                  <LuCloud className="size-4" />
                  {busy ? "Backing up…" : "Back up now"}
                </Button>
              )}
              <Button
                size="sm"
                variant="outline"
                disabled={busy}
                onClick={() =>
                  void run(() => invoke("multiface_drive_sign_out"))
                }
              >
                <LuLogOut className="size-4" /> Sign out
              </Button>
            </div>
          </div>
        )}
      </div>

      {!status.built_in_client && (
        <div className="rounded-lg border bg-card text-sm">
          <button
            type="button"
            className="flex w-full items-center justify-between p-3 font-medium"
            onClick={() => setAdvanced(!advanced)}
          >
            Advanced: use your own Google client
            <LuChevronDown
              className={`size-4 transition-transform ${advanced ? "rotate-180" : ""}`}
            />
          </button>
          {advanced && (
            <div className="flex flex-col gap-2 border-t p-3">
              <Input
                placeholder="Client ID (…apps.googleusercontent.com)"
                value={clientId}
                onChange={(e) => setClientId(e.target.value)}
              />
              <Input
                type="password"
                placeholder="Client secret"
                value={secret}
                onChange={(e) => setSecret(e.target.value)}
              />
              <div>
                <Button
                  size="sm"
                  disabled={busy || !clientId || !secret}
                  onClick={() =>
                    void run(
                      () =>
                        invoke("multiface_drive_authorize", {
                          clientId,
                          clientSecret: secret,
                        }),
                      "Signed in — sync is on",
                    )
                  }
                >
                  Sign in with this client
                </Button>
              </div>
            </div>
          )}
        </div>
      )}
    </div>
  );
}

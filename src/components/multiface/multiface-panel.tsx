// MultiFace by Naimat: the profile panel.
//
// One place for what MultiFace adds to a profile: Make unique, the Validity
// Checker, the Duplicate Checker, the upload folder and named start links,
// and a row of test pages that open inside the profile itself.

import { invoke } from "@tauri-apps/api/core";
import { open as openDialog } from "@tauri-apps/plugin-dialog";
import * as React from "react";
import {
  LuCopy,
  LuFlaskConical,
  LuFolderOpen,
  LuLink,
  LuPlus,
  LuShieldCheck,
  LuSparkles,
  LuTrash2,
  LuX,
} from "react-icons/lu";
import { BenchmarkPanel } from "@/components/multiface/benchmark-panel";
import { RepostPanel } from "@/components/multiface/repost-panel";
import { SectionHeader } from "@/components/profile-info/draft-save-bar";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/checkbox";
import { Input } from "@/components/ui/input";
import {
  type CheckLevel,
  checkProfile,
  type DuplicateGroup,
  emptySettings,
  findDuplicates,
  getSettings,
  type MakeUniqueOutcome,
  type MultifaceSettings,
  makeUnique,
  type ProfileCheck,
  setSettings,
  TEST_PAGES,
} from "@/lib/multiface";
import { showErrorToast, showSuccessToast } from "@/lib/toast-utils";
import { cn } from "@/lib/utils";
import type { BrowserProfile } from "@/types";

const LEVEL_STYLE: Record<CheckLevel, { label: string; className: string }> = {
  ok: {
    label: "OK",
    className: "bg-emerald-500/15 text-emerald-700 dark:text-emerald-300",
  },
  info: {
    label: "INFO",
    className: "bg-sky-500/15 text-sky-700 dark:text-sky-300",
  },
  warn: {
    label: "WARN",
    className: "bg-amber-500/15 text-amber-800 dark:text-amber-300",
  },
  fail: {
    label: "FAIL",
    className: "bg-red-500/15 text-red-700 dark:text-red-300",
  },
};

const DUPLICATE_TEXT: Record<DuplicateGroup["kind"], string> = {
  canvas_seed: "draws the same canvas as",
  full_signature: "is an exact copy of the device of",
  location: "has the same GPS point as",
};

function errorText(error: unknown) {
  if (typeof error === "string") return error;
  if (error instanceof Error) return error.message;
  return String(error);
}

function scoreColor(score: number) {
  if (score >= 90) return "text-emerald-600 dark:text-emerald-400";
  if (score >= 70) return "text-amber-600 dark:text-amber-400";
  return "text-red-600 dark:text-red-400";
}

function Card({ children }: { children: React.ReactNode }) {
  return (
    <div className="flex flex-col gap-3 rounded-lg border bg-card p-3">
      {children}
    </div>
  );
}

export function MultifacePanel({
  profile,
  isRunning,
}: {
  profile: BrowserProfile;
  isRunning: boolean;
}) {
  const [settings, setLocal] = React.useState<MultifaceSettings>(emptySettings);
  const [saved, setSaved] = React.useState<MultifaceSettings>(emptySettings);
  const [saving, setSaving] = React.useState(false);
  const [check, setCheck] = React.useState<ProfileCheck | null>(null);
  const [checking, setChecking] = React.useState(false);
  const [uniqueBusy, setUniqueBusy] = React.useState(false);
  const [uniqueResult, setUniqueResult] =
    React.useState<MakeUniqueOutcome | null>(null);
  const [duplicates, setDuplicates] = React.useState<DuplicateGroup[] | null>(
    null,
  );
  const [dupBusy, setDupBusy] = React.useState(false);

  React.useEffect(() => {
    let alive = true;
    getSettings(profile.id)
      .then((s) => {
        if (!alive) return;
        // Links Donut already opens but MultiFace has no name for yet.
        const named = new Set(s.start_links.map((l) => l.url));
        const extra = (profile.start_urls ?? [])
          .filter((url) => !named.has(url))
          .map((url) => ({ label: "", url }));
        const merged = { ...s, start_links: [...s.start_links, ...extra] };
        setLocal(merged);
        setSaved(merged);
      })
      .catch((e: unknown) => showErrorToast(errorText(e)));
    return () => {
      alive = false;
    };
  }, [profile.id, profile.start_urls]);

  const dirty = JSON.stringify(settings) !== JSON.stringify(saved);

  const runCheck = React.useCallback(async () => {
    setChecking(true);
    try {
      setCheck(await checkProfile(profile.id));
    } catch (e) {
      showErrorToast(errorText(e));
    } finally {
      setChecking(false);
    }
  }, [profile.id]);

  const runUnique = async () => {
    setUniqueBusy(true);
    setUniqueResult(null);
    try {
      const outcome = await makeUnique(profile.id);
      setUniqueResult(outcome);
      if (outcome.check) setCheck(outcome.check);
      if (outcome.warning) {
        showErrorToast("New device made, with a warning", {
          description: outcome.warning,
        });
      } else {
        showSuccessToast("New unique device made");
      }
    } catch (e) {
      showErrorToast(errorText(e));
    } finally {
      setUniqueBusy(false);
    }
  };

  const runDuplicates = async () => {
    setDupBusy(true);
    try {
      setDuplicates(await findDuplicates());
    } catch (e) {
      showErrorToast(errorText(e));
    } finally {
      setDupBusy(false);
    }
  };

  const pickFolder = async () => {
    const chosen = await openDialog({
      directory: true,
      multiple: false,
      defaultPath: settings.upload_folder ?? undefined,
    });
    if (typeof chosen === "string") {
      setLocal((s) => ({ ...s, upload_folder: chosen }));
    }
  };

  const save = async () => {
    setSaving(true);
    try {
      const stored = await setSettings(profile.id, settings);
      setLocal(stored);
      setSaved(stored);
      showSuccessToast("MultiFace settings saved");
    } catch (e) {
      showErrorToast(errorText(e));
    } finally {
      setSaving(false);
    }
  };

  const updateLink = (index: number, field: "label" | "url", value: string) =>
    setLocal((s) => ({
      ...s,
      start_links: s.start_links.map((l, i) =>
        i === index ? { ...l, [field]: value } : l,
      ),
    }));

  const openTestPage = async (url: string) => {
    try {
      await invoke("open_url_with_profile", {
        profileId: profile.id,
        url,
        consentToken: null,
      });
    } catch (e) {
      showErrorToast(errorText(e));
    }
  };

  const myDuplicates = (duplicates ?? []).filter((g) =>
    g.profiles.includes(profile.id),
  );
  const report = check?.report;

  return (
    <div className="flex flex-col gap-6" data-slot="multiface-panel">
      <div className="flex items-center justify-between gap-3">
        <div>
          <h3 className="font-semibold text-base">MultiFace</h3>
          <p className="text-muted-foreground text-xs">by Naimat</p>
        </div>
        {report && (
          <div className="text-right">
            <div
              className={cn(
                "font-bold text-2xl tabular-nums",
                scoreColor(report.score),
              )}
            >
              {report.score}
            </div>
            <div className="text-muted-foreground text-xs">validity score</div>
          </div>
        )}
      </div>

      <RepostPanel profileId={profile.id} openInProfile={openTestPage} />

      <details className="group rounded-lg border bg-card">
        <summary className="cursor-pointer select-none p-3 font-medium text-sm">
          More tools (fingerprint checks, upload folder, start links, benchmark)
        </summary>
        <div className="flex flex-col gap-6 border-t p-3">
          {/* Make unique */}
          <div className="flex flex-col gap-3">
            <SectionHeader
              icon={<LuSparkles className="size-4" />}
              title="Make unique"
            />
            <Card>
              <p className="text-muted-foreground text-sm">
                Draws a new real device for this profile, again if its GPU maker
                is not on this PC or its canvas matches another profile, then
                places its GPS in a home area near the proxy's city.
              </p>
              <Button
                onClick={() => void runUnique()}
                disabled={uniqueBusy || isRunning}
                className="h-11"
              >
                <LuSparkles aria-hidden="true" />
                {uniqueBusy ? "Making a new device…" : "Make unique (1 click)"}
              </Button>
              {isRunning && (
                <p className="text-muted-foreground text-xs">
                  Close the profile first.
                </p>
              )}
              {uniqueResult && (
                <p className="text-sm">
                  {uniqueResult.devices_drawn === 1
                    ? "1 device drawn."
                    : `${uniqueResult.devices_drawn} devices drawn.`}{" "}
                  {uniqueResult.warning ?? "It fits this PC."}
                </p>
              )}
            </Card>
          </div>

          {/* Validity checker */}
          <div className="flex flex-col gap-3">
            <SectionHeader
              icon={<LuShieldCheck className="size-4" />}
              title="Validity checker"
            >
              <Button
                size="sm"
                variant="soft"
                onClick={() => void runCheck()}
                disabled={checking}
              >
                {checking ? "Checking…" : report ? "Check again" : "Check now"}
              </Button>
            </SectionHeader>
            <Card>
              {!report && !checking && (
                <p className="text-muted-foreground text-sm">
                  Checks the fingerprint against this PC and the proxy's exit
                  IP: OS, Chrome version, RAM, CPU, screen and taskbar, GPU
                  maker, timezone, language, GPS, UDP and canvas.
                </p>
              )}
              {check?.exit?.ip && (
                <p className="text-sm">
                  Proxy exit: <b>{check.exit.ip}</b>
                  {check.exit.city ? ` · ${check.exit.city}` : ""}
                  {check.exit.country_code
                    ? `, ${check.exit.country_code}`
                    : ""}
                  {check.exit.timezone ? ` · ${check.exit.timezone}` : ""}
                </p>
              )}
              {check && check.host_gpus.length > 0 && (
                <p className="text-muted-foreground text-xs">
                  This PC draws with:{" "}
                  {check.host_gpus.map((g) => g.name).join(", ")}
                </p>
              )}
              {report && (
                <ul className="flex flex-col gap-2">
                  {report.checks.map((c) => (
                    <li
                      key={`${c.id}-${c.title}`}
                      className="flex items-start gap-2"
                    >
                      <span
                        className={cn(
                          "mt-0.5 min-w-12 shrink-0 rounded-full px-1.5 py-0.5 text-center font-bold text-[10px]",
                          LEVEL_STYLE[c.level].className,
                        )}
                      >
                        {LEVEL_STYLE[c.level].label}
                      </span>
                      <span className="min-w-0 text-sm">
                        {c.title}
                        {c.detail && (
                          <span className="block text-muted-foreground text-xs">
                            {c.detail}
                          </span>
                        )}
                      </span>
                    </li>
                  ))}
                </ul>
              )}
            </Card>
          </div>

          {/* Duplicate checker */}
          <div className="flex flex-col gap-3">
            <SectionHeader
              icon={<LuCopy className="size-4" />}
              title="Duplicate checker"
            >
              <Button
                size="sm"
                variant="soft"
                onClick={() => void runDuplicates()}
                disabled={dupBusy}
              >
                {dupBusy ? "Comparing…" : "Compare all profiles"}
              </Button>
            </SectionHeader>
            {duplicates && (
              <Card>
                {myDuplicates.length === 0 ? (
                  <p className="text-sm">
                    No other profile looks like this one.
                  </p>
                ) : (
                  <ul className="flex flex-col gap-1 text-sm">
                    {myDuplicates.map((g) => (
                      <li key={`${g.kind}-${g.value}`}>
                        This profile {DUPLICATE_TEXT[g.kind]}{" "}
                        {g.profiles.length - 1 === 1
                          ? "1 other profile"
                          : `${g.profiles.length - 1} other profiles`}
                        . Press Make unique on one of them.
                      </li>
                    ))}
                  </ul>
                )}
                <p className="text-muted-foreground text-xs">
                  {duplicates.length === 0
                    ? "All profiles are different devices."
                    : `${duplicates.length} shared trait(s) across all profiles.`}
                </p>
              </Card>
            )}
          </div>

          {/* Upload folder */}
          <div className="flex flex-col gap-3">
            <SectionHeader
              icon={<LuFolderOpen className="size-4" />}
              title="Upload folder"
            />
            <Card>
              <p className="text-muted-foreground text-sm">
                Facebook and YouTube Studio's file picker opens straight in this
                folder.
              </p>
              <div className="flex gap-2">
                <Input
                  readOnly
                  value={settings.upload_folder ?? ""}
                  placeholder="No folder chosen"
                  aria-label="Upload folder"
                  className="font-mono text-xs"
                />
                <Button variant="outline" onClick={() => void pickFolder()}>
                  Browse…
                </Button>
                {settings.upload_folder && (
                  <Button
                    variant="ghost"
                    size="icon"
                    aria-label="Remove upload folder"
                    onClick={() =>
                      setLocal((s) => ({ ...s, upload_folder: null }))
                    }
                  >
                    <LuX />
                  </Button>
                )}
              </div>
              <div className="flex items-center gap-2 text-sm">
                <Checkbox
                  id="multiface-reset-folder"
                  checked={settings.reset_upload_folder_on_launch}
                  onCheckedChange={(v) =>
                    setLocal((s) => ({
                      ...s,
                      reset_upload_folder_on_launch: v === true,
                    }))
                  }
                />
                <label htmlFor="multiface-reset-folder">
                  Go back to this folder every time the profile opens
                </label>
              </div>
            </Card>
          </div>

          {/* Start links */}
          <div className="flex flex-col gap-3">
            <SectionHeader
              icon={<LuLink className="size-4" />}
              title="Start links"
            />
            <Card>
              <p className="text-muted-foreground text-sm">
                Open as tabs when the profile starts, such as Facebook's upload
                page and YouTube Studio's upload page.
              </p>
              {settings.start_links.map((link, i) => (
                <div key={i} className="flex gap-2">
                  <Input
                    value={link.label}
                    onChange={(e) => updateLink(i, "label", e.target.value)}
                    placeholder="Name, e.g. FB upload"
                    aria-label="Link name"
                    className="w-36 shrink-0"
                  />
                  <Input
                    value={link.url}
                    onChange={(e) => updateLink(i, "url", e.target.value)}
                    placeholder="https://…"
                    aria-label="Link address"
                  />
                  <Button
                    variant="ghost"
                    size="icon"
                    aria-label="Remove link"
                    onClick={() =>
                      setLocal((s) => ({
                        ...s,
                        start_links: s.start_links.filter((_, j) => j !== i),
                      }))
                    }
                  >
                    <LuTrash2 />
                  </Button>
                </div>
              ))}
              <Button
                variant="outline"
                className="self-start"
                onClick={() =>
                  setLocal((s) => ({
                    ...s,
                    start_links: [...s.start_links, { label: "", url: "" }],
                  }))
                }
              >
                <LuPlus aria-hidden="true" />
                Add link
              </Button>
            </Card>
          </div>

          <div className="flex items-center justify-end gap-2">
            {dirty && (
              <span className="text-muted-foreground text-xs">
                Unsaved changes
              </span>
            )}
            <Button onClick={() => void save()} disabled={!dirty || saving}>
              {saving ? "Saving…" : "Save upload folder and links"}
            </Button>
          </div>

          {/* Test pages */}
          <div className="flex flex-col gap-3">
            <SectionHeader
              icon={<LuFlaskConical className="size-4" />}
              title="Test fingerprint"
            />
            <Card>
              <p className="text-muted-foreground text-sm">
                Opens inside this profile, through its proxy. Look for "lies: 0"
                on CreepJS and a DNS country that matches the proxy.
              </p>
              <div className="flex flex-wrap gap-2">
                {TEST_PAGES.map((page) => (
                  <Button
                    key={page.url}
                    variant="outline"
                    size="sm"
                    onClick={() => void openTestPage(page.url)}
                  >
                    {page.label}
                  </Button>
                ))}
              </div>
            </Card>
          </div>

          <BenchmarkPanel
            profileId={profile.id}
            isRunning={isRunning}
            openInProfile={openTestPage}
          />
        </div>
      </details>
    </div>
  );
}

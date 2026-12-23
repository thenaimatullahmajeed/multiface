// MultiFace by Naimat: tells the person when a backup the last session left
// unfinished goes on and when it is done, and when a new PC got its data.

import { listen } from "@tauri-apps/api/event";
import * as React from "react";
import { driveStatus } from "@/lib/backup";
import { showSuccessToast, showToast } from "@/lib/toast-utils";

export function BackupNotice() {
  React.useEffect(() => {
    let timer = 0;
    let live = true;
    const wait = async () => {
      const s = await driveStatus().catch(() => null);
      if (!live) return;
      if (s?.enabled && (s.pending || s.phase !== "done")) {
        timer = window.setTimeout(() => void wait(), 5000);
      } else if (s?.enabled) {
        showSuccessToast("Everything is backed up to your Google Drive");
      }
    };
    void driveStatus()
      .then((s) => {
        if (!live || !s.enabled || !s.pending) return;
        showToast({
          type: "loading",
          id: "multiface-backup",
          title: "Finishing your last backup…",
          description: "You can go on working. Keep MultiFace open.",
          duration: 8000,
        });
        void wait();
      })
      .catch(() => {});
    const restored = listen("multiface-restored", () =>
      showSuccessToast("Your settings came back from Google Drive"),
    );
    return () => {
      live = false;
      window.clearTimeout(timer);
      void restored.then((u) => u());
    };
  }, []);
  return null;
}

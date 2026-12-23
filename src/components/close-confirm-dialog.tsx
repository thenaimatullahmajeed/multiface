import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { type DriveStatus, driveStatus } from "@/lib/backup";
import { showErrorToast } from "@/lib/toast-utils";
import { RippleButton } from "./ui/ripple";

export function CloseConfirmDialog() {
  const { t, i18n } = useTranslation();
  const [isOpen, setIsOpen] = useState(false);
  // MultiFace: what of the Google backup is still on its way.
  const [backup, setBackup] = useState<DriveStatus | null>(null);
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    if (!isOpen) return;
    const load = () => void driveStatus().then(setBackup, () => {});
    load();
    const id = window.setInterval(load, 1500);
    return () => window.clearInterval(id);
  }, [isOpen]);

  const unsaved = Boolean(backup?.running && backup.pending);

  const handleBackupQuit = async () => {
    setSaving(true);
    try {
      await invoke("multiface_drive_backup_now");
      await invoke("confirm_quit");
    } catch {
      showErrorToast(
        "Google Drive could not be reached. Your data is safe on this PC and is backed up the next time MultiFace opens.",
      );
    } finally {
      setSaving(false);
    }
  };

  useEffect(() => {
    const unlistenPromise = listen("close-confirm-requested", () => {
      setIsOpen(true);
    });
    return () => {
      void unlistenPromise.then((u) => {
        u();
      });
    };
  }, []);

  // The native tray menu is built in Rust and cannot read the active language,
  // so push localized labels to it on mount and whenever the language changes.
  useEffect(() => {
    const syncTrayMenu = () => {
      void invoke("update_tray_menu", {
        showLabel: t("tray.show"),
        quitLabel: t("tray.quit"),
      }).catch(() => {
        // Tray is desktop-only; ignore on platforms without one.
      });
    };
    syncTrayMenu();
    i18n.on("languageChanged", syncTrayMenu);
    return () => {
      i18n.off("languageChanged", syncTrayMenu);
    };
  }, [t, i18n]);

  const handleMinimize = async () => {
    setIsOpen(false);
    try {
      await invoke("hide_to_tray");
    } catch (error) {
      console.error("Failed to hide to tray:", error);
    }
  };

  const handleQuit = async () => {
    setIsOpen(false);
    try {
      await invoke("confirm_quit");
    } catch (error) {
      console.error("Failed to quit app:", error);
    }
  };

  return (
    <Dialog open={isOpen} onOpenChange={setIsOpen}>
      <DialogContent className="sm:max-w-md">
        <DialogHeader>
          <DialogTitle>{t("closeConfirm.title")}</DialogTitle>
          <DialogDescription>{t("closeConfirm.description")}</DialogDescription>
        </DialogHeader>
        {(unsaved || saving) && (
          <p className="rounded-lg bg-warning/10 p-3 text-sm text-warning">
            Your latest changes are still being backed up to Google Drive.
            Please wait a moment. If you quit now, the backup goes on by itself
            the next time MultiFace opens.
          </p>
        )}
        <DialogFooter>
          {(unsaved || saving) && (
            <RippleButton
              disabled={saving}
              onClick={() => {
                void handleBackupQuit();
              }}
            >
              {saving ? "Backing up…" : "Back up, then quit"}
            </RippleButton>
          )}
          <RippleButton
            variant="outline"
            onClick={() => {
              void handleMinimize();
            }}
          >
            {t("closeConfirm.minimize")}
          </RippleButton>
          <RippleButton
            variant="destructive"
            onClick={() => {
              void handleQuit();
            }}
          >
            {t("closeConfirm.quit")}
          </RippleButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}

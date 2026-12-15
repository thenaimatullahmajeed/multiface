// MultiFace by Naimat: the Repost side panel window. It shows beside the
// browser while YouTube Studio or Meta Business Suite is in front.

import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import * as React from "react";
import { LuX } from "react-icons/lu";
import { RepostQueue } from "@/components/multiface/repost-panel";
import { Button } from "@/components/ui/button";
import { type RepostView, repostGet } from "@/lib/repost";

interface PanelInfo {
  profile_id: string | null;
  profile_name: string | null;
  pinned: boolean;
}

export function RepostSidePanel() {
  const [info, setInfo] = React.useState<PanelInfo | null>(null);
  const [view, setView] = React.useState<RepostView | null>(null);

  React.useEffect(() => {
    void invoke<PanelInfo>("multiface_panel_current").then(setInfo);
    const un = listen<PanelInfo>("multiface-panel", (e) => setInfo(e.payload));
    return () => {
      void un.then((f) => f());
    };
  }, []);

  React.useEffect(() => {
    const id = info?.profile_id;
    if (!id) return;
    const load = () => void repostGet(id).then(setView);
    load();
    const t = window.setInterval(load, 1500);
    return () => window.clearInterval(t);
  }, [info?.profile_id]);

  return (
    <div className="flex h-screen flex-col bg-background text-foreground">
      <div className="flex items-center justify-between border-b px-3 py-2">
        <div className="min-w-0">
          <div className="truncate font-semibold text-sm">
            {info?.profile_name ?? "MultiFace"}
          </div>
          <div className="text-muted-foreground text-xs">
            Today's videos — drag ⋮⋮ into the upload page
          </div>
        </div>
        <Button
          size="sm"
          variant="ghost"
          onClick={() => void invoke("multiface_panel_close")}
          aria-label="Close"
        >
          <LuX className="size-4" />
        </Button>
      </div>
      <div className="min-h-0 flex-1 overflow-y-auto p-3">
        {info?.profile_id && view ? (
          <RepostQueue
            profileId={info.profile_id}
            view={view}
            onView={setView}
          />
        ) : (
          <p className="text-muted-foreground text-sm">Loading…</p>
        )}
      </div>
    </div>
  );
}

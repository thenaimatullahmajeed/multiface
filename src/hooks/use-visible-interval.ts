import * as React from "react";

/** Runs `fn` now and every `ms`, but not while the window is hidden or
 * minimized: nobody is looking, so nothing is spent. */
export function useVisibleInterval(fn: () => void, ms: number) {
  const latest = React.useRef(fn);
  latest.current = fn;
  React.useEffect(() => {
    const run = () => {
      if (document.visibilityState === "visible") latest.current();
    };
    run();
    const id = window.setInterval(run, ms);
    document.addEventListener("visibilitychange", run);
    return () => {
      window.clearInterval(id);
      document.removeEventListener("visibilitychange", run);
    };
  }, [ms]);
}

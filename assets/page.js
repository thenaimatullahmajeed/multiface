// Runs inside TikTok's page. It keeps Studio at the width it is made for, says
// where its "Select video" button is, and can describe the page for a report.
(function (wide) {
  // Too early: the page has no beginning yet. The app comes again when it is shown.
  if (!document.documentElement) return;
  const w = window;
  const shown = (e) => {
    const r = e.getBoundingClientRect(), s = getComputedStyle(e);
    return r.width > 20 && r.height > 12 && s.visibility !== "hidden" && s.display !== "none";
  };
  const words = (e) => (e.innerText || e.textContent || "").replace(/\s+/g, " ").trim();
  w.__wide = wide;
  const size = () => {
    let m = document.querySelector("meta[name=viewport]");
    if (!m && document.head) {
      m = document.createElement("meta");
      m.name = "viewport";
      document.head.append(m);
    }
    const want = w.__wide ? "width=" + w.__wide : "width=device-width, initial-scale=1";
    if (m && m.content !== want) m.content = want;
  };
  size();
  if (w.__office) return w.__office.size();
  let last = "";
  w.__office = {
    size,
    /** The middle of the button in the view's own pixels; "" until it stands still. */
    button() {
      const input = [...document.querySelectorAll("input[type=file]")].find((i) => !i.accept || /video|mp4/i.test(i.accept));
      if (!input) return "";
      let b = null;
      for (let area = input.parentElement; area && !b; area = area.parentElement) {
        const all = [...area.querySelectorAll("button, [role=button]")].filter((e) => shown(e) && !e.disabled);
        b = all.find((e) => /select|choose|upload|video|auswähl|selec|選択/i.test(words(e) + (e.dataset.e2e || "")));
        if (area === document.body) break;
      }
      if (!b && shown(input)) b = input;
      if (!b) return "";
      const r = b.getBoundingClientRect();
      if (r.top < 0 || r.bottom > innerHeight) b.scrollIntoView({ block: "center" });
      const v = visualViewport, k = v.scale * devicePixelRatio;
      const at = Math.round((r.left + r.width / 2 - v.offsetLeft) * k) + "," + Math.round((r.top + r.height / 2 - v.offsetTop) * k);
      const still = at === last;
      last = at;
      return still ? at : "";
    },
    /** Names of buttons and boxes, never what was typed into them. */
    report() {
      const out = [location.origin + location.pathname, innerWidth + "x" + innerHeight + " scale " + visualViewport.scale, navigator.userAgent];
      const pick = "button,a,input,textarea,select,video,iframe,[contenteditable],[role],[data-e2e],[aria-label],h1,h2,h3";
      for (const e of document.querySelectorAll(pick)) {
        if (out.length > 1500) break;
        const r = e.getBoundingClientRect();
        if (e.type === "password") continue;
        const a = [...e.attributes].filter((x) => /^(id|class|type|role|name|accept|placeholder|aria-|data-e2e|data-tt|contenteditable)/.test(x.name)).map((x) => x.name + "=" + x.value.slice(0, 60));
        const typed = e.isContentEditable || /^(input|textarea)$/i.test(e.tagName);
        out.push(e.tagName.toLowerCase() + " [" + a.join(" ") + "] " + (typed ? "(box)" : words(e).slice(0, 50)) + (shown(e) ? "" : " (hidden)") + " @" + [r.left, r.top, r.width, r.height].map(Math.round));
      }
      return out.join("\n");
    },
  };
  // TikTok builds its page again and again; the width stays.
  new MutationObserver(size).observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ["content"] });
})(__WIDE__);

// YouTube Studio: presses "Select files", writes the words, waits for YouTube's
// own check and publishes.
function* all(root) {
  for (const e of root.querySelectorAll("*")) {
    yield e;
    const inner = e.openOrClosedShadowRoot || e.shadowRoot;
    if (inner) yield* all(inner);
  }
}

function button() {
  let picker = null;
  for (const e of all(document)) {
    if (e.localName === "ytcp-uploads-file-picker") picker = e;
  }
  if (!picker) return null;
  const inside = [...all(picker)].concat(
    picker.openOrClosedShadowRoot ? [...all(picker.openOrClosedShadowRoot)] : [],
  );
  const seen = (e) => {
    const r = e.getBoundingClientRect();
    return r.width > 20 && r.height > 12;
  };
  return (
    inside.find((e) => e.id === "select-files-button" && seen(e)) ||
    inside.find((e) => e.localName === "button" && seen(e))
  );
}

function look() {
  const b = button();
  if (b) press(b);
}

/** All that is on the page now, looked through once per turn. */
function page() {
  const list = [...all(document)];
  const dialog = list.find((e) => e.localName === "ytcp-uploads-dialog" && [...all(e)].some(shown));
  const inside = dialog ? [...all(dialog)].concat(dialog.openOrClosedShadowRoot ? [...all(dialog.openOrClosedShadowRoot)] : []) : [];
  return {
    dialog,
    box: (id) => {
      const area = inside.find((e) => e.id === id);
      return area && [...all(area)].find((e) => e.id === "textbox" || e.isContentEditable);
    },
    id: (id) => inside.find((e) => e.id === id && shown(e)),
    radio: (name) => inside.find((e) => e.getAttribute("name") === name && shown(e)),
    named: (re) => inside.find((e) => re.test(e.localName + "." + e.className) && shown(e) && words(e)),
    outside: (name) => list.find((e) => e.localName === name && [...all(e)].some(shown)),
  };
}

function type(box, text) {
  box.focus();
  // Said outright what is written over: another office at work may hold the focus.
  const s = getSelection(), r = document.createRange();
  r.selectNodeContents(box);
  s.removeAllRanges();
  s.addRange(r);
  text.split("\n").forEach((line, n) => {
    if (n) document.execCommand("insertLineBreak");
    if (line) document.execCommand("insertText", false, line);
    else if (!n) document.execCommand("delete");
  });
}

// After Publish, Studio may ask once more because its check still runs or found a claim.
const ANYWAY = /^(publish anyway|publish now|trotzdem veröffentlichen|publicar de todos modos|publicar de todas formas|publier quand même|publicar mesmo assim|pubblica comunque|toch publiceren|yine de yayınla|それでも公開|опубликовать все равно|النشر على أي حال|got it|ok|verstanden|entendido|publish|veröffentlichen)$/i;
const OUT = /video (is )?(published|is now public|processing|will be (public|published))|video (wurde )?veröffentlicht|vídeo publicado|video publicado|vidéo publiée|video pubblicato|動画を公開しました/i;
const said_ = () => [...all(document)].some((e) => /dialog|toast|notification/.test(e.localName) && e.localName !== "ytcp-uploads-dialog" && shown(e) && !e.closest("ytcp-uploads-dialog") && OUT.test(words(e).slice(0, 600)));
/** A question of Studio that lies over the upload. */
function question() {
  for (const e of all(document)) {
    if (!/^(ytcp-prechecks-warning-dialog|ytcp-confirmation-dialog|ytcp-dialog|tp-yt-paper-dialog)$/.test(e.localName) || !shown(e) || e.closest("ytcp-uploads-dialog, ytcp-video-share-dialog")) continue;
    const b = [...all(e)].find((x) => /button/.test(x.localName + x.getAttribute("role")) && ANYWAY.test(words(x)) && shown(x) && !off(x));
    if (b) return b;
  }
  return null;
}
const own = () => {
  const a = [...all(document)].find((e) => e.localName === "a" && /youtu\.be\/|\/shorts\/|watch\?v=/.test(e.href || "") && shown(e));
  if (a) app.postMessage({ link: a.href });
};

/**
 * Only what nobody could ever see holds a video back. Somebody's claim does not, and neither
 * does "Blocked in some countries": the video goes out for everybody else.
 */
const hopeless = (t) => !/no issues/i.test(t) && (/error|fail|rejected|removed|strike|(cannot|can.t) be (published|seen|viewed|played|uploaded)/i.test(t) || /block/i.test(t) && /worldwide|everywhere|(in )?all (countries|territories)/i.test(t));

const chosen = (e) => e.getAttribute("aria-checked") === "true" || e.hasAttribute("checked");

function publish() {
  const p = page();
  if (step === "pressed") {
    // From here on nothing is pressed again.
    const ask = question();
    if (ask && (job.asked = (job.asked || 0) + 1) < 4) return ask.click();
    if (p.outside("ytcp-video-share-dialog") || p.outside("ytcp-uploads-still-processing-dialog") || said_()) {
      own();
      return tell("shared", "Published on YouTube");
    }
    // A window that only went away proves nothing: the list of the channel is asked then.
    if (!p.dialog) return (job.gone ??= Date.now()) < Date.now() - 6000 ? tell("look", "Publish was pressed and the window closed, but Studio said nothing") : undefined;
    if (go("pressed") > 180000) tell("look", "Publish was pressed, but Studio did not confirm it");
    return;
  }
  if (!p.dialog) {
    if (go("open") > 180000) tell("failed", "Studio did not open the upload");
    return;
  }
  const bad = p.named(/error-short|error-area/);
  if (bad) return tell("failed", "Studio says: " + words(bad).slice(0, 160));
  const radio = p.radio("PUBLIC");
  const title = p.box("title-textarea");
  if (!radio && title && shown(title)) {
    if (plain(words(title)) !== plain(job.title)) {
      if (go("title") > 90000) return tell("failed", "The title could not be written");
      tell("step", "Writing the title");
      return type(title, job.title);
    }
    const more = p.box("description-textarea");
    if (more && plain(words(more)) !== plain(job.description)) {
      if (go("description") > 60000) return tell("failed", "The description could not be written");
      tell("step", "Writing the description");
      return type(more, job.description);
    }
    const kids = p.radio(job.kids ? "VIDEO_MADE_FOR_KIDS_MFK" : "VIDEO_MADE_FOR_KIDS_NOT_MFK");
    if (!kids) return go("kids") > 60000 ? tell("failed", "The question about kids was not found") : undefined;
    if (!chosen(kids)) return kids.click();
  }
  if (!radio) {
    const next = p.id("next-button");
    if (next && !off(next)) {
      tell("step", "Going to the last page");
      next.click();
    }
    if (go("next") > 120000) tell("failed", "Studio did not go on to Visibility");
    return;
  }
  if (!chosen(radio)) return radio.click();
  // Published only when every byte is there and Studio's own check is through.
  const line = words(p.named(/progress-label|ytcp-video-upload-progress/));
  if (/uploading|\d\s?%\s*uploaded|waiting|queued/i.test(line) || !line) {
    if (go("upload " + line) > 600000) return tell("failed", "The upload stands still at: " + (line || "no answer"));
    return tell("step", line ? line.slice(0, 80) : "Waiting for the upload");
  }
  if (hopeless(line)) {
    return tell("failed", "Not published, Studio says: " + line.slice(0, 160));
  }
  // A claim says that somebody else owns a piece of the sound or the picture. The video goes out, the claim is noted.
  const claimed = /copyright|restrict|claim|blocked|issues? found/i.test(line) && !/no issues/i.test(line);
  if (claimed && !job.claimed) (job.claimed = true), app.postMessage({ note: line.slice(0, 160) });
  if (!claimed && !/no issues|checks complete/i.test(line) && go("checks") < 1200000) return tell("step", line.slice(0, 80));
  const done = p.id("done-button");
  if (!done || off(done)) return go("done") > 120000 ? tell("failed", "Publish cannot be pressed") : undefined;
  const link = [...all(p.dialog)].find((e) => e.localName === "a" && /youtu\.be\/|\/shorts\/|watch\?v=/.test(e.href || ""));
  if (link) app.postMessage({ link: link.href });
  tell("publish", "Publishing");
  go("pressed");
  setTimeout(() => done.click(), 1500);
}

// The lists of Studio: a video leads to its own page there, which says its public address.
POST = /\/video\/[\w-]{11}\//;
address = (href) => href.replace(/.*\/video\/([\w-]{11}).*/, "https://www.youtube.com/watch?v=$1");
/** Whether everybody can see it, asked at YouTube's public address without any sign-in; a draft or a private one is not there. */
const outside = async (r) => {
  if (/^(draft|private|scheduled|unlisted|blocked)$/.test(r.state) || !/youtube\.com$/.test(location.hostname)) return r.state;
  const x = await fetch("https://www.youtube.com/oembed?format=json&url=" + encodeURIComponent(r.found), { credentials: "omit" });
  // A claimed one is looked at once as a visitor of this country would see it.
  if (claim && x.ok) {
    const t = await fetch(r.found + "&hl=en", { credentials: "omit" }).then((p) => p.text(), () => "");
    away = /"status":"(UNPLAYABLE|ERROR)"/.test(t) && /(not (made this video )?available|blocked).{0,60}(your|this) country/i.test(t);
  }
  // No embedding is no secret: then the word in the channel's own list counts.
  return x.ok ? "live" : r.state === "live" && (x.status === 404 || x.status === 400) ? "review" : r.state;
};
const some = threads;
threads = () => {
  const list = [...deep(document)].filter((e) => e.localName === "ytcp-comment" && shown(e));
  if (!list.length) return some().map((x) => ({ ...x, tips: offers(x.node, x.b) }));
  const one = (e, ...ids) => {
    const inside = [...deep(e)].concat(e.openOrClosedShadowRoot ? [...deep(e.openOrClosedShadowRoot)] : []);
    for (const id of ids) {
      const x = inside.find((y) => (id.startsWith(".") ? y.classList.contains(id.slice(1)) : y.id === id) && words(y));
      if (x) return x;
    }
    return null;
  };
  return list.map((e) => {
    const up = e.closest("ytcp-comment-thread") || e.parentElement;
    const who = one(e, "name", "author-text", "author-name"), text = one(e, "content-text", "content"), b = one(e, "reply-button", "reply-button-end");
    if (!who || !text || !b) return null;
    const title = one(up, "video-title", "title"), a = [...deep(up)].find((x) => x.localName === "a" && POST.test(x.href || ""));
    return { b, node: e, who: words(who).slice(0, 80), text: (text.innerText || words(text)).trim().slice(0, 1200), when: words(one(e, "published-time-text", ".published-time-text")).slice(0, 40), video: words(title).slice(0, 160), link: a ? address(a.href) : "", tips: offers(up, b) };
  }).filter(Boolean);
};

listen(look, publish);

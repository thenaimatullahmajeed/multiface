// What the three site scripts share. The app holds the other end of `app`: it
// presses where it is told, like a finger, and hands over the video.
const app = browser.runtime.connectNative("site");
let job = null;
let timer = 0;
let told = "";
let toldAt = 0;
let step = "";
let since = 0;

const shown = (e) => {
  const r = e.getBoundingClientRect(), s = getComputedStyle(e);
  return r.width > 0 && r.height > 0 && s.visibility !== "hidden" && s.display !== "none";
};
const words = (e) => (e ? e.innerText || e.textContent || "" : "").replace(/\s+/g, " ").trim();
const plain = (s) => s.normalize("NFC").replace(/[\u200B-\u200D\uFEFF\s]+/g, "");
const off = (e) => e.disabled || e.hasAttribute("disabled") || e.getAttribute("aria-disabled") === "true" || e.dataset.disabled === "true";
const presses = (from) => [...from.querySelectorAll("button, [role=button]")].filter(shown);

function tell(state, text) {
  text = String(text || "").replace(/\s+/g, " ").slice(0, 200);
  if (state === "step" && text === told && Date.now() - toldAt < 60000) return;
  told = text;
  toldAt = Date.now();
  app.postMessage({ state, text });
  if (!/^(step|publish)$/.test(state)) {
    clearInterval(timer);
    job = null;
  }
}

/** How long the script has been at this step. */
function go(name) {
  if (step !== name) {
    step = name;
    since = Date.now();
  }
  return Date.now() - since;
}

let spotted = "";
/** Asks for a finger on this element, once it stands still where it can be seen. */
function press(e) {
  let r = e.getBoundingClientRect();
  const v = visualViewport, k = v.scale * devicePixelRatio;
  const x = r.left + r.width / 2 - v.offsetLeft, y = r.top + r.height / 2 - v.offsetTop;
  if (x < 4 || y < 4 || x > v.width - 4 || y > v.height - 4) {
    e.scrollIntoView({ block: "center", inline: "center" });
    r = e.getBoundingClientRect();
  }
  const at = { x: (r.left + r.width / 2 - v.offsetLeft) * k, y: (r.top + r.height / 2 - v.offsetTop) * k };
  const now = Math.round(at.x) + "," + Math.round(at.y);
  const still = now === spotted;
  spotted = now;
  if (still) app.postMessage(at);
  return still;
}

let tries = 0;
/** Puts words into an editor of the site, over what stands there. */
function write(box, text) {
  box.focus();
  const s = getSelection(), r = document.createRange();
  r.selectNodeContents(box);
  s.removeAllRanges();
  s.addRange(r);
  const way = tries++ % 2;
  // The editor sees the selection a moment later; only then the words go in.
  setTimeout(() => {
    if (way) return document.execCommand("insertText", false, text);
    const w = window.wrappedJSObject || window, init = new w.Object(), d = new w.DataTransfer();
    d.setData("text/plain", text);
    init.clipboardData = d;
    init.bubbles = init.cancelable = init.composed = true;
    box.dispatchEvent(new w.ClipboardEvent("paste", init));
  }, 300);
}

/** Names of buttons and boxes for the report; never what was typed into them. */
function report() {
  const out = [location.origin + location.pathname, innerWidth + "x" + innerHeight + " scale " + visualViewport.scale];
  for (const e of document.querySelectorAll("button,a,input,textarea,select,video,iframe,[contenteditable],[role],[data-e2e],[aria-label],h1,h2,h3")) {
    if (out.length > 1200) break;
    if (e.type === "password") continue;
    const r = e.getBoundingClientRect();
    const a = [...e.attributes].filter((x) => /^(id|class|type|role|name|accept|placeholder|aria-|data-e2e|contenteditable)/.test(x.name)).map((x) => x.name + "=" + x.value.slice(0, 60));
    const typed = e.isContentEditable || /^(input|textarea)$/i.test(e.tagName);
    out.push(e.tagName.toLowerCase() + " [" + a.join(" ") + "] " + (typed ? "(box)" : words(e).slice(0, 50)) + (shown(e) ? "" : " (hidden)") + " @" + [r.left, r.top, r.width, r.height].map(Math.round));
  }
  return out.join("\n");
}

// --------------------------------------------- what is only read, or answered

const REPLY = /^(reply|antworten|répondre|responder|rispondi|beantwoorden|yanıtla|odpowiedz|svar|svara|ответить|رد|الرد|جواب دیں|जवाब दें|balas)$/i;
const ANSWER = /^(reply|post|send|comment|post comment|send reply|antworten|posten|senden|kommentieren|répondre|publier|envoyer|commenter|responder|publicar|enviar|comentar|rispondi|pubblica|invia|beantwoorden|plaatsen|verzenden|yanıtla|gönder|odpowiedz|opublikuj|svar|svara|skicka|send svar|ответить|отправить|رد|إرسال|भेजें|بھیجیں|kirim|balas)$/i;
const TIME = /^(just now|now|gerade eben|yesterday|gestern|\d{1,3}\s?(s|sec|m|min|mins|h|hr|hrs|d|w|wk|mo|y|yr|std|tg|wo|sek|j|sem|sett|g|days?|hours?|minutes?|weeks?|months?|years?|seconds?)\.?( ago)?|(vor|il y a|hace|há) .{1,20}|\d{1,4}[-./]\d{1,2}([-./]\d{1,4})?.{0,10}|\w{3,9}\.? \d{1,2}.{0,16})$/i;
const NOISE = /^([·•|,.\s]*|\d[\d.,]*\s?[km]?|author|creator|autor|top fan|follow(ing)?|likes?|like|gefällt mir|j.aime|me gusta|hide|more|edited|pinned|see (translation|original|more)|translate.{0,24}|view (\d+ )?(more )?repl(y|ies)|\d+ repl(y|ies)|show .{0,20}|reply|heart|dislike)$/i;
const said = (e) => (e.getAttribute("aria-label") || words(e)).replace(/\s+/g, " ").trim();

/** Every element of the page, also inside the parts that a site keeps to itself. */
function* deep(root) {
  for (const e of root.querySelectorAll("*")) {
    yield e;
    const inner = e.openOrClosedShadowRoot || e.shadowRoot;
    if (inner) yield* deep(inner);
  }
}

/** The blocks of words inside an element, from top to bottom, none twice. */
function blocks(node) {
  const out = [];
  for (const e of node.querySelectorAll("*")) {
    if (/^(script|style|svg|textarea|input)$/i.test(e.localName) || e.isContentEditable || !shown(e)) continue;
    if (![...e.childNodes].some((n) => n.nodeType === 3 && /[^·•|,.:\s]/.test(n.data))) continue;
    if (out.some((x) => x.e.contains(e))) continue;
    // Smileys of a site are small pictures with their sign as a name.
    let t = "";
    const walk = (n) => {
      for (const c of n.childNodes) {
        if (c.nodeType === 3) t += c.data;
        else if (c.localName === "img") t += /\p{Extended_Pictographic}/u.test(c.alt || "") ? c.alt : "";
        else if (c.localName === "br") t += "\n";
        else walk(c);
      }
    };
    walk(e);
    t = t.replace(/[ \t]+/g, " ").trim();
    if (t) out.push({ e, t });
  }
  return out;
}

/** The comments that stand on the page, each with its own Reply button. */
function threads() {
  const all = [...document.querySelectorAll("button, [role=button], a, span, div")].filter((e) => (!e.children.length || /button/i.test(e.localName + e.getAttribute("role"))) && REPLY.test(said(e)) && shown(e));
  const own = all.filter((e) => !all.some((x) => x !== e && x.contains(e)));
  return own.map((b) => {
    let node = b;
    for (let up = b.parentElement; up && up !== document.body; up = up.parentElement) {
      if (own.some((x) => x !== b && up.contains(x)) || up.getBoundingClientRect().height > 520 || up.querySelector("nav, input[type=search]")) break;
      node = up;
    }
    const list = blocks(node).filter((x) => !b.contains(x.e) && !REPLY.test(x.t));
    const i = list.findIndex((x) => !NOISE.test(x.t) && !TIME.test(x.t));
    if (i < 0) return null;
    const rest = list.slice(i + 1).filter((x) => !NOISE.test(x.t)), text = rest.find((x) => !TIME.test(x.t)), time = rest.find((x) => TIME.test(x.t)) || list.find((x) => TIME.test(x.t));
    if (!text) return null;
    const more = rest.slice(rest.indexOf(text) + 1).filter((x) => !TIME.test(x.t)).sort((a, c) => c.t.length - a.t.length)[0];
    const pic = [...node.querySelectorAll("img[alt]")].map((x) => x.alt).filter((t) => t.length > 3 && !/^(avatar|profile|image)/i.test(t)).sort((a, c) => c.length - a.length)[0];
    return { b, node, who: list[i].t.slice(0, 80), text: text.t.slice(0, 1200), when: time ? time.t.slice(0, 40) : "", video: (more?.t || pic || "").slice(0, 160), link: [...node.querySelectorAll("a[href]")].map((a) => a.href).find((h) => POST.test(h)) || "" };
  }).filter(Boolean);
}
let POST = /\/(video|reel|reels|shorts|posts|videos|photo)\//;

/** Words with which a site marks a post in its own list, each in the languages of the clients. */
const MARKS = [
  ["draft", /^(draft|entwurf|borrador|brouillon|rascunho|bozza|concept|taslak|下書き|черновик|مسودة|مسوّدة|ڈرافٹ|ड्राफ़्ट)$/i],
  // "Blocked" alone may mean one country; only what nobody can see counts as blocked.
  ["blocked", /^(blocked (worldwide|everywhere|in all .{3,20})|removed|rejected|weltweit (blockiert|gesperrt)|taken down)$/i],
  ["private", /^(friends|private|privat|privado|privée?|privato|privé|gizli|非公開|only (you|me)|nur (du|ich)|solo (tú|yo)|доступ ограничен|خاص|نجی|निजी)$/i],
  ["unlisted", /^(unlisted|nicht gelistet|oculto|no listado|non répertoriée?|não listado|non in elenco|verborgen|liste dışı|限定公開|доступ по ссылке|غير مدرج)$/i],
  ["scheduled", /^(scheduled|geplant|programado|programada|programmée?|agendado|programmato|gepland|planlandı|予約投稿|公開予約|запланировано|مجدول)$/i],
  ["review", /^(under review|in review|being reviewed|processing.*|wird (geprüft|überprüft|verarbeitet).*|en revisión|en cours d.examen|審査中)$/i],
  ["live", /^(public|öffentlich|público|publique?|pubblico|openbaar|herkese açık|公開|everyone|jeder|alle|todos|tout le monde|tutti|открытый доступ|عام|علني|عوامی|सार्वजनिक|published|veröffentlicht|publicado|publiée?)$/i],
];
let claim = false;
/** The site says that its own country cannot see it. */
let away = false;
/** What the row around this element says about its post, "" when it says nothing known. */
function mark(e) {
  let seen = "";
  claim = false;
  for (let up = e, k = 0; up && k < 14; k++, up = up.parentElement || up.getRootNode().host) {
    const links = new Set([...deep(up)].filter((a) => a.localName === "a" && POST.test(a.href || "")).map((a) => address(a.href)));
    if (links.size > 1) break;
    for (const x of [...deep(up)]) {
      if (x.children.length > 2 || !shown(x)) continue;
      const t = words(x);
      if (/^(copyright|copyright claim|(partially )?blocked( in (some|\d+) .{3,24})?|blockiert|gesperrt|bloqueado|bloquée?|bloccato|urheberrecht|derechos de autor|droits d.auteur|著作権)$/i.test(t)) claim = true;
      const m = t && t.length < 40 && MARKS.find(([, re]) => re.test(t));
      // A draft or a private one is never drowned by another word in its row.
      if (m && (!seen || seen === "live")) seen = m[0];
    }
    if (seen) break;
  }
  return seen;
}

/** The address of a post by its first words: the nearest link beside them that leads to a post. */
function seek(text, id) {
  const want = plain(text).toLowerCase().slice(0, 34);
  let n = 0, found = "", spot = null;
  for (const a of deep(document)) {
    if (a.localName !== "a" || !POST.test(a.href || "")) continue;
    n++;
    // Its own number, known since the upload, is surer than any words.
    if (id && !found && a.href.includes(id)) return { n: 99, found: address(a.href), state: mark(a) };
  }
  if (want.length > 1) {
    for (const e of deep(document)) {
      if (e.children.length > 6 || !plain(e.textContent || "").toLowerCase().includes(want)) continue;
      if ([...e.children].some((c) => plain(c.textContent || "").toLowerCase().includes(want))) continue;
      for (let up = e, k = 0; up && k < 14 && !found; k++, up = up.parentElement || up.getRootNode().host) {
        const near = up.localName === "a" && POST.test(up.href || "") ? [up] : [...deep(up)].filter((a) => a.localName === "a" && POST.test(a.href || ""));
        if (new Set(near.map((a) => address(a.href))).size > 1) break;
        if (near.length) found = address(near[0].href), (spot = near[0]);
        // Its own row ends here and has no address: the next one up belongs to another post.
        else if ([...deep(up)].some((x) => x.children.length < 3 && shown(x) && ((t) => t && t.length < 40 && MARKS.some(([, re]) => re.test(t)))(words(x)))) break;
      }
      if (found) break;
    }
  }
  if (found || want.length < 2) return { n, found, state: found ? mark(spot) : "" };
  // A draft has no address: only its words and the word "Draft" stand in the list.
  for (const e of deep(document)) {
    if (e.children.length > 2 || !shown(e) || !plain(words(e)).toLowerCase().startsWith(want)) continue;
    const state = mark(e);
    if (/draft|scheduled|private/.test(state)) return { n: n + 1, found, state };
  }
  return { n, found, state: "" };
}
/** Without what a site hangs onto its links. */
let address = (href) => href.replace(/[?#].*$/, "");

const finish = (v) => {
  clearInterval(timer);
  job = null;
  app.postMessage({ done: v });
};
let last = "", calm = 0;
/** True when the page has shown the same number of things for some seconds. */
function still(n) {
  if (last !== String(n)) (last = String(n)), (calm = Date.now());
  return Date.now() - calm > (n ? 2500 : 14000);
}

const MORE = /^(…|\.\.\.)?\s*(read more|mehr (lesen|anzeigen|ansehen)|leer más|ver más|lire la suite|voir plus|ler mais|leggi tutto|altro|lees meer|devamını oku|続きを読む|читать дальше|قراءة المزيد|और पढ़ें)$/i;
const opened = new WeakSet();

/** Answers that the site itself offers under a comment: small buttons with words, below its Reply button. */
function offers(node, b) {
  const line = b.getBoundingClientRect(), out = [];
  for (const e of deep(node)) {
    if (!/^(button|ytcp-button|ytcp-chip|yt-chip-cloud-chip-renderer|ytcp-suggested-reply|ytcp-comment-suggestion)$/.test(e.localName) && e.getAttribute("role") !== "button") continue;
    const r = e.getBoundingClientRect(), t = (e.textContent || "").replace(/\s+/g, " ").trim();
    if (!shown(e) || r.top < line.bottom - 2 || t.length < 2 || t.length > 400) continue;
    if (REPLY.test(t) || ANSWER.test(t) || NOISE.test(t) || TIME.test(t) || MORE.test(t) || /^(cancel|abbrechen|cancelar|annuler|\d+ .*)$/i.test(t)) continue;
    const label = (e.getAttribute("title") || e.getAttribute("aria-label") || "").trim(), whole = label.length > t.length && label.startsWith(t.replace(/(…|\.\.\.)$/, "").slice(0, 12)) ? label : t;
    if (!out.some((x) => x === whole || x.includes(t) || whole.includes(x))) out.push(whole);
  }
  return out.slice(0, 4);
}

const LIKE = /^(heart|like|love|gefällt mir|herz.*|me gusta|j.aime|curtir|amei|mi piace|vind ik leuk|beğen|いいね|нравится|أعجبني|لائک|पसंद करें|suka|lubię to)$/i;
const LIKED = /^(unlike|liked|hearted|remove (heart|like|love)|undo (heart|like)|(remove|undo) .{0,12}heart|gefällt mir nicht mehr|ya no me gusta|je n.aime plus|descurtir|non mi piace più)$/i;
/** The heart of a comment: the site's own small button beside Reply. "" when it has one already, null when there is none. */
function heart(node) {
  const all = [...deep(node), ...(node.openOrClosedShadowRoot ? deep(node.openOrClosedShadowRoot) : [])].filter((e) => (/button/.test(e.localName) || /^(button|radio|switch|checkbox)$/.test(e.getAttribute("role") || "")) && shown(e) && !off(e));
  const b = all.find((e) => /creator-?heart/i.test(e.id + " " + e.className)) || all.find((e) => LIKED.test(said(e))) || all.find((e) => LIKE.test(said(e)));
  if (!b) return null;
  return b.getAttribute("aria-pressed") === "true" || b.getAttribute("aria-checked") === "true" || LIKED.test(said(b)) || b.hasAttribute("hearted") ? "" : b;
}
const alike = (a, b) => a === b || (a.length > 30 && b.length > 30 && a.slice(0, 30) === b.slice(0, 30));
const same = (x, y) => plain(x.who) === plain(y.who) && alike(plain(x.text), plain(y.text));

const visits = {
  posts() {
    if (job.asking) return;
    const r = seek(job.words, job.id);
    // The same words under another number are another video.
    if (job.id && /watch\?v=/.test(r.found) && !r.found.includes(job.id)) r.found = r.state = "";
    if (r.found) {
      // The row fills itself a moment after the title is there.
      if (!r.state && go("row") < 6000) return;
      job.asking = true;
      const say = (state) => finish({ link: r.found, n: r.n, stand: state, claim, away });
      return typeof outside === "function" ? outside(r).then(say, () => say(r.state)) : say(r.state);
    }
    if (still(r.n)) finish({ link: "", n: r.n, stand: r.state });
  },
  talk() {
    // A long comment is opened first, or only its beginning would come along.
    for (const e of deep(document)) if (!e.children.length && MORE.test(words(e)) && shown(e) && !opened.has(e)) opened.add(e), e.click();
    const got = (job.got ??= new Map());
    const all = threads();
    for (const { who, text, when, video, link, tips } of all) got.set(plain(who) + "|" + plain(text).slice(0, 60), { who, text, when, video, link, tips: tips || [] });
    if (!still(got.size)) return;
    if (all.length && got.size < 150 && (job.down || 0) < 8 && go("more") < 60000 && job.size !== got.size) {
      // Further down, as a person would, as long as new ones come.
      job.size = got.size;
      job.down = (job.down || 0) + 1;
      calm = Date.now();
      all.at(-1).b.scrollIntoView({ block: "center" });
      return;
    }
    finish({ all: [...got.values()].slice(0, 150) });
  },
  /** A few hearts, with the pauses of a person. */
  heart() {
    const all = (job.all ??= [...job.list]);
    const next = (v) => (app.postMessage({ one: { id: job.now.id, ...v } }), (job.now = null), (job.wait = Date.now() + 2500 + Math.random() * 5000));
    if (Date.now() < (job.wait || 0)) return;
    if (!job.now) {
      job.now = all.shift();
      if (!job.now) return finish({ over: true });
      step = "";
      job.pressed = job.moved = 0;
    }
    const list = threads(), t = list.find((x) => same(x, job.now));
    if (!t) {
      if (list.length && go("find") > 3000 && job.moved < 5 && Date.now() - (job.at || 0) > 2500) (job.at = Date.now()), job.moved++, list.at(-1).b.scrollIntoView({ block: "center" });
      return go("find") > 30000 ? next({ heart: false }) : undefined;
    }
    const b = heart(t.node);
    if (b === "") return next({ heart: true });
    if (!b) return go("look") > 6000 ? next({ heart: false }) : undefined;
    // Pressed once and never again; a site that shows no sign of it is not pressed a second time.
    if (job.pressed) return go("pressed") > 7000 ? next({ heart: false }) : undefined;
    if (press(b)) (job.pressed = 1), go("pressed");
  },
  /** Some answers one after the other, each noted as soon as it is out. */
  reply() {
    const all = (job.all ??= job.list ? [...job.list] : [{ who: job.who, text: job.text, reply: job.reply }]);
    if (!job.now) {
      job.now = all.shift();
      if (!job.now) return finish({ over: true });
      Object.assign(job, { ...job.now, box: null, asked: 0, wrote: 0, sure: false, moved: 0, at: 0, pressed: 0 });
      step = "";
      tries = 0;
    }
    one_((v) => {
      app.postMessage({ one: { ...v, id: job.now.id } });
      job.now = null;
    });
  },
};
function one_(finish) {
    const match = (x) => same(x, job);
    if (step === "sent") {
      const box = job.box, left = box && box.isConnected && shown(box) ? plain(box.value ?? words(box)) : "";
      if (left !== plain(job.reply)) return go("sent") < 2500 ? undefined : job.heart ? go("heart") : finish({ sent: true });
      if (go("sent") > 30000) finish({ sent: false, sure: false, why: "Send was pressed, but the site did not take it" });
      return;
    }
    const t = threads().find(match);
    if (step === "heart") {
      // The answer is out; the heart comes on top, and when it does not work nothing is lost.
      const h = t && heart(t.node);
      if (h === "") return finish({ sent: true, heart: true });
      if (go("heart") > 9000) return finish({ sent: true });
      if (h && !job.pressed && press(h)) job.pressed = 1;
      return;
    }
    if (!job.box) {
      if (!t) {
        const all = threads();
        if (all.length && go("find") > 3000 && (job.moved || 0) < 6 && Date.now() - (job.at || 0) > 2500) (job.at = Date.now()), (job.moved = (job.moved || 0) + 1), all.at(-1).b.scrollIntoView({ block: "center" });
        return go("find") > 45000 ? finish({ sent: false, sure: true, why: "The comment is not in the list any more" }) : undefined;
      }
      const boxes = [...document.querySelectorAll("textarea, [contenteditable=true], input[type=text]")].filter((e) => shown(e) && !/search|suche/i.test(said(e) + (e.placeholder || "")));
      const near = boxes.filter((e) => t.node.contains(e) || t.node.parentElement?.contains(e));
      if (near.length && job.asked) {
        job.box = near.at(-1);
        return;
      }
      if (go("open") > 30000) return finish({ sent: false, sure: true, why: "The box for the answer did not open" });
      if (Date.now() - (job.asked || 0) > 6000 && press(t.b)) job.asked = Date.now();
      return;
    }
    const box = job.box, now = plain(box.value ?? words(box)), want = plain(job.reply);
    // Some sites put the name of the person before the answer; it may stay there.
    if (now !== want && !(now.endsWith(want) && now.length - want.length < 40)) {
      if (tries > 7) return finish({ sent: false, sure: true, why: "The answer could not be written" });
      if (Date.now() - (job.wrote || 0) > 2600) {
        job.wrote = Date.now();
        if ("value" in box) {
          box.focus();
          box.select();
          if (tries++ % 2) {
            box.value = job.reply;
            box.dispatchEvent(new Event("input", { bubbles: true }));
          } else document.execCommand("insertText", false, job.reply);
        } else write(box, job.reply);
      }
      return;
    }
    let b = null;
    for (let up = box.parentElement, k = 0; up && !b && k < 9; up = up.parentElement, k++) b = [...presses(up)].filter((e) => ANSWER.test(said(e)) && e !== t?.b && !t?.b.contains(e) && !off(e) && (box.compareDocumentPosition(e) & 4 || !t)).at(0);
    if (!b) return go("send") > 20000 ? finish({ sent: false, sure: true, why: "The Send button was not found" }) : undefined;
    if (!job.sure) (job.sure = true), app.postMessage({ state: "publish", text: "Sending the answer" });
    if (press(b)) go("sent");
}

/** Each site has two parts: look() finds its file button, publish() fills in and posts. */
function listen(look, publish) {
  app.onMessage.addListener((m) => {
    // A person took over: from now on nothing is pressed or written here.
    if (m.stop) {
      clearInterval(timer);
      return (job = null);
    }
    if (m.report) return app.postMessage({ report: report() });
    clearInterval(timer);
    job = null;
    const safe = (f) => () => {
      try {
        f();
      } catch (e) {
        tell("step", "Looking again: " + e);
      }
    };
    if (m.visit) {
      job = m.visit;
      step = told = last = "";
      tries = 0;
      calm = Date.now();
      timer = setInterval(safe(() => (typeof gate === "function" && gate()) || visits[job.kind]()), 900);
      return;
    }
    if (m.look) timer = setInterval(safe(look), 700);
    if (m.publish) {
      job = m.publish;
      step = told = "";
      tries = 0;
      timer = setInterval(safe(publish), 1200);
    }
  });
}

import React, { useState, useEffect } from "react";
import { createRoot } from "react-dom/client";
import { Editor, EditorState, ContentState } from "draft-js";
function App() {
  const [st, set] = useState("pick"), [ed, setEd] = useState(EditorState.createEmpty()), [p, setP] = useState(0), [ask, setAsk] = useState(true);
  window.text = ed.getCurrentContent().getPlainText();
  const take = (e) => { if (!e.target.files.length) return; setSt("form"); setEd(EditorState.createWithContent(ContentState.createFromText("video_123"))); let n = 0; const t = setInterval(() => { n += 25; setP(n); if (n >= 100) clearInterval(t); }, 700); };
  const setSt = set;
  if (st === "pick") return <div style={{ padding: 40 }}><input type="file" accept="video/mp4" style={{ display: "none" }} id="f" onChange={take} /><button data-e2e="select_video_button" onClick={() => { window.picks = (window.picks || 0) + 1; if (window.done) document.getElementById("f").click(); }}><b>Select video</b></button></div>;
  if (st === "done") return <h2>Your video has been uploaded to TikTok. It is being processed.</h2>;
  return <div><h2>Upload</h2><div data-e2e="caption_container" style={{ border: "1px solid", minHeight: 60 }}><Editor editorState={ed} onChange={setEd} /></div>
    <span>{p < 100 ? p + "%" : "Uploaded"}</span>
    {ask && <div role="dialog"><p>Turn on automatic content checks?</p><button onClick={() => { window.accepted = 1; }}>Turn on</button><button onClick={() => setAsk(false)}>Cancel</button></div>}
    <div style={{ height: 900 }} /><button data-e2e="post_video_button" disabled={p < 100} onClick={() => { window.posted = ed.getCurrentContent().getPlainText(); window.n = (window.n || 0) + 1; window.done && done("tt", window.posted); setTimeout(() => setSt("done"), 1500); }}>Post</button></div>;
}
function Posts() {
  const [all, set] = useState([]);
  useEffect(() => { fetch("/posts?to=tt").then((r) => r.json()).then(set); }, []);
  return <table><tbody>{all.map((p) => <tr key={p.link}><td><a href={p.link + "?lang=en"}><img alt="" style={{ width: 40, height: 60 }} /></a></td><td><a href={p.link + "?lang=en"}><span>{p.text}</span></a></td><td>Everyone</td></tr>)}</tbody></table>;
}
function Talk() {
  const [all, setAll] = useState([]), [on, setOn] = useState(-1), [ed, setEd] = useState(EditorState.createEmpty());
  useEffect(() => { fetch("/comments?to=tt").then((r) => r.json()).then(setAll); }, []);
  window.text = ed.getCurrentContent().getPlainText();
  return <div><h1>Comments</h1><input placeholder="Search" />{all.map((c, i) => <div key={i} style={{ padding: 12, borderBottom: "1px solid" }}><div style={{ display: "flex" }}><div><span>{c.who}</span><p><span>{c.text}</span></p><div><span>{c.when}</span><button onClick={() => { setOn(i); setEd(EditorState.createEmpty()); }}><div>Reply</div></button><span>3</span></div></div><a href={"/@casa/video/77123456789" + i}><img alt={c.video} style={{ width: 40, height: 60 }} /></a></div>
    {on === i && <div><div style={{ border: "1px solid" }}><Editor editorState={ed} onChange={setEd} placeholder={"Reply to @" + c.who} /></div><button>Cancel</button><button disabled={!window.text} onClick={() => { window.n = (window.n || 0) + 1; window.answered = [c.who, window.text]; window.done && fetch("/answer", { method: "POST", body: JSON.stringify({ to: "tt", who: c.who, text: window.text }) }); setOn(-1); }}>Send</button></div>}</div>)}</div>;
}
createRoot(document.getElementById("r")).render(/content/.test(location.pathname) ? <Posts /> : /comment/.test(location.pathname) ? <Talk /> : <App />);

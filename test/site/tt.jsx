import React, { useState } from "react";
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
createRoot(document.getElementById("r")).render(<App />);

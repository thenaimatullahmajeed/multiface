import React, { useState, useEffect } from "react";
import { createRoot } from "react-dom/client";
import { $getRoot } from "lexical";
import { LexicalComposer } from "@lexical/react/LexicalComposer";
import { PlainTextPlugin } from "@lexical/react/LexicalPlainTextPlugin";
import { RichTextPlugin } from "@lexical/react/LexicalRichTextPlugin";
import { ContentEditable } from "@lexical/react/LexicalContentEditable";
import { LexicalErrorBoundary } from "@lexical/react/LexicalErrorBoundary";
import { OnChangePlugin } from "@lexical/react/LexicalOnChangePlugin";
const who = new URLSearchParams(location.search).get("who") || "Casa Verde";
function App() {
  const [st, set] = useState(0), [ready, setReady] = useState(false);
  useEffect(() => { if (st === 1) setTimeout(() => setReady(true), 2500); }, [st]);
  const B = ({ label, on, dis }) => <div role="button" aria-label={label} aria-disabled={dis || undefined} tabIndex={0} style={{ padding: 10, background: "#ccd", width: 200 }} onClick={() => !dis && on()}>{label}</div>;
  return <div><h1>Create reel</h1><span>{who}</span><div role="button" aria-label="Close" onClick={() => (window.closed = 1)}>x</div>
    {st === 0 && <div><div role="button" tabIndex={0} style={{ padding: 30, border: "1px dashed" }} onClick={() => { window.picks = (window.picks || 0) + 1; if (window.done) document.getElementById("f").click(); }}>Add video<br />or drag and drop</div><input id="f" type="file" accept="video/*,video/mp4" style={{ display: "none" }} onChange={(e) => e.target.files.length && set(1)} /></div>}
    {(st === 1 || st === 2) && <B label="Next" dis={!ready} on={() => { window.nexts = (window.nexts || 0) + 1; set(st + 1); }} />}
    {st === 3 && <LexicalComposer initialConfig={{ namespace: "x", onError: (e) => { window.err = String(e); } }}><RichTextPlugin contentEditable={<ContentEditable aria-label="Describe your reel..." style={{ border: "1px solid", minHeight: 60 }} />} placeholder={null} ErrorBoundary={LexicalErrorBoundary} /><OnChangePlugin onChange={(s) => s.read(() => { window.text = $getRoot().getTextContent(); })} /></LexicalComposer>}
    {st === 3 && <B label="Publish" on={() => { window.posted = window.text; window.n = (window.n || 0) + 1; window.done && done("fb", window.posted); set(4); }} />}
    {st === 4 && <div role="dialog">Your reel is being processed</div>}</div>;
}
const Words = ({ label, sink }) => <LexicalComposer initialConfig={{ namespace: label, onError: (e) => { window.err = String(e); } }}><RichTextPlugin contentEditable={<ContentEditable aria-label={label} role="textbox" style={{ border: "1px solid", minHeight: 40 }} />} placeholder={null} ErrorBoundary={LexicalErrorBoundary} /><OnChangePlugin onChange={(s) => s.read(() => sink($getRoot().getTextContent()))} /></LexicalComposer>;
const Knob = ({ label, on, dis, tall }) => <div role="button" aria-label={label} aria-disabled={dis || undefined} tabIndex={0} style={{ padding: tall ? 40 : 8, background: "#ccd", width: 240 }} onClick={() => !dis && on()}>{label}</div>;
/** The Page itself: its posts, and the window for a new one with pictures. */
function Home() {
  const [open, setOpen] = useState(0), [files, setFiles] = useState([]), [ready, setReady] = useState(false), [posts, setPosts] = useState([]);
  useEffect(() => { fetch("/posts?to=fb").then((r) => r.json()).then(setPosts); }, []);
  const take = (e) => { const all = [...e.target.files]; setFiles(all.map((f) => URL.createObjectURL(f))); window.names = all.map((f) => f.name + ":" + f.size); setTimeout(() => setReady(true), 2500); };
  return <div><h1>{who}</h1><div role="button" tabIndex={0}>What's on your mind?</div><Knob label="Photo/video" on={() => setOpen(1)} />
    {open === 1 && <div role="dialog" aria-label="Create post" style={{ border: "2px solid", padding: 12 }}><Knob label="Close" on={() => (window.closed = 1)} /><Words label="What's on your mind?" sink={(t) => (window.text = t)} />
      {!files.length ? <Knob tall label="Add photos/videos or drag and drop" on={() => { window.picks = (window.picks || 0) + 1; if (window.done) document.getElementById("f").click(); }} /> : files.map((f) => <img key={f} src={f} style={{ width: 120, height: 120 }} />)}
      <input id="f" type="file" multiple accept="image/*,image/heif,image/heic,video/*,video/mp4" style={{ display: "none" }} onChange={take} />{files.length > 0 && !ready && <div role="progressbar" style={{ width: 90, height: 9, background: "red" }} />}
      <Knob label="Next" dis={!ready} on={() => setOpen(2)} /></div>}
    {open === 2 && <div role="dialog" aria-label="Create post" style={{ border: "2px solid", padding: 12 }}><h2>Post settings</h2><Knob label="Post" on={() => { window.posted = window.text; window.n = (window.n || 0) + 1; window.done && done("fb", window.posted, window.names); setTimeout(() => setOpen(0), 1200); }} /></div>}
    {posts.map((p) => <div key={p.link} style={{ border: "1px solid", margin: 6 }}><a href={"/" + who + "?__cft__=1"}>{who}</a> <a href={p.link + "?__cft__[0]=abc&__tn__=x"}>2 h</a><div dir="auto">{p.text.split("\n").map((t, i) => <div key={i} dir="auto">{t}</div>)}</div><Knob label="Like" on={() => {}} /></div>)}</div>;
}
/** The comments of all posts in one list, each with its own answer. */
function Talk() {
  const [all, setAll] = useState([]), [on, setOn] = useState(-1), [sent, setSent] = useState({});
  useEffect(() => { fetch("/comments?to=fb").then((r) => r.json()).then((x) => setTimeout(() => setAll(x), 1500)); }, []);
  return <div><h1>Comments</h1><nav><a href="/x">Home</a></nav><input type="search" aria-label="Search" />{all.map((c, i) => <div key={i} style={{ border: "1px solid", margin: 8, padding: 8 }}><div><a href={"/u" + i}><b>{c.who}</b></a> · <span>{c.when}</span></div><div dir="auto">{c.text}</div><div style={{ display: "flex", gap: 9 }}><span role="button" onClick={() => {}}>Like</span><span role="button" onClick={() => { setOn(i); window.opened = (window.opened || 0) + 1; }}>Reply</span><span role="button">Hide</span></div>
    <a href={"/reel/77" + i + "/"}><span>{c.video}</span></a>{sent[i] && <div>{sent[i]}</div>}
    {on === i && <div><Words label={"Reply to " + c.who} sink={(t) => (window.text = t)} /><Knob label="Post comment" on={() => { window.n = (window.n || 0) + 1; window.answered = [c.who, window.text]; window.done && fetch("/answer", { method: "POST", body: JSON.stringify({ to: "fb", who: c.who, text: window.text }) }); setSent({ ...sent, [i]: window.text }); setOn(-1); }} /></div>}</div>)}</div>;
}
createRoot(document.getElementById("r")).render(/^\/me/.test(location.pathname) ? <Home /> : /^\/professional/.test(location.pathname) ? <Talk /> : <App />);

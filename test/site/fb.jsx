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
createRoot(document.getElementById("r")).render(<App />);

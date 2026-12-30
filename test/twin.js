// Checks how a video is told apart from others on YouTube: run with node.
const fs = require("fs"), vm = require("vm");
const src = fs.readFileSync(__dirname + "/../assets/web/twin.js", "utf8");
const box = { visits: {}, listen() {}, presses: () => [], words: () => "", location: { hostname: "" } };
vm.createContext(box);
vm.runInContext(src + "\nglobalThis.t = { bare, common, secs, results, given, verdict, drawn };", box);
const { common, secs, results, given, verdict, drawn } = box.t;
let bad = 0;
const check = (n, got, want) => { const ok = JSON.stringify(got) === JSON.stringify(want); if (!ok) bad++; console.log(ok ? "ok  " : "FAIL", n, ok ? "" : JSON.stringify(got)); };
const v = (title, len, lines, own, who = "Some Channel", names = ["Casa Verde"]) => verdict({ title, secs: len, who }, { lines, secs: own, names });
const L = ["Kleines Bad, viel Licht ✨", "Kleines Bad, viel Licht ✨ So wird es hell"];
check("same words, same length", v("Kleines Bad, viel Licht #shorts #bad", 32, L, 31.6), 2);
check("same words, another length", v("Kleines Bad, viel Licht", 45, L, 31.6), 0);
check("a title that YouTube shows cut", v("Kleines Bad, viel Licht ✨ So wird es", 32, L, 32), 2);
check("changed a little, same length: relevant", v("Kleines Bad mit viel Licht!", 32, L, 32), 1);
check("another title, same length", v("Garden path lights for winter", 32, L, 32), 0);
check("no length known", v("Kleines Bad, viel Licht", 0, L, 32), 0);
check("Urdu words", v("چھوٹا سا باتھ روم کیسے روشن کریں؟", 20, ["چھوٹا سا باتھ روم کیسے روشن کریں 😍"], 20.4), 2);
check("a very short title fits many", v("Cute cat", 15, ["Cute cat"], 15), 0);
check("unless it is the creator's own channel", v("Cute cat", 15, ["Cute cat"], 15, "Casa Verde"), 1);
check("only hashtags are no title", v("#fyp #viral", 15, ["#fyp #viral"], 15), 0);
check("lengths", [secs("0:32"), secs("1:02:03"), secs("SHORTS"), secs("32 seconds")], [32, 3723, 0, 0]);
const data = { contents: [{ videoRenderer: { videoId: "aaaaaaaaaaa", title: { runs: [{ text: "Kleines " }, { text: "Bad" }] }, lengthText: { simpleText: "0:32" }, ownerText: { runs: [{ text: "Haus TV" }] } } },
  { shortsLockupViewModel: { onTap: { innertubeCommand: { reelWatchEndpoint: { videoId: "bbbbbbbbbbb" } } }, overlayMetadata: { primaryText: { content: "Viel Licht" } } } },
  { lockupViewModel: { contentId: "ccccccccccc", contentType: "LOCKUP_CONTENT_TYPE_VIDEO", metadata: { lockupMetadataViewModel: { title: { content: "Neu; so" } } }, contentImage: { a: [{ text: "1:05" }] } } },
  { lockupViewModel: { contentId: "PLddddddddd", contentType: "LOCKUP_CONTENT_TYPE_PLAYLIST", metadata: {} } }] };
check("videos, Shorts and the newer boxes are read", results(data), [{ id: "aaaaaaaaaaa", title: "Kleines Bad", secs: 32, who: "Haus TV" }, { id: "bbbbbbbbbbb", title: "Viel Licht", secs: 0, who: "" }, { id: "ccccccccccc", title: "Neu; so", secs: 65, who: "" }]);
check("the page's own data is found", given({ scripts: [{ textContent: "var x = 1;" }, { textContent: `var ytInitialData = ${JSON.stringify(data)};` }] }), data);
check("no data, no answer", given({ scripts: [] }), null);
const a = (href, text) => ({ getAttribute: (k) => (k === "href" ? href : null), textContent: text });
check("and what stands on the page, when the data is packed anew", drawn({ querySelectorAll: () => [a("/watch?v=KJ2Lvi9kG2Q&pp=x", " How to Read Faster "), a("/shorts/cRoaZ3cfX_k", "How to Read Faster"), a("/@channel", "No video")] }), [{ id: "KJ2Lvi9kG2Q", title: "How to Read Faster", secs: 0, who: "" }, { id: "cRoaZ3cfX_k", title: "How to Read Faster", secs: 0, who: "" }]);
process.exit(bad ? 1 : 0);

// Test builds only: says what a site would see.
const w = window.wrappedJSObject;
browser.runtime.connectNative("site").postMessage({ probe: [location.href, w.Intl.DateTimeFormat().resolvedOptions().timeZone, String(new w.Date().getTimezoneOffset()), w.navigator.language, w.navigator.languages.join(), typeof w.RTCPeerConnection, w.navigator.userAgent, w.document.cookie, w.innerWidth + "x" + w.innerHeight, document.visibilityState].join(" | ") });
document.cookie = "seen=1; max-age=9999";

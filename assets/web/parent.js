/* global ExtensionAPI, Services, Ci, Cc, ChromeUtils */
// Runs in the engine itself. Every page belongs to an office, and every request
// of that page leaves through the door of that office. What belongs to no office,
// or to one whose door is not known, does not leave at all.
"use strict";

const pps = Cc["@mozilla.org/network/protocol-proxy-service;1"].getService(Ci.nsIProtocolProxyService);
const nowhere = pps.newProxyInfo("http", "127.0.0.1", 9, "", "", 0, 5, null);
let rules = {};
/** The last decisions, for the report. */
const saw = [];
let armed = false;

const doors = {
  QueryInterface: ChromeUtils.generateQI(["nsIProtocolProxyChannelFilter"]),
  applyFilter(channel, was, answer) {
    let to = nowhere;
    let who = "";
    try {
      who = channel.loadInfo.originAttributes.geckoViewSessionContextId;
      const r = rules[who];
      if (saw.length > 40) saw.shift();
      saw.push([channel.URI.host, who, r ? r.port : -1]);
      if (r) to = r.port ? pps.newProxyInfo("http", "127.0.0.1", r.port, "", "", 0, 30, null) : null;
    } catch (e) {
      // Not a page of an office.
      saw.push(["", String(e), -1]);
    }
    answer.onProxyFilterResult(to);
  },
};

/** The clock and the language of the office's country, before its first page opens. */
function dress(bc) {
  try {
    if (!bc || bc !== bc.top) return;
    const r = rules[bc.originAttributes.geckoViewSessionContextId];
    if (!r) return;
    if (r.zone && bc.timezoneOverride !== r.zone) bc.timezoneOverride = r.zone;
    if (r.lang && bc.languageOverride !== r.lang) bc.languageOverride = r.lang;
  } catch (e) {
    Cu.reportError(e);
  }
}

const born = { observe: (bc) => dress(bc) };

function every(f) {
  for (const w of Services.wm.getEnumerator("navigator:geckoview")) {
    const b = w.browser || w.moduleManager?.browser;
    if (b?.browsingContext) f(b.browsingContext);
  }
}

const HOSTS = ["facebook.com", "youtube.com", "google.com", "tiktok.com"];

function jar(office) {
  const out = [];
  for (const c of Services.cookies.cookies) {
    if (c.originAttributes.geckoViewSessionContextId !== office) continue;
    if (rules[office]?.test === c.host) {
      out.push(c);
      continue;
    }
    if (!HOSTS.some((h) => c.host === h || c.host.endsWith("." + h))) continue;
    out.push(c);
  }
  return out;
}

this.office = class extends ExtensionAPI {
  onStartup() {}

  onShutdown() {
    if (!armed) return;
    armed = false;
    pps.unregisterChannelFilter(doors);
    Services.obs.removeObserver(born, "browsing-context-attached");
  }

  getAPI() {
    if (!armed) {
      armed = true;
      pps.registerChannelFilter(doors, 0);
      Services.obs.addObserver(born, "browsing-context-attached");
    }
    return {
      office: {
        async rules(all) {
          rules = JSON.parse(all);
          every(dress);
          return Object.keys(rules).length;
        },
        async seen() {
          return JSON.stringify({ saw, have: Object.keys(rules) });
        },
        /** Only whether the site's own mark of a sign-in is there. */
        async signed(office) {
          const now = Date.now() / 1000;
          const has = (host, name) => jar(office).some((c) => c.name === name && c.value && (c.host === rules[office]?.test || c.host === host || c.host.endsWith("." + host)) && (c.isSession || (c.expiry > 1e11 ? c.expiry / 1000 : c.expiry) > now));
          return { fb: has("facebook.com", "c_user"), yt: has("youtube.com", "SAPISID") || has("google.com", "SAPISID"), tt: has("tiktok.com", "sessionid") };
        },
        /** What works behind the screen makes no sound. */
        async mute(office) {
          every((bc) => bc.originAttributes.geckoViewSessionContextId === office && bc.notifyMediaMutedChanged(true));
          return true;
        },
        async cookies(office) {
          return JSON.stringify(jar(office).map((c) => [c.host, c.path, c.name, c.value, c.isSecure, c.isHttpOnly, c.isSession, c.expiry, c.sameSite, c.schemeMap]));
        },
        async put(office, list) {
          let n = 0;
          for (const [host, path, name, value, secure, http, session, expiry, same, scheme] of JSON.parse(list)) {
            Services.cookies.add(host, path, name, value, secure, http, session, expiry, { geckoViewSessionContextId: office }, same, scheme);
            n++;
          }
          return n;
        },
      },
    };
  }
};

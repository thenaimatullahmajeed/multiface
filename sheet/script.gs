/**
 * MultiFace progress: takes the posts that the app sends and writes them into this Sheet.
 * Paste it in Extensions > Apps Script. It can only touch this one Sheet, and passes the
 * messages of your own bot on to Telegram where Telegram itself is closed. It also watches the
 * phone: when that says nothing for an hour, this script tells you, every hour until it is back.
 * @OnlyCurrentDoc
 */
var FIRST = 6;    // first row of the offices on every tab
var MOST = 40;    // so many offices fit
var DASH = 51;    // first row of the offices on the Dashboard
var KEEP = 200;   // days that stay in Links; older ones move to "Old links"

/** Choose this one above and press Run once: Google then asks what the script may do. */
function allow() {
  UrlFetchApp.fetch('https://api.telegram.org', { muteHttpExceptions: true });
  SpreadsheetApp.getActiveSpreadsheet().getName();
  guard();
}

/** Looks every ten minutes whether the phone still lives; set up once. */
function guard() {
  var there = ScriptApp.getProjectTriggers().some(function (t) { return t.getHandlerFunction() === 'watch'; });
  if (!there) ScriptApp.newTrigger('watch').timeBased().everyMinutes(10).create();
}

/** A message or a file for your own bot. */
function gram(g) {
  if (!/^(getMe|getUpdates|sendMessage|sendDocument|sendPhoto)$/.test(g.method) || !/^\d{6,14}:[\w-]{30,60}$/.test(g.token)) throw new Error('Not a message for Telegram');
  if (g.file) {
    var form = {}, body = g.body || {};
    Object.keys(body).forEach(function (k) { form[k] = String(body[k]); });
    form[g.file.field === 'photo' ? 'photo' : 'document'] = Utilities.newBlob(Utilities.base64Decode(g.file.data), String(g.file.type), String(g.file.name));
    return UrlFetchApp.fetch('https://api.telegram.org/bot' + g.token + '/' + g.method, { method: 'post', payload: form, muteHttpExceptions: true }).getContentText();
  }
  return UrlFetchApp.fetch('https://api.telegram.org/bot' + g.token + '/' + g.method, { method: 'post', contentType: 'application/json', payload: JSON.stringify(g.body || {}), muteHttpExceptions: true }).getContentText();
}

// ------------------------------------------------------- is the phone alive?

/** The phone says every ten minutes that it works. b = { on, token, chat, line } */
function beat(b) {
  var p = PropertiesService.getScriptProperties(), told = +(p.getProperty('told') || 0), was = +(p.getProperty('beat') || 0), now = Date.now();
  p.setProperties({ beat: String(now), on: b.on ? '1' : '', token: String(b.token || ''), chat: String(b.chat || ''), line: String(+b.line || 0), told: '' });
  if (told && b.on) tell(p, '✅ The phone is back after ' + span(now - was) + '. ' + videos(b.line) + ' in line, it goes on where it stopped.');
  try { guard(); return true; } catch (x) { return false; }
}

/** Runs by itself every ten minutes. */
function watch() {
  var p = PropertiesService.getScriptProperties(), was = +(p.getProperty('beat') || 0), told = +(p.getProperty('told') || 0), now = Date.now(), HOUR = 36e5;
  if (!was || p.getProperty('on') !== '1' || now - was < HOUR || now - told < HOUR - 3e5) return;
  p.setProperty('told', String(now));
  tell(p, '📴 The phone says nothing for ' + span(now - was) + '. It is off, or has no internet. ' + videos(p.getProperty('line')) + ' wait, none is lost. Switch it on and look at its internet.');
}

function videos(n) {
  return (+n || 0) + (+n === 1 ? ' video' : ' videos');
}

function span(ms) {
  var m = Math.round(ms / 6e4);
  return m < 90 ? m + ' minutes' : Math.round(m / 60) + ' hours';
}

function tell(p, words) {
  var token = p.getProperty('token'), chat = p.getProperty('chat');
  if (token && chat) gram({ token: token, method: 'sendMessage', body: { chat_id: chat, text: words } });
}

/** The app sends here. */
function doPost(e) {
  var lock = LockService.getScriptLock();
  try {
    var got = JSON.parse(e.postData.contents);
    if (got.gram) return say({ ok: true, gram: gram(got.gram) });
    if (got.beat) return say({ ok: true, watch: beat(got.beat) });
    lock.waitLock(25000);
    var n = take(SpreadsheetApp.getActiveSpreadsheet(), got);
    SpreadsheetApp.flush();
    return say({ ok: true, posts: n, version: 3 });
  } catch (x) {
    return say({ ok: false, error: String(x) });
  } finally {
    lock.releaseLock();
  }
}

/** Opened in a browser, the link only says that it works. */
function doGet() {
  return say({ ok: true, sheet: SpreadsheetApp.getActiveSpreadsheet().getName() });
}

function say(o) {
  return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON);
}

function onOpen() {
  SpreadsheetApp.getUi().createMenu('MultiFace')
    .addItem('Try it with sample posts', 'sampleOn')
    .addItem('Take the samples out', 'sampleOff')
    .addToUi();
}

/** got = { zone, offices: [{id, name, since}], plan: [{day, office, fb, yt, tt}], posts: [{id, day, time, office, site, kind, title, link, state, seen, note}] } */
function take(ss, got) {
  if (ss.getSheetByName('Links').getRange(1, 11).getValue() !== 'Id') throw new Error('this script belongs to the new MultiFace Sheet');
  renew(ss);
  if (got.zone && ss.getSpreadsheetTimeZone() !== got.zone) ss.setSpreadsheetTimeZone(got.zone);
  offices(ss, got.offices || []);
  plan(ss, got.plan || []);
  var n = posts(ss, (got.posts || []).slice(0, 1000));
  old(ss);
  return n;
}

/**
 * Brings a Sheet from before up to the newest words, once: a post is Waiting, Checking, Confirmed or
 * Needs you with its reason in the note, and only the last one counts as something to look at.
 */
function renew(ss) {
  var p = PropertiesService.getDocumentProperties();
  if (p.getProperty('words') === '3') return;
  var n = ss.getSheetByName('Numbers'), d = ss.getSheetByName('Dashboard'), o = people(ss), i;
  var put = function (s, at, v) { if (s) s.getRange(at).setFormula ? (/^=/.test(v) ? s.getRange(at).setFormula(v) : s.getRange(at).setValue(v)) : 0; };
  put(ss.getSheetByName('Links'), 'C1', 'Creator');
  if (o && o.getName() === 'Offices') o.setName('Creators');
  put(o, 'A1', 'Creators'); put(o, 'A5', 'Creator');
  put(ss.getSheetByName('Daily'), 'A5', 'Creator'); put(ss.getSheetByName('Daily'), 'A6', 'All creators');
  put(ss.getSheetByName('Monthly'), 'A16', 'Every creator, month by month'); put(ss.getSheetByName('Monthly'), 'A17', 'Creator');
  put(n, 'R22', 'All creators'); put(n, 'J1', '=IF(OR(Dashboard!$C$4="All offices",Dashboard!$C$4="All creators"),"*",Dashboard!$C$4)');
  put(d, 'B2', 'Every post of every creator, filled in by the MultiFace app'); put(d, 'C4', 'All creators'); put(d, 'F4', '  Choose one creator here and all numbers and charts change');
  put(d, 'K6', 'Needs you'); put(d, 'K7', '=COUNTIFS(Links!$A:$A,">"&K2-7,Links!$C:$C,Numbers!J1,Links!$H:$H,"Needs you")'); put(d, 'K8', '="wait for a word of yours, 7 days"');
  put(d, 'B49', 'Today, creator by creator'); put(d, 'I49', 'What needs a look, all creators'); put(d, 'B50', 'Creator'); put(d, 'I50', 'Creator');
  put(n, 'U3', 'On the way'); put(n, 'V3', 'Needs you');
  for (i = 4; i < 18; i++) {
    put(n, 'U' + i, '=COUNTIFS(Links!$A:$A,$S' + i + ',Links!$C:$C,$J$1,Links!$H:$H,"Checking")+COUNTIFS(Links!$A:$A,$S' + i + ',Links!$C:$C,$J$1,Links!$H:$H,"Waiting")');
    put(n, 'V' + i, '=COUNTIFS(Links!$A:$A,$S' + i + ',Links!$C:$C,$J$1,Links!$H:$H,"Needs you")');
  }
  ['Refused', 'Draft', 'Private', 'Not found', 'Blocked', 'Unlisted', 'Scheduled'].forEach(function (x, k) {
    put(n, 'S' + (22 + k), x);
    put(n, 'T' + (22 + k), '=COUNTIFS(Links!$A:$A,">"&Dashboard!$K$2-30,Links!$C:$C,$J$1,Links!$H:$H,"Needs you",Links!$J:$J,$S' + (22 + k) + '&"*")');
  });
  // More than planned is still only done.
  for (i = FIRST; i < FIRST + MOST; i++) put(o, 'K' + i, '=IF($A' + i + '="","",IF(J' + i + '=0,0,MIN(1,I' + i + '/J' + i + ')))');
  try {
    [['Links', 'H2:H20000'], ['Dashboard', 'M51:M58']].forEach(function (x) {
      var s = ss.getSheetByName(x[0]), r = s.getConditionalFormatRules();
      [['Needs you', '#7a4a00', '#ffe9cf'], ['Waiting', '#565a70', '#eceef4']].forEach(function (c) {
        r.push(SpreadsheetApp.newConditionalFormatRule().whenTextEqualTo(c[0]).setFontColor(c[1]).setBackground(c[2]).setBold(true).setRanges([s.getRange(x[1])]).build());
      });
      s.setConditionalFormatRules(r);
    });
  } catch (x) {
    // Without the colours the words still stand there.
  }
  p.setProperty('words', '3');
}

/** Days count from 30 December 1899 in every sheet; so no time zone can move a post to another day. */
function serial(day) {
  var p = String(day).split('-');
  return Math.round(Date.UTC(+p[0], p[1] - 1, +p[2]) / 864e5) + 25569;
}

/** The name of an office, without signs that a count would misread. */
function named(v) {
  return String(v === undefined || v === null ? '' : v).replace(/^[\s=<>+\-@'*~?]+/, '').replace(/[*?~]/g, '').slice(0, 80) || 'Creator';
}

/** Words of a post are never taken for a formula. */
function text(v, most) {
  v = String(v === undefined || v === null ? '' : v).slice(0, most || 200);
  return /^[=+\-@']/.test(v) ? "'" + v : v;
}

function rows(s, wide) {
  var n = s.getLastRow() - 1;
  return n > 0 ? s.getRange(2, 1, n, wide).getValues() : [];
}

function offices(ss, list) {
  if (!list.length) return;
  var s = people(ss);
  var ids = s.getRange(FIRST, 14, MOST, 1).getValues().map(function (r) { return String(r[0]); });
  list.forEach(function (o) {
    var id = String(o.id), at = ids.indexOf(id);
    if (at < 0) at = ids.indexOf('');
    if (at < 0) return;
    var was = String(s.getRange(FIRST + at, 1).getValue()), name = named(o.name);
    ids[at] = id;
    s.getRange(FIRST + at, 14).setValue(id);
    if (was === name) return;
    s.getRange(FIRST + at, 1).setValue(text(name, 80));
    if (o.since) s.getRange(FIRST + at, 2).setValue(serial(o.since));
    // A new name of an office goes to its old posts too, so that they stay together.
    if (was) [['Links', 3], ['Plan', 2]].forEach(function (x) {
      var t = ss.getSheetByName(x[0]), n = t.getLastRow() - 1;
      if (n < 1) return;
      var r = t.getRange(2, x[1], n, 1);
      r.setValues(r.getValues().map(function (v) { return [text(String(v[0]) === was ? name : v[0], 80)]; }));
    });
  });
  show(ss, ids.filter(String).length);
}

/** The tab with one row for each creator; it had another name before. */
function people(ss) {
  return ss.getSheetByName('Creators') || ss.getSheetByName('Offices');
}

/** Only as many rows as there are creators. */
function show(ss, n) {
  [['Creators', FIRST, 1], ['Daily', FIRST + 1, 30], ['Monthly', 18, 1], ['Dashboard', DASH, 8]].forEach(function (x) {
    var s = x[0] === 'Creators' ? people(ss) : ss.getSheetByName(x[0]), open = Math.min(MOST, Math.max(n, x[2]));
    s.showRows(x[1], open);
    if (open < MOST) s.hideRows(x[1] + open, MOST - open);
  });
}

function plan(ss, list) {
  if (!list.length) return;
  var s = ss.getSheetByName('Plan'), at = {};
  rows(s, 2).forEach(function (r, i) { at[number(r[0]) + '|' + r[1]] = i + 2; });
  var fresh = [];
  list.forEach(function (p) {
    var day = serial(p.day), row = [day, named(p.office), +p.fb || 0, +p.yt || 0, +p.tt || 0], k = day + '|' + named(p.office);
    if (at[k]) s.getRange(at[k], 1, 1, 5).setValues([row]);
    else { at[k] = -1; fresh.push(row); }
  });
  add(s, fresh, 5);
}

function number(v) {
  return v instanceof Date ? serial(Utilities.formatDate(v, SpreadsheetApp.getActiveSpreadsheet().getSpreadsheetTimeZone(), 'yyyy-MM-dd')) : Number(v);
}

function add(s, list, wide) {
  if (!list.length) return;
  var from = s.getLastRow() + 1, need = from + list.length - 1 - s.getMaxRows();
  if (need > 0) s.insertRowsAfter(s.getMaxRows(), need + 500);
  s.getRange(from, 1, list.length, 1).setNumberFormat('ddd d mmm yyyy');
  s.getRange(from, 1, list.length, wide).setValues(list);
}

/** A post comes once when it went out, and again with its link; it keeps its one row. */
function posts(ss, list) {
  var s = ss.getSheetByName('Links'), at = {}, SITE = { fb: 'Facebook', yt: 'YouTube', tt: 'TikTok' }, STATE = { waiting: 'Waiting', checking: 'Checking', confirmed: 'Confirmed' }, WHY = { draft: 'Draft', private: 'Private', unlisted: 'Unlisted', scheduled: 'Scheduled', blocked: 'Blocked', missing: 'Not found', refused: 'Refused' }, fresh = [], place = {};
  if (!list.length) return 0;
  rows(s, 11).forEach(function (r, i) { at[String(r[10])] = { row: i + 2, link: r[6] }; });
  list.forEach(function (p) {
    if (!p.id || !SITE[p.site] || !STATE[p.state] && !WHY[p.state] || !/^\d{4}-\d\d-\d\d$/.test(p.day)) return;
    var was = at[p.id], link = /^https:\/\/\S+$/.test(p.link || '') ? String(p.link).slice(0, 400) : was ? was.link : '';
    var t = String(p.time || '00:00').split(':');
    var row = [serial(p.day), text(p.time, 5), named(p.office), SITE[p.site], p.kind === 'pictures' ? 'Pictures' : 'Video', text(p.title), link, STATE[p.state] || 'Needs you', text(p.seen, 16), text((WHY[p.state] ? WHY[p.state] + (p.note ? '. ' : '') : '') + (p.note || ''), 160), String(p.id),
      STATE[p.state] ? '' : serial(p.day) + (+t[0] * 60 + +t[1]) / 1440 + Math.random() / 1e6];
    if (was) s.getRange(was.row, 1, 1, 12).setValues([row]);
    else if (place[p.id] !== undefined) fresh[place[p.id]] = row;
    else { place[p.id] = fresh.length; fresh.push(row); }
  });
  if (fresh.length) {
    var from = s.getLastRow() + 1;
    add(s, fresh, 12);
    // The hour stays text, or the Sheet makes a number of it.
    [2, 9].forEach(function (c) {
      s.getRange(from, c, fresh.length, 1).setNumberFormat('@');
      s.getRange(from, c, fresh.length, 1).setValues(fresh.map(function (r) { return [r[c - 1]]; }));
    });
  }
  return list.length;
}

/** Once a day: what is older than half a year goes to its own tab, so that the Sheet stays fast. */
function old(ss) {
  var p = PropertiesService.getDocumentProperties(), today = Utilities.formatDate(new Date(), ss.getSpreadsheetTimeZone(), 'yyyy-MM-dd');
  if (p.getProperty('old') === today) return;
  p.setProperty('old', today);
  [['Links', 12, 'Old links'], ['Plan', 5, '']].forEach(function (x) {
    var s = ss.getSheetByName(x[0]), n = 0, all = rows(s, x[1]);
    while (n < all.length && number(all[n][0]) < serial(today) - KEEP) n++;
    if (!n) return;
    if (x[2]) {
      var o = ss.getSheetByName(x[2]);
      if (!o) { o = ss.insertSheet(x[2]); o.getRange(1, 1, 1, 10).setValues([['Date', 'Time', 'Creator', 'Site', 'Kind', 'Title', 'Link', 'Status', 'Confirmed at', 'Note']]); }
      add(o, all.slice(0, n).map(function (r) { return [number(r[0])].concat(r.slice(1, 10).map(function (v) { return text(v, 400); })); }), 10);
    }
    s.deleteRows(2, n);
  });
}

// ------------------------------------------------------------- the samples

function sampleOn() {
  var ss = SpreadsheetApp.getActiveSpreadsheet(), z = ss.getSpreadsheetTimeZone(), out = { offices: [], plan: [], posts: [] };
  var names = ['Sample One', 'Sample Two', 'Sample Three'];
  for (var d = 13; d >= 0; d--) {
    var day = Utilities.formatDate(new Date(Date.now() - d * 864e5), z, 'yyyy-MM-dd');
    names.forEach(function (name, i) {
      if (d === 13) out.offices.push({ id: 'sample-' + i, name: name, since: day });
      out.plan.push({ day: day, office: name, fb: 1, yt: 1, tt: 1 });
      ['fb', 'yt', 'tt'].forEach(function (site, k) {
        var bad = (d * 7 + i * 3 + k) % 17 === 0;
        out.posts.push({ id: 'sample-' + d + '-' + i + site, day: day, time: (9 + i * 3 + k) + ':1' + k, office: name, site: site, title: 'A sample post', link: bad ? '' : 'https://example.com/' + site + d + i, state: bad ? (k ? 'refused' : 'draft') : 'confirmed', seen: bad ? '' : day + ' ' + (9 + i * 3 + k) + ':1' + (k + 3), note: bad && k ? 'A sample reason' : '' });
      });
    });
  }
  take(ss, out);
}

function sampleOff() {
  var ss = SpreadsheetApp.getActiveSpreadsheet(), s = ss.getSheetByName('Links');
  var all = rows(s, 11);
  for (var i = all.length - 1; i >= 0; i--) if (/^sample-/.test(all[i][10])) s.deleteRow(i + 2);
  s = ss.getSheetByName('Plan');
  all = rows(s, 2);
  for (i = all.length - 1; i >= 0; i--) if (/^Sample (One|Two|Three)$/.test(all[i][1])) s.deleteRow(i + 2);
  s = people(ss);
  var own = [];
  for (i = 0; i < MOST; i++) {
    var r = s.getRange(FIRST + i, 1, 1, 14).getValues()[0];
    if (r[13] && !/^sample-/.test(r[13])) own.push([text(r[0], 80), r[1] === '' ? '' : number(r[1]), r[13]]);
  }
  for (i = 0; i < MOST; i++) {
    var o = own[i] || ['', '', ''];
    s.getRange(FIRST + i, 1, 1, 2).setValues([[o[0], o[1]]]);
    s.getRange(FIRST + i, 14).setValue(o[2]);
  }
  show(ss, own.length);
}

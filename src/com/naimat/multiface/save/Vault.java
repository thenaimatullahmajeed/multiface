package com.naimat.multiface.save;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The whole app in one file that only its password opens: offices, their proxies
 * and sign-ins, the record and the line. Whoever has the file and the password
 * has the accounts, so it is never written without one.
 */
final class Vault {
  private static final byte[] MARK = "MULTIFACE3".getBytes(StandardCharsets.US_ASCII);
  private static final int ROUNDS = 310_000;
  static final int KEEP = 7;
  /** What a fresh phone takes over as it is. */
  static final String[] WHOLE = {"posts", "sends", "sendNo", "log", "places", "top", "pace", "prints", "takes", "madeAt", "made", "stopped", "twins"};

  private Vault() {}

  // -------------------------------------------------------------- the lock

  private static SecretKeySpec key(char[] password, byte[] salt) throws GeneralSecurityException {
    PBEKeySpec s = new PBEKeySpec(password, salt, ROUNDS, 256);
    try {
      return new SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(s).getEncoded(), "AES");
    } finally {
      s.clearPassword();
    }
  }

  static byte[] lock(byte[] plain, char[] password) throws GeneralSecurityException, IOException {
    SecureRandom r = new SecureRandom();
    byte[] salt = new byte[16];
    byte[] iv = new byte[12];
    r.nextBytes(salt);
    r.nextBytes(iv);
    ByteArrayOutputStream small = new ByteArrayOutputStream();
    try (GZIPOutputStream z = new GZIPOutputStream(small)) {
      z.write(plain);
    }
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.ENCRYPT_MODE, key(password, salt), new GCMParameterSpec(128, iv));
    c.updateAAD(MARK);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(MARK);
    out.write(salt);
    out.write(iv);
    out.write(c.doFinal(small.toByteArray()));
    return out.toByteArray();
  }

  static boolean locked(byte[] b) {
    if (b.length < MARK.length + 28) return false;
    for (int i = 0; i < MARK.length; i++) if (b[i] != MARK[i]) return false;
    return true;
  }

  static byte[] open(byte[] b, char[] password) throws GeneralSecurityException, IOException {
    int at = MARK.length;
    byte[] salt = java.util.Arrays.copyOfRange(b, at, at + 16);
    byte[] iv = java.util.Arrays.copyOfRange(b, at + 16, at + 28);
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.DECRYPT_MODE, key(password, salt), new GCMParameterSpec(128, iv));
    c.updateAAD(MARK);
    try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(c.doFinal(b, at + 28, b.length - at - 28)))) {
      ByteArrayOutputStream o = new ByteArrayOutputStream();
      Gallery.copy(in, o);
      return o.toByteArray();
    }
  }

  // ----------------------------------------------------------- what is in it

  /** Gathers everything; the sign-ins are asked from the engine, office by office. */
  static void gather(Engine e, Consumer<JSONObject> then) {
    JSONObject all;
    JSONObject rooms = new JSONObject();
    List<JSONObject> offices = new ArrayList<>();
    try {
      all = e.pilot.copy();
      all.put("rooms", rooms).put("testers", e.testers.all()).put("words", words(e)).put("full", full(e));
      for (JSONObject o : e.pilot.offices()) if (e.pilot.rounds.room(o) != null) offices.add(o);
    } catch (JSONException x) {
      then.accept(null);
      return;
    }
    next(e, offices.iterator(), rooms, () -> then.accept(all));
  }

  /** The rest of what this phone knows: the history, the comments, the keys and the ties to the Sheet and Telegram. */
  private static JSONObject full(Engine e) throws JSONException {
    JSONObject now = e.store.copy(), data = new JSONObject(), ties = new JSONObject(), channels = new JSONObject();
    for (String k : WHOLE) if (now.has(k)) data.put(k, now.get(k));
    JSONArray keys = new JSONArray(), named = now.optJSONArray("keys");
    String[] open = e.store.keys();
    for (int i = 0; i < open.length; i++) if (!open[i].isEmpty()) keys.put(new JSONObject().put("name", named.getJSONObject(i).optString("name")).put("key", open[i]));
    for (String k : e.pilot.wire.names()) if (!k.equals("line")) ties.put(k, e.pilot.wire.get(k));
    android.content.SharedPreferences web = e.app.getSharedPreferences("web", 0);
    for (JSONObject o : e.pilot.offices()) if (!web.getString("channel" + o.optString("id"), "").isEmpty()) channels.put(o.optString("id"), web.getString("channel" + o.optString("id"), ""));
    return new JSONObject().put("data", data).put("keys", keys).put("ties", ties).put("channels", channels).put("talk", new JSONObject(e.pilot.talk.copy())).put("no", e.app.getSharedPreferences("copy", 0).getInt("vaultNo", 0));
  }

  /** Puts it back, sealed anew with this phone's own key. Only a phone without offices takes it. */
  private static void fill(Engine e, JSONObject full) {
    JSONArray keys = full.optJSONArray("keys");
    for (int i = 0; keys != null && i < keys.length(); i++) {
      JSONObject k = keys.optJSONObject(i);
      try {
        if (k != null && k.optString("key").length() > 7) e.store.addKey(k.optString("name"), k.optString("key"));
      } catch (Exception x) {
        android.util.Log.w("MultiFaceSave", "key", x);
      }
    }
    JSONObject ties = full.optJSONObject("ties"), channels = full.optJSONObject("channels");
    for (Iterator<String> i = ties == null ? java.util.Collections.emptyIterator() : ties.keys(); i.hasNext(); ) {
      String k = i.next();
      if (k.matches("sheet|bot|botName|chat|chatName|door|day|week") && !e.pilot.wire.has(k)) e.pilot.wire.put(k, ties.optString(k));
    }
    android.content.SharedPreferences.Editor web = e.app.getSharedPreferences("web", 0).edit();
    for (Iterator<String> i = channels == null ? java.util.Collections.emptyIterator() : channels.keys(); i.hasNext(); ) {
      String k = i.next();
      if (k.matches("\\w{1,40}") && channels.optString(k).matches("[\\w-]{10,40}")) web.putString("channel" + k, channels.optString(k));
    }
    web.commit();
    if (full.optJSONObject("talk") != null) e.pilot.talk.take(full.optJSONObject("talk").toString());
    e.app.getSharedPreferences("copy", 0).edit().putInt("vaultNo", Math.max(full.optInt("no"), e.app.getSharedPreferences("copy", 0).getInt("vaultNo", 0))).commit();
  }

  /** The titles and captions that a member or Groq wrote for videos that still wait. */
  private static JSONArray words(Engine e) throws JSONException {
    JSONArray out = new JSONArray();
    for (JSONObject x : e.pilot.entries()) out.put(new JSONObject().put("post", x.optString("post")).put("titles", x.optJSONArray("titles")).put("description", x.optString("description")).put("hashtags", x.optJSONArray("hashtags")).put("own", x.optBoolean("own")).put("ai", x.optString("ai")));
    return out;
  }

  private static void next(Engine e, Iterator<JSONObject> left, JSONObject rooms, Runnable then) {
    if (!left.hasNext()) {
      then.run();
      return;
    }
    JSONObject o = left.next();
    e.pilot.rounds.cookies(o.optString("id"), text -> {
      try {
        JSONObject r = o.optJSONObject("room");
        Proxy p = r == null || !r.optString("net").equals("proxy") ? null : Proxy.open(r.optString("proxy"));
        rooms.put(o.optString("id"), new JSONObject().put("line", p == null ? "" : p.line()).put("cookies", text.isEmpty() ? new JSONArray() : new JSONArray(text)));
      } catch (JSONException x) {
        android.util.Log.w("MultiFaceSave", "room", x);
      }
      next(e, left, rooms, then);
    });
  }

  /** Puts the proxies and the sign-ins of a file back into the offices that came with it. */
  static void refill(Engine e, JSONObject all, boolean fresh) throws JSONException {
    JSONObject rooms = all.optJSONObject("rooms");
    if (rooms == null) return;
    JSONArray words = all.optJSONArray("words");
    e.store.edit(d -> {
      for (int i = 0; words != null && i < words.length(); i++) {
        JSONObject w = words.getJSONObject(i);
        if (w.optString("post").matches("[\\w:.-]+") && !w.optString("post").startsWith("phone:")) Store.map(d, "words").put(w.optString("post"), w);
      }
    });
    // They were on the old phone; here they have to be fetched once more.
    java.util.Map<String, Register.Mark> open = new java.util.HashMap<>();
    for (int i = 0; fresh && words != null && i < words.length(); i++) if (e.store.register.has(words.getJSONObject(i).optString("post"))) open.put(words.getJSONObject(i).optString("post"), new Register.Mark(Register.OPEN, System.currentTimeMillis()));
    e.store.register.putAll(open);
    if (fresh && all.optJSONObject("full") != null) fill(e, all.getJSONObject("full"));
    for (JSONObject o : e.pilot.offices()) {
      JSONObject r = rooms.optJSONObject(o.optString("id"));
      JSONObject room = o.optJSONObject("room");
      if (r == null) continue;
      if (room != null && !r.optString("line").isEmpty()) {
        Proxy p = Proxy.read(r.optString("line"));
        if (p != null) {
          try {
            String sealed = p.seal();
            e.store.edit(d -> room.put("proxy", sealed));
          } catch (Exception x) {
            android.util.Log.w("MultiFaceSave", "seal", x);
          }
        }
      }
    }
    e.pilot.rounds.write();
    for (JSONObject o : e.pilot.offices()) {
      JSONObject r = rooms.optJSONObject(o.optString("id"));
      if (r != null && r.optJSONArray("cookies") != null && r.optJSONArray("cookies").length() > 0) e.pilot.rounds.put(o.optString("id"), r.optJSONArray("cookies").toString());
    }
    if (all.optJSONArray("testers") != null) e.testers.put(all.optJSONArray("testers"));
  }

  // --------------------------------------------------------------- the files

  /** One more file in Downloads/MultiFace; the last seven nights stay. */
  static long write(Context c, String name, byte[] b) throws IOException {
    ContentValues v = new ContentValues();
    v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
    v.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
    v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MultiFace");
    Uri u = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
    if (u == null) throw new IOException("Downloads is not there");
    try (OutputStream o = c.getContentResolver().openOutputStream(u)) {
      o.write(b);
    }
    List<Long> old = new ArrayList<>();
    try (Cursor q = c.getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, new String[] {MediaStore.MediaColumns._ID}, MediaStore.MediaColumns.DISPLAY_NAME + " LIKE 'MultiFace-%.mfb'", null, MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
      while (q != null && q.moveToNext()) old.add(q.getLong(0));
    }
    for (int i = KEEP; i < old.size(); i++) c.getContentResolver().delete(ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, old.get(i)), null, null);
    return b.length;
  }
}

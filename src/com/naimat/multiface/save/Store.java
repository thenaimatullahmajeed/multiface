package com.naimat.multiface.save;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import android.util.Base64;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Everything the app remembers, in one small file on this phone. Groq keys
 * are sealed with a key that never leaves the phone's own key store.
 */
final class Store {
  private final AtomicFile file;
  /** entries, accounts, history, keys, settings, pause. Guarded by `this`. */
  private JSONObject data;
  final Register register;
  /** Goes up with every change. */
  int version;
  private final java.util.concurrent.ScheduledExecutorService disk = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
  private boolean queued;

  Store(Context c) {
    file = new AtomicFile(new File(c.getFilesDir(), "data.json"));
    try {
      data = new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
    } catch (Exception e) {
      data = new JSONObject();
    }
    register = new Register(new File(c.getFilesDir(), "register.log"));
    JSONObject old = data.optJSONObject("history");
    if (old != null) {
      for (java.util.Iterator<String> i = old.keys(); i.hasNext(); ) {
        String post = i.next();
        if (register.get(post) == null) register.put(post, Register.SAVED, old.optLong(post));
      }
      data.remove("history");
    }
  }

  /** The data itself, for the main thread, which alone changes it. */
  JSONObject live() {
    return data;
  }

  interface Edit {
    void on(JSONObject data) throws JSONException;
  }

  synchronized void edit(Edit e) {
    version++;
    try {
      e.on(data);
    } catch (Exception x) {
      android.util.Log.w("MultiFaceSave", "not done", x);
    }
    // Many small changes in a row are written once, beside the screen.
    if (queued) return;
    queued = true;
    disk.schedule(this::flush, 900, java.util.concurrent.TimeUnit.MILLISECONDS);
  }

  /** Writes everything now; before and after a post, where a lost word would cost a post. */
  void flush() {
    synchronized (file) {
      try {
        byte[] b;
        synchronized (this) {
          queued = false;
          b = data.toString().getBytes(StandardCharsets.UTF_8);
        }
        FileOutputStream out = file.startWrite();
        try {
          out.write(b);
          file.finishWrite(out);
        } catch (Exception x) {
          file.failWrite(out);
        }
      } catch (Exception x) {
        android.util.Log.w("MultiFaceSave", "not saved", x);
      }
    }
  }

  static JSONArray list(JSONObject in, String name) throws JSONException {
    JSONArray a = in.optJSONArray(name);
    if (a == null) in.put(name, a = new JSONArray());
    return a;
  }

  static JSONObject map(JSONObject in, String name) throws JSONException {
    JSONObject o = in.optJSONObject(name);
    if (o == null) in.put(name, o = new JSONObject());
    return o;
  }

  /** A copy, safe to read on any thread. */
  synchronized JSONObject copy() {
    try {
      return new JSONObject(data.toString());
    } catch (JSONException e) {
      return new JSONObject();
    }
  }

  synchronized boolean hasAccount(String account) {
    JSONArray a = data.optJSONArray("accounts");
    for (int i = 0; a != null && i < a.length(); i++) if (a.optString(i).equals(account)) return true;
    return false;
  }

  synchronized JSONObject entry(String id) {
    JSONArray a = data.optJSONArray("entries");
    for (int i = 0; a != null && i < a.length(); i++) {
      JSONObject e = a.optJSONObject(i);
      if (e != null && e.optString("id").equals(id)) return e;
    }
    return null;
  }

  /** When this post was saved before, 0 if never; stays after a delete. */
  synchronized long savedAt(String id) {
    Register.Mark m = id.isEmpty() ? null : register.get(id);
    return m == null ? 0 : m.at();
  }

  synchronized long pausedUntil(String site) {
    JSONObject p = data.optJSONObject("pause");
    return p == null ? 0 : p.optLong(site);
  }

  synchronized String setting(String name) {
    JSONObject s = data.optJSONObject("settings");
    return s == null ? "" : s.optString(name);
  }

  // ------------------------------------------------------------ Groq keys

  void addKey(String name, String key) throws Exception {
    String sealed = seal(key);
    String label = name.isBlank() ? "Key " + key.substring(key.length() - 4) : name.trim();
    edit(
        d ->
            list(d, "keys")
                .put(new JSONObject().put("name", label).put("end", key.substring(key.length() - 4)).put("sealed", sealed)));
  }

  synchronized String[] keys() {
    JSONArray a = data.optJSONArray("keys");
    String[] out = new String[a == null ? 0 : a.length()];
    for (int i = 0; i < out.length; i++) {
      try {
        out[i] = open(a.getJSONObject(i).getString("sealed"));
      } catch (Exception e) {
        out[i] = "";
      }
    }
    return out;
  }

  private static SecretKey phoneKey() throws Exception {
    KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
    ks.load(null);
    SecretKey k = (SecretKey) ks.getKey("mfsave", null);
    if (k != null) return k;
    KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
    g.init(
        new KeyGenParameterSpec.Builder(
                "mfsave", KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build());
    return g.generateKey();
  }

  private static String seal(String text) throws Exception {
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.ENCRYPT_MODE, phoneKey());
    byte[] body = c.doFinal(text.getBytes(StandardCharsets.UTF_8));
    byte[] iv = c.getIV();
    byte[] all = Arrays.copyOf(iv, iv.length + body.length);
    System.arraycopy(body, 0, all, iv.length, body.length);
    return Base64.encodeToString(all, Base64.NO_WRAP);
  }

  private static String open(String sealed) throws Exception {
    byte[] all = Base64.decode(sealed, Base64.NO_WRAP);
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.DECRYPT_MODE, phoneKey(), new GCMParameterSpec(128, all, 0, 12));
    return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
  }
}

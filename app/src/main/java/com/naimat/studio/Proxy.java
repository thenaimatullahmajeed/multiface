package com.naimat.studio;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** The proxy of this account: read from what was pasted, sealed on the phone. */
record Proxy(String host, int port, String user, String pass) {
  private static final String KEY = "studio-proxy";

  /** host:port:user:password or host:port; a link that a chat app made of the host is undone. */
  static Proxy read(String s) {
    String t = s.trim().replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1").replaceFirst("^(?i)(https?|socks5h?)://", "").replaceAll("\\s+", "");
    String[] p = t.split(":", 4);
    if (p.length != 2 && p.length != 4) return null;
    if (!p[0].matches("[\\w.-]+") || !p[1].matches("\\d{1,5}")) return null;
    int port = Integer.parseInt(p[1]);
    if (port < 1 || port > 65535) return null;
    return p.length == 2 ? new Proxy(p[0], port, "", "") : new Proxy(p[0], port, p[2], p[3]);
  }

  private String line() {
    return user.isEmpty() ? host + ":" + port : host + ":" + port + ":" + user + ":" + pass;
  }

  static SharedPreferences saved(Context c) {
    return c.getSharedPreferences("studio", Context.MODE_PRIVATE);
  }

  /** Empty until chosen, then "direct" or "proxy". */
  static String choice(Context c) {
    SharedPreferences p = saved(c);
    String net = p.getString("net", "");
    // Signed in before there was a choice: that was the phone's internet.
    return net.isEmpty() && p.contains("channel") ? "direct" : net;
  }

  void save(Context c, String country, String zone) throws Exception {
    Cipher x = Cipher.getInstance("AES/GCM/NoPadding");
    x.init(Cipher.ENCRYPT_MODE, key());
    byte[] iv = x.getIV();
    byte[] body = x.doFinal(line().getBytes(StandardCharsets.UTF_8));
    byte[] all = new byte[iv.length + body.length];
    System.arraycopy(iv, 0, all, 0, iv.length);
    System.arraycopy(body, 0, all, iv.length, body.length);
    saved(c).edit().putString("proxy", Base64.encodeToString(all, Base64.NO_WRAP)).putString("country", country).putString("zone", zone).putString("net", "proxy").commit();
  }

  static Proxy load(Context c) {
    try {
      byte[] all = Base64.decode(saved(c).getString("proxy", ""), Base64.NO_WRAP);
      Cipher x = Cipher.getInstance("AES/GCM/NoPadding");
      x.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, all, 0, 12));
      return read(new String(x.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8));
    } catch (Exception e) {
      return null;
    }
  }

  private static SecretKey key() throws Exception {
    KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
    ks.load(null);
    if (ks.getKey(KEY, null) instanceof SecretKey k) return k;
    KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
    g.init(
        new KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build());
    return g.generateKey();
  }

  /**
   * The clock of the proxy's own town, so that the account's page does not run on the phone's
   * time in another country. Without an answer it is the country's clock, where it has only one.
   */
  static String zone(int bridge, String country) {
    java.util.Set<String> own = android.icu.util.TimeZone.getAvailableIDs(android.icu.util.TimeZone.SystemTimeZoneType.CANONICAL_LOCATION, country, null);
    try {
      HttpURLConnection h =
          (HttpURLConnection) new URL("https://ipinfo.io/timezone").openConnection(new java.net.Proxy(java.net.Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", bridge)));
      h.setConnectTimeout(15_000);
      h.setReadTimeout(15_000);
      try (BufferedReader r = new BufferedReader(new InputStreamReader(h.getInputStream(), StandardCharsets.UTF_8))) {
        String z = String.valueOf(r.readLine()).trim();
        if (z.matches("[A-Za-z_]+/[A-Za-z_/+-]+") && java.util.Arrays.asList(java.util.TimeZone.getAvailableIDs()).contains(z)) return z;
      } finally {
        h.disconnect();
      }
    } catch (IOException e) {
      // The country alone decides.
    }
    return own.isEmpty() ? "" : own.iterator().next();
  }

  static String country(int bridge) throws IOException {
    return look(bridge)[0];
  }

  /** Asks a public page, through the proxy, which country and address the sites see. */
  static String[] look(int bridge) throws IOException {
    String ip = "";
    HttpURLConnection h =
        (HttpURLConnection)
            new URL("https://www.cloudflare.com/cdn-cgi/trace")
                .openConnection(new java.net.Proxy(java.net.Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", bridge)));
    h.setConnectTimeout(20_000);
    h.setReadTimeout(20_000);
    try (BufferedReader r = new BufferedReader(new InputStreamReader(h.getInputStream(), StandardCharsets.UTF_8))) {
      for (String l; (l = r.readLine()) != null; ) {
        if (l.startsWith("ip=")) ip = l.substring(3).trim();
        if (l.startsWith("loc=")) return new String[] {l.substring(4).trim(), ip};
      }
    } finally {
      h.disconnect();
    }
    throw new IOException("No answer");
  }

  static String name(String country) {
    return new Locale("", country).getDisplayCountry(Locale.ENGLISH);
  }
}

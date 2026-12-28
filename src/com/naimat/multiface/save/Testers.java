package com.naimat.multiface.save;

import android.content.Context;
import android.webkit.CookieManager;
import android.webkit.WebView;
import java.lang.reflect.InvocationHandler;
import java.util.ArrayList;
import java.util.List;
import org.chromium.support_lib_boundary.ProfileBoundaryInterface;
import org.chromium.support_lib_boundary.ProfileStoreBoundaryInterface;
import org.chromium.support_lib_boundary.WebViewProviderBoundaryInterface;
import org.chromium.support_lib_boundary.WebViewProviderFactoryBoundaryInterface;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The testing accounts that read the offices' profiles. The first one lives in
 * the app's own WebView; each further one has a closed profile of its own there.
 * The offices are shared out among them, so when one stops only its offices wait.
 */
final class Testers {
  private static WebViewProviderFactoryBoundaryInterface parts;
  private final Store store;

  Testers(Store store) {
    this.store = store;
  }

  private static <T> T as(Class<T> c, InvocationHandler h) {
    return c.cast(java.lang.reflect.Proxy.newProxyInstance(Testers.class.getClassLoader(), new Class<?>[] {c}, h));
  }

  /** More than one account needs a WebView with closed profiles, from 2023 on. */
  static boolean many() {
    try {
      if (parts == null) {
        InvocationHandler h = (InvocationHandler) Class.forName("org.chromium.support_lib_glue.SupportLibReflectionUtil", false, WebView.getWebViewClassLoader()).getDeclaredMethod("createWebViewProviderFactory").invoke(null);
        parts = as(WebViewProviderFactoryBoundaryInterface.class, h);
      }
      for (String f : parts.getSupportedFeatures()) if (f.startsWith("MULTI_PROFILE")) return true;
    } catch (ReflectiveOperationException | RuntimeException e) {
      android.util.Log.w("MultiFaceSave", "profiles", e);
    }
    return false;
  }

  /** Before its first page this page is put into the profile of that account; "" is the app's own. */
  static void dress(WebView w, String id) {
    if (!id.isEmpty() && many()) as(WebViewProviderBoundaryInterface.class, parts.createWebView(w)).setProfile(id);
  }

  static CookieManager cookies(String id) {
    if (id.isEmpty() || !many()) return CookieManager.getInstance();
    ProfileStoreBoundaryInterface all = as(ProfileStoreBoundaryInterface.class, parts.getProfileStore());
    return as(ProfileBoundaryInterface.class, all.getOrCreateProfile(id)).getCookieManager();
  }

  private JSONArray list() {
    JSONArray a = store.live().optJSONArray("testers");
    return a == null ? new JSONArray() : a;
  }

  /** The accounts of one site: the app's own first, then the added ones. */
  List<String> of(String site) {
    List<String> out = new ArrayList<>();
    out.add("");
    for (int i = 0; i < list().length(); i++) if (list().optJSONObject(i).optString("site").equals(site)) out.add(list().optJSONObject(i).optString("id"));
    return out;
  }

  static String key(String site, String id) {
    return id.isEmpty() ? site : site + "/" + id;
  }

  boolean stopped(String site, String id) {
    JSONObject s = store.live().optJSONObject("stopped");
    return s != null && s.has(key(site, id));
  }

  /**
   * The account that reads this profile. It stays the same one, so that no two
   * accounts read the same office; a new account takes over its share.
   */
  String reader(String source) {
    String site = Feed.site(source);
    List<String> all = of(site);
    if (all.size() == 1) return "";
    List<String> signed = new ArrayList<>();
    for (String id : all) if (Engine.signedIn(site, id) || stopped(site, id)) signed.add(id);
    if (signed.isEmpty()) return "";
    // Counted among the offices in their order, so that the shares are even.
    int n = 0;
    try {
      JSONArray offices = Store.list(store.live(), "offices");
      for (int i = 0; i < offices.length(); i++) {
        JSONArray s = offices.getJSONObject(i).optJSONArray("sources");
        for (int k = 0; s != null && k < s.length(); k++) {
          if (s.optString(k).equals(source)) return signed.get(n % signed.size());
          if (Feed.site(s.optString(k)).equals(site)) n++;
        }
      }
    } catch (JSONException e) {
      // No offices yet.
    }
    return signed.get(0);
  }

  /** For a post that no office asked for: the first account that is signed in. */
  String any(String site) {
    for (String id : of(site)) if (Engine.signedIn(site, id) && !stopped(site, id)) return id;
    return "";
  }

  String add(String site) {
    String id = "t" + Long.toString(System.currentTimeMillis(), 36);
    store.edit(d -> Store.list(d, "testers").put(new JSONObject().put("id", id).put("site", site)));
    return id;
  }

  void drop(String site, String id) {
    store.edit(d -> {
      JSONArray a = Store.list(d, "testers");
      for (int i = a.length() - 1; i >= 0; i--) if (a.getJSONObject(i).optString("id").equals(id)) a.remove(i);
      Store.map(d, "stopped").remove(key(site, id));
    });
    if (!id.isEmpty()) {
      cookies(id).removeAllCookies(null);
      cookies(id).flush();
    }
  }

  // ------------------------------------------------------------- the backup

  /** The sign-ins of the testing accounts, for the locked file alone. */
  JSONArray all() throws JSONException {
    JSONArray out = new JSONArray();
    for (String site : new String[] {Links.IG, Links.TT}) {
      for (String id : of(site)) if (Engine.signedIn(site, id)) out.put(new JSONObject().put("site", site).put("id", id).put("cookies", cookies(id).getCookie(Net.base(site))));
    }
    return out;
  }

  void put(JSONArray all) {
    for (int i = 0; i < all.length(); i++) {
      JSONObject t = all.optJSONObject(i);
      String site = t == null ? "" : t.optString("site");
      String id = t == null ? "" : t.optString("id");
      if (!site.matches("instagram|tiktok") || !id.matches("\\w{0,20}") || !id.isEmpty() && !many() || Engine.signedIn(site, id)) continue;
      if (!id.isEmpty() && !of(site).contains(id)) store.edit(d -> Store.list(d, "testers").put(new JSONObject().put("id", id).put("site", site)));
      String host = site.equals(Links.IG) ? ".instagram.com" : ".tiktok.com";
      CookieManager m = cookies(id);
      for (String c : t.optString("cookies").split(";")) if (c.contains("=")) m.setCookie(Net.base(site), c.trim() + "; Domain=" + host + "; Path=/; Secure; Max-Age=31536000");
      m.flush();
    }
  }
}

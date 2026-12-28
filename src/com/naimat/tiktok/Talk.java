package com.naimat.tiktok;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

/** Answers MultiFace, and nobody else, without being opened: is this account signed in, and through which country? */
public final class Talk extends ContentProvider {
  @Override
  public boolean onCreate() {
    return true;
  }

  @Override
  public Bundle call(String method, String arg, Bundle in) {
    PackageManager pm = getContext().getPackageManager();
    if (pm.checkSignatures(Binder.getCallingUid(), android.os.Process.myUid()) != PackageManager.SIGNATURE_MATCH) throw new SecurityException("Not for this app");
    if (!"status".equals(method)) return null;
    SharedPreferences p = Proxy.saved(getContext());
    // The office is named in MultiFace once, and stands on this app's own screen too.
    String name = in == null ? "" : String.valueOf(in.getString("name", "")).trim();
    if (!name.isEmpty() && !name.equals(p.getString("name", ""))) p.edit().putString("name", name).apply();
    Bundle b = new Bundle();
    b.putInt("signed", p.getInt("signed", -1));
    b.putString("country", p.getString("net", "").equals("proxy") ? Proxy.name(p.getString("country", "")) : "");
    b.putString("who", "");
    b.putString("version", version());
    return b;
  }

  private String version() {
    try {
      return getContext().getPackageManager().getPackageInfo(getContext().getPackageName(), 0).versionName;
    } catch (PackageManager.NameNotFoundException e) {
      return "";
    }
  }

  @Override
  public Cursor query(Uri u, String[] a, String b, String[] c, String d) {
    return null;
  }

  @Override
  public String getType(Uri u) {
    return null;
  }

  @Override
  public Uri insert(Uri u, ContentValues v) {
    return null;
  }

  @Override
  public int delete(Uri u, String a, String[] b) {
    return 0;
  }

  @Override
  public int update(Uri u, ContentValues v, String a, String[] b) {
    return 0;
  }
}

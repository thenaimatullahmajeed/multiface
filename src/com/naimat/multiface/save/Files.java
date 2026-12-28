package com.naimat.multiface.save;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;

/**
 * The videos of the offices, inside the app, where neither the Gallery nor a file
 * list shows them. Facebook or a Studio may read one only while it is handed to them.
 */
public final class Files extends ContentProvider {
  static final String HOST = "com.naimat.multiface.save.files";

  static File dir(Context c) {
    File d = new File(c.getFilesDir(), "videos");
    d.mkdirs();
    return d;
  }

  static Uri uri(File f) {
    return new Uri.Builder().scheme("content").authority(HOST).appendPath(f.getName()).build();
  }

  static boolean ours(String uri) {
    return uri.startsWith("content://" + HOST + "/");
  }

  static File file(Context c, Uri u) {
    String name = String.valueOf(u.getLastPathSegment());
    return new File(dir(c), name.matches("[\\w-]+\\.[a-z0-9]{2,5}") ? name : "none");
  }

  @Override
  public boolean onCreate() {
    return true;
  }

  @Override
  public String getType(Uri u) {
    String n = String.valueOf(u.getLastPathSegment());
    return n.endsWith(".mp4") ? "video/mp4" : n.endsWith(".png") ? "image/png" : n.endsWith(".webp") ? "image/webp" : "image/jpeg";
  }

  @Override
  public ParcelFileDescriptor openFile(Uri u, String mode) throws FileNotFoundException {
    if (!mode.equals("r")) throw new FileNotFoundException("Only to read");
    return ParcelFileDescriptor.open(file(getContext(), u), ParcelFileDescriptor.MODE_READ_ONLY);
  }

  @Override
  public Cursor query(Uri u, String[] want, String where, String[] args, String order) {
    String[] columns = want == null ? new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : want;
    File f = file(getContext(), u);
    MatrixCursor c = new MatrixCursor(columns, 1);
    if (!f.exists()) return c;
    Object[] row = new Object[columns.length];
    for (int i = 0; i < row.length; i++) {
      row[i] = switch (columns[i]) {
        case OpenableColumns.DISPLAY_NAME -> f.getName();
        case OpenableColumns.SIZE -> f.length();
        case "mime_type" -> getType(u);
        default -> null;
      };
    }
    c.addRow(row);
    return c;
  }

  @Override
  public Uri insert(Uri u, ContentValues v) {
    return null;
  }

  @Override
  public int delete(Uri u, String where, String[] args) {
    return 0;
  }

  @Override
  public int update(Uri u, ContentValues v, String where, String[] args) {
    return 0;
  }
}

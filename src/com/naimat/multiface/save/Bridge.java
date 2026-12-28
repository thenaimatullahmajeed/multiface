package com.naimat.multiface.save;

import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProtocolException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The only way out for an account with a proxy. The page may talk to this door
 * and nothing else; the door leads to the proxy and nowhere else. When the
 * proxy is gone the door stays shut: there is no way back to the phone's own
 * internet.
 */
final class Bridge {
  private final Proxy proxy;
  private final ServerSocket door;
  private final ExecutorService pool = Executors.newCachedThreadPool();
  private volatile boolean socks;
  /** Connections that went through the proxy. */
  final AtomicInteger through = new AtomicInteger();
  /** Failures in a row. */
  final AtomicInteger failed = new AtomicInteger();

  Bridge(Proxy proxy) throws IOException {
    this.proxy = proxy;
    door = new ServerSocket(0, 64, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
    pool.execute(
        () -> {
          while (!door.isClosed()) {
            try {
              Socket s = door.accept();
              pool.execute(() -> serve(s));
            } catch (IOException e) {
              return;
            }
          }
        });
  }

  int port() {
    return door.getLocalPort();
  }

  void close() {
    try {
      door.close();
    } catch (IOException e) {
      // Already shut.
    }
    pool.shutdownNow();
  }

  private void serve(Socket page) {
    try (page) {
      page.setSoTimeout(30_000);
      String[] first = head(page.getInputStream()).split("\r\n", 2)[0].split(" ");
      if (first.length < 2 || !first[0].equals("CONNECT")) {
        answer(page, "405 Only secure pages");
        return;
      }
      int colon = first[1].lastIndexOf(':');
      String host = first[1].substring(0, colon).replaceAll("[\\[\\]]", "");
      int port = Integer.parseInt(first[1].substring(colon + 1));
      Socket out;
      try {
        out = dial(host, port);
      } catch (IOException e) {
        failed.incrementAndGet();
        answer(page, "502 Proxy is down");
        return;
      }
      try (out) {
        through.incrementAndGet();
        failed.set(0);
        answer(page, "200 OK");
        page.setSoTimeout(0);
        out.setSoTimeout(0);
        pool.execute(() -> pipe(page, out));
        pipe(out, page);
      }
    } catch (IOException | RuntimeException e) {
      // This one connection ends; nothing goes another way.
    }
  }

  private static void answer(Socket page, String what) throws IOException {
    page.getOutputStream().write(("HTTP/1.1 " + what + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
  }

  private static void pipe(Socket from, Socket to) {
    try {
      InputStream in = from.getInputStream();
      OutputStream out = to.getOutputStream();
      byte[] b = new byte[64 * 1024];
      for (int n; (n = in.read(b)) >= 0; ) out.write(b, 0, n);
    } catch (IOException e) {
      // The other side is gone.
    } finally {
      try {
        from.close();
        to.close();
      } catch (IOException e) {
        // Closed already.
      }
    }
  }

  private static String head(InputStream in) throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    for (int end = 0, c; end < 4; ) {
      if ((c = in.read()) < 0 || b.size() > 16_384) throw new IOException("No request");
      b.write(c);
      end = c == (end % 2 == 0 ? '\r' : '\n') ? end + 1 : c == '\r' ? 1 : 0;
    }
    return b.toString(StandardCharsets.ISO_8859_1.name());
  }

  /** Most proxies speak HTTP, some only SOCKS5; the one that worked stays. */
  private Socket dial(String host, int port) throws IOException {
    boolean first = socks;
    try {
      return dial(host, port, first);
    } catch (IOException e) {
      // It speaks HTTP and refused the password: SOCKS would only take longer.
      if (through.get() > 0 || e instanceof ProtocolException) throw e;
      Socket s = dial(host, port, !first);
      socks = !first;
      return s;
    }
  }

  private Socket dial(String host, int port, boolean socks5) throws IOException {
    Socket s = new Socket();
    try {
      s.setTcpNoDelay(true);
      s.connect(new InetSocketAddress(proxy.host(), proxy.port()), 15_000);
      s.setSoTimeout(20_000);
      if (socks5) socks(s, host, port);
      else http(s, host, port);
      return s;
    } catch (IOException | RuntimeException e) {
      s.close();
      throw e instanceof IOException i ? i : new IOException(e);
    }
  }

  private void http(Socket s, String host, int port) throws IOException {
    String to = (host.contains(":") ? "[" + host + "]" : host) + ":" + port;
    String auth =
        proxy.user().isEmpty()
            ? ""
            : "Proxy-Authorization: Basic "
                + Base64.encodeToString((proxy.user() + ":" + proxy.pass()).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP)
                + "\r\n";
    s.getOutputStream().write(("CONNECT " + to + " HTTP/1.1\r\nHost: " + to + "\r\n" + auth + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
    String[] a = head(s.getInputStream()).split(" ", 3);
    if (a.length < 2 || !a[0].startsWith("HTTP/") || !a[1].equals("200")) {
      if (a.length > 1 && a[1].equals("407")) throw new ProtocolException("Wrong password");
      throw new IOException("Proxy said no");
    }
  }

  private void socks(Socket s, String host, int port) throws IOException {
    OutputStream out = s.getOutputStream();
    InputStream in = s.getInputStream();
    boolean auth = !proxy.user().isEmpty();
    out.write(new byte[] {5, 1, (byte) (auth ? 2 : 0)});
    byte[] a = take(in, 2);
    if (a[0] != 5 || a[1] != (auth ? 2 : 0)) throw new IOException("Not SOCKS");
    if (auth) {
      byte[] u = proxy.user().getBytes(StandardCharsets.UTF_8);
      byte[] p = proxy.pass().getBytes(StandardCharsets.UTF_8);
      ByteArrayOutputStream b = new ByteArrayOutputStream();
      b.write(1);
      b.write(u.length);
      b.write(u, 0, u.length);
      b.write(p.length);
      b.write(p, 0, p.length);
      out.write(b.toByteArray());
      if (take(in, 2)[1] != 0) throw new IOException("Wrong password");
    }
    byte[] h = host.getBytes(StandardCharsets.US_ASCII);
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    b.write(new byte[] {5, 1, 0, 3, (byte) h.length}, 0, 5);
    b.write(h, 0, h.length);
    b.write(port >> 8);
    b.write(port);
    out.write(b.toByteArray());
    byte[] r = take(in, 4);
    if (r[1] != 0) throw new IOException("Proxy said no");
    take(in, (r[3] == 1 ? 4 : r[3] == 4 ? 16 : take(in, 1)[0] & 255) + 2);
  }

  private static byte[] take(InputStream in, int n) throws IOException {
    byte[] b = new byte[n];
    for (int at = 0; at < n; ) {
      int got = in.read(b, at, n - at);
      if (got < 0) throw new IOException("Cut short");
      at += got;
    }
    return b;
  }
}

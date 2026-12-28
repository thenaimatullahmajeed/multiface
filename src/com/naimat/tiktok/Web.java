package com.naimat.tiktok;

import android.webkit.WebView;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.concurrent.Executor;
import org.chromium.support_lib_boundary.ProxyControllerBoundaryInterface;
import org.chromium.support_lib_boundary.WebViewProviderBoundaryInterface;
import org.chromium.support_lib_boundary.WebViewProviderFactoryBoundaryInterface;

/** The parts of the phone's WebView that plain Android has no call for: its own proxy, and a script before every page. */
final class Web {
  /** A call between two browsers goes around every proxy and shows the phone's address, so there is none. */
  private static final String NO_CALLS =
      "for (const k of ['RTCPeerConnection','webkitRTCPeerConnection','RTCDataChannel','RTCSessionDescription','RTCIceCandidate']) try { delete window[k]; } catch (e) {}";

  private static WebViewProviderFactoryBoundaryInterface parts;

  private Web() {}

  /** False on a WebView that cannot be kept inside a proxy; such a phone needs an update first. */
  static boolean ready() {
    try {
      if (parts == null) {
        InvocationHandler h = (InvocationHandler) Class.forName("org.chromium.support_lib_glue.SupportLibReflectionUtil", false, WebView.getWebViewClassLoader()).getDeclaredMethod("createWebViewProviderFactory").invoke(null);
        parts = as(WebViewProviderFactoryBoundaryInterface.class, h);
      }
      boolean way = false;
      boolean script = false;
      for (String f : parts.getSupportedFeatures()) {
        way |= f.startsWith("PROXY_OVERRIDE");
        script |= f.startsWith("DOCUMENT_START_SCRIPT");
      }
      return way && script;
    } catch (ReflectiveOperationException | RuntimeException e) {
      android.util.Log.w("Studio", "WebView", e);
      return false;
    }
  }

  private static <T> T as(Class<T> c, InvocationHandler h) {
    return c.cast(Proxy.newProxyInstance(Web.class.getClassLoader(), new Class<?>[] {c}, h));
  }

  /** From now on every page of this app goes to that door on the phone and nowhere else; without it there is no internet. */
  static void only(int port, Runnable done, Executor on) {
    as(ProxyControllerBoundaryInterface.class, parts.getProxyController()).setProxyOverride(new String[][] {{"*", "http://127.0.0.1:" + port}}, new String[] {"<-loopback>"}, done, on);
  }

  static void quiet(WebView w) {
    as(WebViewProviderBoundaryInterface.class, parts.createWebView(w)).addDocumentStartJavaScript(NO_CALLS, new String[] {"*"});
  }
}

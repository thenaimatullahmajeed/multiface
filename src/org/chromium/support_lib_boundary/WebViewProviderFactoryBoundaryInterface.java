package org.chromium.support_lib_boundary;

import android.webkit.WebView;
import java.lang.reflect.InvocationHandler;

/** The names under which Android's WebView offers its newer parts; androidx.webkit uses the same. */
public interface WebViewProviderFactoryBoundaryInterface {
  InvocationHandler createWebView(WebView w);

  InvocationHandler getProxyController();

  String[] getSupportedFeatures();
}

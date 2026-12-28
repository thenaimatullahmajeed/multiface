package org.chromium.support_lib_boundary;

import java.util.concurrent.Executor;

public interface ProxyControllerBoundaryInterface {
  void setProxyOverride(String[][] rules, String[] around, Runnable done, Executor on);
}

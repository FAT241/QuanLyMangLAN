package com.lanmanager.client;

import com.lanmanager.common.config.ApplicationConfig;
import java.nio.file.Path;

public final class ClientAgentApplication {
  public static void main(String[] args) throws Exception {
    // Bấm Run trong IDE luôn mở giao diện; chế độ nền phải được yêu cầu rõ ràng.
    if (args.length == 0 || !args[0].equals("--headless")) {
      com.lanmanager.client.app.ClientApplication.main(args);
      return;
    }
    ClientAgent agent =
        new ClientAgent(
            new ApplicationConfig(
                args.length > 1 ? Path.of(args[1]) : ApplicationConfig.prepareClientConfig()));
    Runtime.getRuntime().addShutdownHook(new Thread(agent::close, "client-shutdown"));
    new java.util.concurrent.CountDownLatch(1).await();
  }
}

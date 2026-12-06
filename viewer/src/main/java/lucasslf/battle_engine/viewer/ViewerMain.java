package lucasslf.battle_engine.viewer;

import java.awt.Desktop;
import java.net.URI;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Launcher for the local battle viewer.
 *
 * <pre>
 * java -jar battle-viewer-1.1.0.jar [--port N] [--no-open]
 * java -jar battle-viewer-1.1.0.jar runner &lt;robot.jar&gt; &lt;robot.jar&gt; [...]
 * java -jar battle-viewer-1.1.0.jar replay &lt;recording.jsonl[.gz]&gt;
 * </pre>
 *
 * <p>Binds 127.0.0.1 on a free port, prints a tokened URL, and
 * opens it in the default browser. The {@code runner} subcommand is
 * the headless CLI (see {@link LocalRunner}); it is also how the
 * viewer spawns live battles in a child JVM.
 */
public final class ViewerMain {

    private ViewerMain() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("runner")) {
            LocalRunner.main(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        int port = 0;
        boolean open = true;
        String replay = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> {
                    if (++i >= args.length) {
                        usage("--port needs a value");
                    }
                    port = Integer.parseInt(args[i]);
                }
                case "--no-open" -> open = false;
                case "replay" -> {
                    if (++i >= args.length) {
                        usage("replay needs a recording path");
                    }
                    replay = Path.of(args[i]).toAbsolutePath().toString();
                }
                case "--help", "-h" -> usage(null);
                default -> usage("unknown argument: " + args[i]);
            }
        }

        ViewerServer server = new ViewerServer(port, new ConfigStore());
        server.start();
        String url = server.url()
                + (replay != null
                        ? "&replay=" + java.net.URLEncoder.encode(
                                replay, java.nio.charset.StandardCharsets.UTF_8)
                        : "");
        System.out.println("battle-viewer " + ViewerServer.VERSION
                + " listening on 127.0.0.1:" + server.port());
        System.out.println("open: " + url);
        System.out.println("Ctrl-C to stop.");
        if (open) {
            openBrowser(url);
        }
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
        // Park the main thread; the server runs on daemon threads.
        Object lock = new Object();
        synchronized (lock) {
            lock.wait();
        }
    }

    private static void openBrowser(String url) {
        try {
            if (Desktop.isDesktopSupported()
                    && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
                return;
            }
        } catch (Exception ignored) {
            // Headless or no desktop: the printed URL is the fallback.
        }
        String os = System.getProperty("os.name", "").toLowerCase();
        String[] command = os.contains("win")
                ? new String[]{"rundll32", "url.dll,FileProtocolHandler", url}
                : os.contains("mac")
                        ? new String[]{"open", url}
                        : new String[]{"xdg-open", url};
        try {
            new ProcessBuilder(command).start();
        } catch (Exception e) {
            System.out.println("(could not open a browser automatically: "
                    + e.getMessage() + ")");
        }
    }

    private static void usage(String error) {
        if (error != null) {
            System.err.println("error: " + error);
        }
        System.err.println("usage: battle-viewer [--port N] [--no-open]");
        System.err.println("       battle-viewer replay <recording.jsonl[.gz]>");
        System.err.println("       battle-viewer " + LocalRunner.usage());
        System.exit(error == null ? 0 : 1);
    }
}

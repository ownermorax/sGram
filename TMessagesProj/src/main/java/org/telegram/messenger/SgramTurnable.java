package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Обход белых списков: ядро Turnable отдельным процессом. WireGuard ходит в него на 127.0.0.1,
 * дальше трафик идёт через TURN-серверы VK Teams. Сокеты ядра выводятся из нашего же VPN через protect().
 */
public class SgramTurnable {

    public static final String PREF_ENABLED = "turnable_enabled";
    public static final String PREF_LINK = "turnable_link";

    private static final Pattern PEERS = Pattern.compile("active peers changed.*\\bto=(\\d+)");

    private static volatile SgramTurnable instance;

    public static SgramTurnable getInstance() {
        SgramTurnable local = instance;
        if (local == null) {
            synchronized (SgramTurnable.class) {
                local = instance;
                if (local == null) instance = local = new SgramTurnable();
            }
        }
        return local;
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("sgram_prefs", Context.MODE_PRIVATE);
    }

    private static File binary() {
        return new File(ApplicationLoader.applicationContext.getApplicationInfo().nativeLibraryDir, "libturnable.so");
    }

    public static boolean isAvailable() {
        return binary().exists();
    }

    public static boolean hasLink() {
        return !prefs().getString(PREF_LINK, "").isEmpty();
    }

    public static boolean isEnabled() {
        return prefs().getBoolean(PREF_ENABLED, false) && hasLink() && isAvailable();
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean running;
    private volatile int generation;
    private volatile int peers;
    private int port;
    private Process process;
    private LocalServerSocket protectServer;
    private String protectName;
    private ConnectivityManager.NetworkCallback networkCallback;
    private Network currentNetwork;

    /** Запускает ядро и возвращает локальный порт для WireGuard */
    public synchronized int start() throws IOException {
        stop();
        try (DatagramSocket s = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"))) {
            port = s.getLocalPort();
        }
        File dir = dir();
        write(new File(dir, "client.txt"), prefs().getString(PREF_LINK, "").trim());
        startProtectServer();
        running = true;
        final int gen = ++generation;
        watchNetwork();
        new Thread(() -> runLoop(gen), "sgram-turnable").start();
        return port;
    }

    public synchronized void stop() {
        running = false;
        generation++;
        setPeers(0);
        if (process != null) {
            process.destroy();
            process = null;
        }
        if (networkCallback != null) {
            try {
                connectivity().unregisterNetworkCallback(networkCallback);
            } catch (Exception ignore) {
            }
            networkCallback = null;
        }
        currentNetwork = null;
        if (protectServer != null) {
            // close() не будит accept(): стучимся сами, чтобы поток вышел
            final LocalServerSocket server = protectServer;
            final String name = protectName;
            protectServer = null;
            try (LocalSocket poke = new LocalSocket()) {
                poke.connect(new android.net.LocalSocketAddress(name));
            } catch (Exception ignore) {
            }
            try {
                server.close();
            } catch (Exception ignore) {
            }
        }
        new File(dir(), "client.txt").delete();
    }

    public boolean isRunning() {
        return running;
    }

    public String status() {
        if (!hasLink()) return "Add";
        if (!running) return "Off";
        int p = peers;
        return p > 0 ? "Connected (" + p + ")" : "Connecting…";
    }

    private File dir() {
        File dir = new File(ApplicationLoader.applicationContext.getFilesDir(), "turnable");
        dir.mkdirs();
        return dir;
    }

    private void runLoop(int gen) {
        long delay = 2000;
        while (running && gen == generation) {
            long started = System.currentTimeMillis();
            Process p = null;
            try {
                File dir = dir();
                ProcessBuilder pb = new ProcessBuilder(binary().getAbsolutePath(), "client", "-i",
                        "--force-platform", "-r", "-1", "-l", "127.0.0.1:" + port, new File(dir, "client.txt").getAbsolutePath());
                pb.directory(dir);
                pb.redirectErrorStream(true);
                Map<String, String> env = pb.environment();
                env.put("HOME", dir.getAbsolutePath());
                env.put("XDG_CONFIG_HOME", dir.getAbsolutePath());
                env.put("TMPDIR", ApplicationLoader.applicationContext.getCacheDir().getAbsolutePath());
                env.put("SSL_CERT_DIR", "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts");
                env.put("TURNABLE_DNS_FILE", new File(dir, "dns").getAbsolutePath());
                synchronized (this) {
                    if (!running || gen != generation) return;
                    env.put("TURNABLE_PROTECT", protectName);
                    p = process = pb.start();
                }
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        if (gen == generation) onLine(line);
                    }
                }
                p.waitFor();
            } catch (Exception e) {
                FileLog.e("sGram Turnable: " + redact(String.valueOf(e)));
            } finally {
                if (p != null) p.destroy();
            }
            if (!running || gen != generation) return;
            setPeers(0);
            if (System.currentTimeMillis() - started > 60000) delay = 2000;
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                return;
            }
            delay = Math.min(delay * 2, 30000);
        }
    }

    private void onLine(String raw) {
        String line = raw.replaceAll("\u001B\\[[0-9;]*m", "");
        if (line.contains("first peer connected")) {
            setPeers(Math.max(peers, 1));
        } else {
            Matcher m = PEERS.matcher(line);
            if (m.find()) setPeers(Integer.parseInt(m.group(1)));
        }
        FileLog.d("sGram Turnable: " + redact(line));
    }

    // Ссылка и UUID работают как пароль — в логи и отчёты им нельзя
    private static String redact(String s) {
        return s.replaceAll("turnable://\\S+", "turnable://***")
                .replaceAll("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f-]{22}", "***")
                .replaceAll("\\b\\d{1,3}(\\.\\d{1,3}){3}\\b", "*.*.*.*");
    }

    private void setPeers(int value) {
        if (peers == value) return;
        peers = value;
        main.post(() -> NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.sgramXrayStateChanged));
    }

    private void startProtectServer() throws IOException {
        final String name = protectName = "sgram_protect_" + UUID.randomUUID();
        final LocalServerSocket server = protectServer = new LocalServerSocket(name);
        new Thread(() -> {
            final VpnService vpn = new VpnService();
            while (protectServer == server) {
                try (LocalSocket client = server.accept()) {
                    if (protectServer != server) return;
                    if (client.getPeerCredentials().getUid() != android.os.Process.myUid()) continue;
                    client.setSoTimeout(2000);
                    boolean ok = false;
                    if (client.getInputStream().read() >= 0) {
                        FileDescriptor[] fds = client.getAncillaryFileDescriptors();
                        if (fds != null) {
                            for (FileDescriptor fd : fds) {
                                try (ParcelFileDescriptor dup = ParcelFileDescriptor.dup(fd)) {
                                    ok = vpn.protect(dup.getFd());
                                } finally {
                                    try {
                                        android.system.Os.close(fd);
                                    } catch (Exception ignore) {
                                    }
                                }
                            }
                        }
                    }
                    client.getOutputStream().write(ok ? 1 : 0);
                } catch (Exception e) {
                    if (protectServer != server) return;
                    FileLog.e("sGram Turnable: protect failed", e);
                }
            }
        }, "sgram-protect").start();
    }

    private static ConnectivityManager connectivity() {
        return (ConnectivityManager) ApplicationLoader.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    // DNS берём у настоящей сети (не у VPN); при смене Wi-Fi/мобильной ядро перезапускаем
    private void watchNetwork() {
        ConnectivityManager cm = connectivity();
        new File(dir(), "dns").delete();
        try {
            // Сразу, не дожидаясь колбэка
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities c = cm.getNetworkCapabilities(n);
                if (c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) {
                    writeDns(cm.getLinkProperties(n));
                    if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) break;
                }
            }
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onLinkPropertiesChanged(Network network, LinkProperties lp) {
                    synchronized (SgramTurnable.this) {
                        if (networkCallback != this) return;
                        writeDns(lp);
                        boolean changed = currentNetwork != null && !currentNetwork.equals(network);
                        currentNetwork = network;
                        if (changed && process != null) process.destroy();
                    }
                }
            };
            NetworkRequest request = new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build();
            if (Build.VERSION.SDK_INT >= 31) cm.registerBestMatchingNetworkCallback(request, networkCallback, main);
            else cm.registerNetworkCallback(request, networkCallback);
        } catch (Exception e) {
            FileLog.e(e);
        }
    }

    private void writeDns(LinkProperties lp) {
        if (lp == null || lp.getDnsServers().isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (InetAddress a : lp.getDnsServers()) sb.append(a.getHostAddress()).append('\n');
        try {
            write(new File(dir(), "dns"), sb.toString());
        } catch (IOException e) {
            FileLog.e(e);
        }
    }

    private static void write(File f, String text) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes("UTF-8"));
        }
    }
}

package com.filedrop.app.core;

import java.io.Closeable;
import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** UDP broadcast discovery on the local network. Carries no secrets and grants no trust. */
public final class Discovery {
    private Discovery() {}
    public static final int PORT = 48555;
    static final String ASK = "FILEDROP?1", REPLY = "FILEDROP!1\t";

    public static final class Peer {
        public final String host, name;
        public final int port;
        Peer(String host, int port, String name) { this.host = host; this.port = port; this.name = name; }
    }

    public static final class Responder implements Closeable {
        private final DatagramSocket sock;
        public Responder(int udpPort, int tcpPort, String name) throws IOException {
            sock = new DatagramSocket(null);
            sock.setReuseAddress(true);
            sock.bind(new InetSocketAddress(udpPort));
            byte[] reply = (REPLY + tcpPort + "\t" + name.replaceAll("\\p{Cntrl}", " "))
                    .getBytes(StandardCharsets.UTF_8);
            Thread t = new Thread(() -> {
                byte[] b = new byte[128];
                while (!sock.isClosed()) {
                    try {
                        DatagramPacket p = new DatagramPacket(b, b.length);
                        sock.receive(p);
                        if (ASK.equals(new String(b, 0, p.getLength(), StandardCharsets.UTF_8)))
                            sock.send(new DatagramPacket(reply, reply.length, p.getSocketAddress()));
                    } catch (IOException e) { if (sock.isClosed()) return; }
                }
            }, "filedrop-discovery");
            t.setDaemon(true);
            t.start();
        }
        @Override public void close() { sock.close(); }
    }

    /** Blocking scan for about timeoutMs. */
    public static List<Peer> scan(int udpPort, int timeoutMs, List<InetAddress> extraTargets) throws IOException {
        Map<String, Peer> found = new LinkedHashMap<>();
        try (DatagramSocket s = new DatagramSocket()) {
            s.setBroadcast(true);
            s.setSoTimeout(250);
            Set<InetAddress> targets = new LinkedHashSet<>(extraTargets);
            targets.add(InetAddress.getByName("255.255.255.255"));
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces()))
                if (ni.isUp() && !ni.isLoopback())
                    for (InterfaceAddress a : ni.getInterfaceAddresses())
                        if (a.getBroadcast() != null) targets.add(a.getBroadcast());
            byte[] ask = ASK.getBytes(StandardCharsets.UTF_8);
            long end = System.currentTimeMillis() + timeoutMs, nextAsk = 0;
            byte[] b = new byte[512];
            while (System.currentTimeMillis() < end) {
                if (System.currentTimeMillis() >= nextAsk) {
                    for (InetAddress t : targets)
                        try { s.send(new DatagramPacket(ask, ask.length, t, udpPort)); } catch (IOException ignored) {}
                    nextAsk = System.currentTimeMillis() + 800;
                }
                try {
                    DatagramPacket p = new DatagramPacket(b, b.length);
                    s.receive(p);
                    String m = new String(b, 0, p.getLength(), StandardCharsets.UTF_8);
                    if (!m.startsWith(REPLY)) continue;
                    String[] f = m.substring(REPLY.length()).split("\t", 2);
                    if (f.length != 2) continue;
                    int port = Integer.parseInt(f[0]);
                    if (port < 1 || port > 65535) continue;
                    String host = p.getAddress().getHostAddress();
                    found.put(host + ":" + port, new Peer(host, port, f[1].length() > 60 ? f[1].substring(0, 60) : f[1]));
                } catch (SocketTimeoutException | NumberFormatException ignored) {}
            }
        }
        return new ArrayList<>(found.values());
    }
}

package pl.edu.bidroom.common;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/** Lightweight UDP broadcast discovery for local Wi-Fi / LAN / hotspot sessions. */
public final class LanDiscovery {
    public static final int DISCOVERY_PORT = 5002;
    public static final String REQUEST = "BIDROOM_DISCOVER_V2";
    public static final String RESPONSE_PREFIX = "BIDROOM_SERVER_V2:";

    public record Endpoint(String host, int port) { }

    private LanDiscovery() { }

    public static boolean isPrivateOrLocalAddress(InetAddress address) {
        return address.isLoopbackAddress()
            || address.isSiteLocalAddress()
            || address.isLinkLocalAddress()
            || address.isAnyLocalAddress();
    }

    public static boolean isPrivateOrLocalClientTarget(InetAddress address) {
        return address.isLoopbackAddress()
            || address.isSiteLocalAddress()
            || address.isLinkLocalAddress();
    }

    public static Optional<Endpoint> parseResponse(String payload, InetAddress sender) {
        if (payload == null || !payload.startsWith(RESPONSE_PREFIX) || sender == null) return Optional.empty();
        if (!isPrivateOrLocalClientTarget(sender)) return Optional.empty();
        try {
            int port = Integer.parseInt(payload.substring(RESPONSE_PREFIX.length()).strip());
            if (port < 1 || port > 65535) return Optional.empty();
            return Optional.of(new Endpoint(sender.getHostAddress(), port));
        } catch (NumberFormatException ignored) {
            return Optional.empty();
        }
    }

    public static Optional<Endpoint> discover(int timeoutMs) {
        return discover(DISCOVERY_PORT, timeoutMs);
    }

    public static Optional<Endpoint> discover(int discoveryPort, int timeoutMs) {
        byte[] probe = REQUEST.getBytes(StandardCharsets.UTF_8);
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            socket.setSoTimeout(Math.max(200, timeoutMs));
            Set<InetAddress> targets = broadcastTargets();
            for (InetAddress target : targets) {
                try {
                    socket.send(new DatagramPacket(probe, probe.length, target, discoveryPort));
                } catch (IOException ignored) { }
            }
            long deadline = System.nanoTime() + Math.max(200L, timeoutMs) * 1_000_000L;
            byte[] buffer = new byte[256];
            while (true) {
                long remainingMs = (deadline - System.nanoTime()) / 1_000_000L;
                if (remainingMs <= 0) return Optional.empty();
                socket.setSoTimeout((int) Math.min(Integer.MAX_VALUE, remainingMs));
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(packet);
                } catch (SocketTimeoutException timeout) {
                    return Optional.empty();
                }
                String text = new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8).strip();
                Optional<Endpoint> found = parseResponse(text, packet.getAddress());
                if (found.isPresent()) return found;
            }
        } catch (IOException ignored) {
            return Optional.empty();
        }
    }

    private static Set<InetAddress> broadcastTargets() {
        Set<InetAddress> targets = new LinkedHashSet<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nic = interfaces.nextElement();
                if (!nic.isUp() || nic.isLoopback()) continue;
                for (InterfaceAddress addr : nic.getInterfaceAddresses()) {
                    InetAddress broadcast = addr.getBroadcast();
                    if (broadcast instanceof Inet4Address) targets.add(broadcast);
                }
            }
        } catch (IOException ignored) { }
        try {
            targets.add(InetAddress.getByName("255.255.255.255"));
        } catch (IOException ignored) { }
        return targets;
    }

    public static void main(String[] args) {
        int timeoutMs = args.length > 0 ? Integer.parseInt(args[0]) : 1600;
        discover(timeoutMs).ifPresent(ep -> System.out.println(ep.host() + ":" + ep.port()));
    }
}

package pl.edu.bidroom.common;

import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class LanDiscoveryTest {
    @Test void classifiesPrivateLocalAndPublicAddresses() throws Exception {
        assertTrue(LanDiscovery.isPrivateOrLocalAddress(InetAddress.getByName("127.0.0.1")));
        assertTrue(LanDiscovery.isPrivateOrLocalAddress(InetAddress.getByName("0.0.0.0")));
        assertTrue(LanDiscovery.isPrivateOrLocalAddress(InetAddress.getByName("192.168.1.25")));
        assertTrue(LanDiscovery.isPrivateOrLocalAddress(InetAddress.getByName("10.0.0.5")));
        assertTrue(LanDiscovery.isPrivateOrLocalAddress(InetAddress.getByName("172.16.8.4")));
        assertFalse(LanDiscovery.isPrivateOrLocalAddress(InetAddress.getByName("8.8.8.8")));

        assertTrue(LanDiscovery.isPrivateOrLocalClientTarget(InetAddress.getByName("127.0.0.1")));
        assertTrue(LanDiscovery.isPrivateOrLocalClientTarget(InetAddress.getByName("192.168.1.25")));
        assertFalse(LanDiscovery.isPrivateOrLocalClientTarget(InetAddress.getByName("0.0.0.0")));
        assertFalse(LanDiscovery.isPrivateOrLocalClientTarget(InetAddress.getByName("8.8.8.8")));
    }

    @Test void parsesOnlyValidPrivateDiscoveryResponses() throws Exception {
        var lanSender = InetAddress.getByName("192.168.1.42");
        var parsed = LanDiscovery.parseResponse("BIDROOM_SERVER_V2:5001", lanSender);
        assertTrue(parsed.isPresent());
        assertEquals("192.168.1.42", parsed.get().host());
        assertEquals(5001, parsed.get().port());

        assertTrue(LanDiscovery.parseResponse("BIDROOM_SERVER_V2:5001", InetAddress.getByName("8.8.8.8")).isEmpty());
        assertTrue(LanDiscovery.parseResponse("BIDROOM_SERVER_V2:99999", lanSender).isEmpty());
        assertTrue(LanDiscovery.parseResponse("OTHER:5001", lanSender).isEmpty());
    }

    @Test void discoversUdpResponderOnLocalNetwork() throws Exception {
        try (DatagramSocket server = new DatagramSocket(0);
             ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            int udpPort = server.getLocalPort();
            server.setSoTimeout(3000);
            executor.submit((Callable<Void>) () -> {
                byte[] buf = new byte[128];
                DatagramPacket req = new DatagramPacket(buf, buf.length);
                server.receive(req);
                String text = new String(req.getData(), req.getOffset(), req.getLength(), StandardCharsets.UTF_8).strip();
                if (LanDiscovery.REQUEST.equals(text)) {
                    byte[] reply = (LanDiscovery.RESPONSE_PREFIX + 5001).getBytes(StandardCharsets.UTF_8);
                    server.send(new DatagramPacket(reply, reply.length, req.getAddress(), req.getPort()));
                }
                return null;
            });
            var discovered = LanDiscovery.discover(udpPort, 1500);
            assertTrue(discovered.isPresent());
            assertEquals(5001, discovered.get().port());
        }
    }
}

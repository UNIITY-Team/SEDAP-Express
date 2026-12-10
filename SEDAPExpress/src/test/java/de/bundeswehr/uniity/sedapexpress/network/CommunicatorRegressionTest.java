package de.bundeswehr.uniity.sedapexpress.network;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import de.bundeswehr.uniity.sedapexpress.messages.SEDAPExpressMessage;
import de.bundeswehr.uniity.sedapexpress.messages.SEDAPExpressMessage.MessageType;
import de.bundeswehr.uniity.sedapexpress.messages.TIMESYNC;

/**
 * Exercises transport protection and time synchronization without external services or clock changes.
 *
 * @author Volker Voß
 */
class CommunicatorRegressionTest {

    @AfterEach
    void resetGlobalProtection() {
        SEDAPExpressCommunicator.disableMessageAuthentication();
        SEDAPExpressCommunicator.disableMessageEncryption();
        SEDAPExpressCommunicator.setSharedSecretKey(null);
    }

    @Test
    void authenticatedHeaderOnlyMessageRoundTripsAndPlaintextIsRejected() throws Exception {
        TestCommunicator communicator = new TestCommunicator();
        SEDAPExpressCommunicator.setSharedSecretKey(new byte[16]);
        assertTrue(SEDAPExpressCommunicator.enableMessageAuthentication());

        String protectedMessage = communicator.protectWireMessage("HEARTBEAT\n");
        assertTrue(protectedMessage.matches("HEARTBEAT;{6}[A-F0-9]{64}\n"));
        assertNotNull(communicator.decodeWireMessage(protectedMessage));
        assertNull(communicator.decodeWireMessage("HEARTBEAT"));
        assertNull(communicator.decodeWireMessage(protectedMessage.replace("HEARTBEAT", "TIMESYNC")));
    }

    @Test
    void encryptedTrafficUsesTheConfiguredKeysForEachDirection() throws Exception {
        byte[] outbound = new byte[16];
        byte[] inbound = new byte[16];
        Arrays.fill(inbound, (byte) 42);
        TestCommunicator initiator = new TestCommunicator();
        TestCommunicator responder = new TestCommunicator();
        assertNull(initiator.getTransmitEncryptionKey());
        assertNull(initiator.getReceiveEncryptionKey());
        initiator.setDirectionalEncryptionKeys(outbound, inbound);
        responder.setDirectionalEncryptionKeys(inbound, outbound);

        assertArrayEquals(outbound, initiator.getTransmitEncryptionKey());
        assertArrayEquals(inbound, initiator.getReceiveEncryptionKey());
        assertArrayEquals(initiator.getTransmitEncryptionKey(), responder.getReceiveEncryptionKey());
        assertArrayEquals(initiator.getReceiveEncryptionKey(), responder.getTransmitEncryptionKey());
        initiator.getTransmitEncryptionKey()[0] = 99;
        initiator.getReceiveEncryptionKey()[0] = 99;
        assertArrayEquals(outbound, initiator.getTransmitEncryptionKey());
        assertArrayEquals(inbound, initiator.getReceiveEncryptionKey());

        String request = initiator.protectWireMessage("HEARTBEAT");
        String response = responder.protectWireMessage("HEARTBEAT");
        assertNotNull(responder.decodeWireMessage(request));
        assertNotNull(initiator.decodeWireMessage(response));
        assertNull(initiator.decodeWireMessage(request));
        assertNull(responder.decodeWireMessage("HEARTBEAT"));

        initiator.setDirectionalEncryptionKeys(null, null);
        assertNull(initiator.getTransmitEncryptionKey());
        assertNull(initiator.getReceiveEncryptionKey());
    }

    @Test
    void timeSyncSendsTheLastSequenceNumberAndAppliesThePeerTimestamp() throws Exception {
        TestCommunicator communicator = new TestCommunicator();
        communicator.timesyncNumber = 0x7F;
        communicator.doTimesync();

        Long result = communicator.appliedTimes.poll(5, TimeUnit.SECONDS);
        assertNotNull(result);
        assertTrue(result >= TestCommunicator.PEER_TIMESTAMP && result < TestCommunicator.PEER_TIMESTAMP + 1_000);
        assertEquals((byte) 0x7F, communicator.sentNumber);
        assertEquals((byte) 0, communicator.timesyncNumber);
    }

    @Test
    void restAcceptsPutAndRejectsAnInvalidBatchBeforeDeliveringAnyMessage() throws Exception {
        SEDAPExpressRESTServer communicator = new SEDAPExpressRESTServer(0);
        AtomicInteger delivered = new AtomicInteger();
        communicator.subscribeMessages(message -> delivered.incrementAndGet(), MessageType.HEARTBEAT);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/SEDAPEXPRESS", communicator);
        server.start();
        try (HttpClient client = HttpClient.newHttpClient()) {
            URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/SEDAPEXPRESS");
            String invalidBatch = "{\"messages\":[{\"message\":\"HEARTBEAT\"},{\"message\":\"UNKNOWN\"}]}";
            assertEquals(400, sendRestRequest(client, uri, "POST", invalidBatch));
            assertEquals(400, sendRestRequest(client, uri, "POST", "{}"));
            assertEquals(0, delivered.get());

            assertEquals(200, sendRestRequest(client, uri, "PUT", "{\"messages\":[{\"message\":\"HEARTBEAT\"}]}"));
            assertEquals(1, delivered.get());
            assertEquals(405, sendRestRequest(client, uri, "DELETE", ""));
        } finally {
            server.stop(0);
        }
    }

    private static int sendRestRequest(HttpClient client, URI uri, String method, String body) throws Exception {
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(3))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body)).build();
        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    /**
     * Delivers an immediate simulated peer response and captures the resulting clock adjustment.
     *
     * @author Volker Voß
     */
    private static class TestCommunicator extends SEDAPExpressCommunicator {
        private static final long PEER_TIMESTAMP = 1_800_000_000_000L;
        private final LinkedBlockingQueue<Long> appliedTimes = new LinkedBlockingQueue<>();
        private byte sentNumber;

        @Override
        public boolean connect() {
            return true;
        }

        @Override
        public boolean sendSEDAPExpressMessage(SEDAPExpressMessage message) {
            this.sentNumber = message.getNumber();
            distributeReceivedSEDAPExpressMessage(new TIMESYNC((byte) 9, null, "PEER", null, null, null, PEER_TIMESTAMP));
            return true;
        }

        @Override
        boolean applySynchronizedTime(long timestamp) {
            return this.appliedTimes.add(timestamp);
        }

        @Override
        public void stopCommunicator() {
        }

        @Override
        public Exception getLastException() {
            return null;
        }
    }
}

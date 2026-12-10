package de.bundeswehr.uniity.sedapexpress.sample.tcpserver;

import de.bundeswehr.uniity.sedapexpress.utils.EncryptionUtils;
import de.bundeswehr.uniity.sedapexpress.utils.MACUtils;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

import javax.security.auth.DestroyFailedException;

import org.bouncycastle.crypto.kems.MLKEMGenerator;
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters;
import org.bouncycastle.crypto.util.PublicKeyFactory;

import de.bundeswehr.uniity.sedapexpress.messages.KEYEXCHANGE;
import de.bundeswehr.uniity.sedapexpress.messages.KEYEXCHANGE.AESKeyLength;
import de.bundeswehr.uniity.sedapexpress.messages.KEYEXCHANGE.AlgorithmType;
import de.bundeswehr.uniity.sedapexpress.messages.KEYEXCHANGE.ExchangePhase;
import de.bundeswehr.uniity.sedapexpress.messages.SEDAPExpressMessage;
import de.bundeswehr.uniity.sedapexpress.messages.TEXT;

/**
 * Demonstrates ML-KEM-768 key confirmation and directional AES-256-GCM over loopback TCP.
 *
 * @author Volker Voß
 */
final class MLKEMTcpSample {
    private static final String CLIENT = "TCP-CLIENT";
    private static final String SERVER = "TCP-SERVER";
    private static final AlgorithmType ALGORITHM = AlgorithmType.MLKEM768;
    private static final AESKeyLength AES = AESKeyLength.KEY_LENGTH_256_BITS;
    private static final String DEMO_PSK = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";

    private MLKEMTcpSample() {
    }

    /**
     * Runs the initiating client or the responding loopback server.
     *
     * @param port TCP port from 1 through 65535
     * @param useDemoPsk true to authenticate phases 0 and 1 with the public demonstration key
     * @throws IOException if the TCP connection or exchange fails
     * @throws GeneralSecurityException if key confirmation or cryptographic processing fails
     * @throws IllegalArgumentException if the port is invalid
     */
    static void run(int port, boolean useDemoPsk) throws IOException, GeneralSecurityException {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Specify a TCP port from 1 through 65535.");
        }
        byte[] psk = useDemoPsk ? Base64.getDecoder().decode(DEMO_PSK) : null;
        try {
            runLoopback(port, psk);
        } finally {
            if (psk != null) Arrays.fill(psk, (byte) 0);
        }
    }

    private static void runLoopback(int port, byte[] psk) throws IOException, GeneralSecurityException {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        try (ServerSocket server = new ServerSocket(port, 16, loopback)) {
            System.out.println("Listening on loopback TCP port " + port);
            while (!Thread.currentThread().isInterrupted()) {
                try (Socket socket = server.accept()) {
                    exchange(socket, psk);
                } catch (IOException | GeneralSecurityException | IllegalArgumentException e) {
                    System.err.println("Encrypted connection failed: " + e.getMessage());
                }
            }
        }
    }

    private static void exchange(Socket socket, byte[] psk) throws IOException, GeneralSecurityException {
        socket.setSoTimeout(10000);
        var input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
        var output = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.ISO_8859_1));
        KEYEXCHANGE initial;
        KEYEXCHANGE response;
        byte[] secret;
        initial = readExchange(input, true, ExchangePhase.Init);
        verifyInitialPhase(initial, psk);
        if (initial.getAesKeyLength() != AES ||
                !(PublicKeyFactory.createKey(initial.getPublicData()) instanceof MLKEMPublicKeyParameters key)
                || !"ML-KEM-768".equals(key.getParameters().getName())) {
            throw new GeneralSecurityException("Expected ML-KEM-768 with AES-256.");
        }
        var encapsulation = new MLKEMGenerator(EncryptionUtils.random).generateEncapsulated(key);
        try {
            response = message(false, ExchangePhase.Compute);
            response.setPublicData(encapsulation.getEncapsulation());
            sendInitialPhase(output, response, psk);
            secret = encapsulation.getSecret();
        } finally {
            destroy(encapsulation);
        }

        byte[] tx = null;
        byte[] rx = null;
        try {
            var transcript = List.of(wire(initial), wire(response));
            byte[] salt = initial.getSalt();
            var confirmation = message(false, ExchangePhase.Final);
            confirmation.setMAC(MACUtils.computeKeyExchangeConfirmation(secret, salt, CLIENT, SERVER, false, transcript));
            String expected = MACUtils.computeKeyExchangeConfirmation(secret, salt, CLIENT, SERVER, true, transcript);
            tx = EncryptionUtils.deriveDirectionalKey(secret, AES, salt, "ML-KEM-768", false);
            rx = EncryptionUtils.deriveDirectionalKey(secret, AES, salt, "ML-KEM-768", true);
            Arrays.fill(secret, (byte) 0);

            var peer = readExchange(input, true, ExchangePhase.Final);
            verifyTag(expected, peer.getMAC(), "KEYEXCHANGE key confirmation failed.");
            send(output, confirmation.toString());

            System.out.println("ML-KEM-768 confirmed. Directional AES-256-GCM active.");
            String encrypted = input.readLine();
            if (encrypted == null) {
                throw new EOFException("Peer disconnected before sending encrypted TEXT.");
            }
            byte[] plaintext = EncryptionUtils.decrypt_AES_GCM(Base64.getDecoder().decode(encrypted), rx);
            if (!(SEDAPExpressMessage.deserialize(new String(plaintext, StandardCharsets.ISO_8859_1)) instanceof TEXT text)) {
                throw new IOException("Expected an encrypted TEXT message.");
            }
            System.out.println("Received encrypted TEXT: " + text.getTextContent());
            sendText(output, SERVER, "Hello from the TCP server", tx);
        } finally {
            Arrays.fill(secret, (byte) 0);
            if (tx != null) Arrays.fill(tx, (byte) 0);
            if (rx != null) Arrays.fill(rx, (byte) 0);
        }
    }

    private static void destroy(javax.security.auth.Destroyable value) {
        try {
            value.destroy();
        } catch (DestroyFailedException ignored) {
            // Some private-key providers do not implement explicit destruction.
        }
    }

    private static KEYEXCHANGE message(boolean client, ExchangePhase phase) {
        return new KEYEXCHANGE((byte) phase.getIntValue(), System.currentTimeMillis(), client ? CLIENT : SERVER,
                SEDAPExpressMessage.Classification.Unclas, SEDAPExpressMessage.Acknowledgement.FALSE, null,
                client ? SERVER : CLIENT, ALGORITHM, phase, null, null, null, null, null, null);
    }

    private static KEYEXCHANGE readExchange(BufferedReader input, boolean client, ExchangePhase phase) throws IOException {
        String line = input.readLine();
        if (line == null || !(SEDAPExpressMessage.deserialize(line) instanceof KEYEXCHANGE exchange)
                || exchange.getPhase() != phase || exchange.getAlgorithmType() != ALGORITHM
                || !(client ? CLIENT : SERVER).equals(exchange.getSender())
                || !(client ? SERVER : CLIENT).equals(exchange.getRecipient())) {
            throw new IOException("Unexpected KEYEXCHANGE message for phase " + phase + ".");
        }
        return exchange;
    }

    private static void sendInitialPhase(BufferedWriter output, KEYEXCHANGE message, byte[] psk) throws IOException {
        if (psk != null) {
            message.setMAC(MACUtils.computeWireHMAC(psk, message.toString()));
        }
        send(output, message.toString());
    }

    private static void verifyInitialPhase(KEYEXCHANGE message, byte[] psk) throws GeneralSecurityException {
        if (psk != null) {
            verifyTag(MACUtils.computeWireHMAC(psk, wire(message)), message.getMAC(), "KEYEXCHANGE authentication failed.");
        } else if (message.getMAC() != null) {
            throw new GeneralSecurityException("The peer expects pre-shared-key authentication. Select the same mode on both sides.");
        }
    }

    private static void verifyTag(String expected, String actual, String failure) throws GeneralSecurityException {
        if (actual == null || !actual.matches("[0-9A-Fa-f]{" + expected.length() + "}")
                || !MessageDigest.isEqual(HexFormat.of().parseHex(expected), HexFormat.of().parseHex(actual))) {
            throw new GeneralSecurityException(failure);
        }
    }

    private static String wire(KEYEXCHANGE message) {
        return Objects.requireNonNullElseGet(message.getReceivedWireText(), message::toString);
    }

    private static void sendText(BufferedWriter output, String sender, String payload, byte[] key)
            throws IOException, GeneralSecurityException {
        var message = new TEXT();
        message.setSender(sender);
        message.setTextContent(payload);
        send(output, Base64.getEncoder().encodeToString(EncryptionUtils.encrypt_AES_GCM(
                message.toString().getBytes(StandardCharsets.ISO_8859_1), key)));
    }

    private static void send(BufferedWriter output, String line) throws IOException {
        output.write(line);
        output.write('\n');
        output.flush();
    }
}

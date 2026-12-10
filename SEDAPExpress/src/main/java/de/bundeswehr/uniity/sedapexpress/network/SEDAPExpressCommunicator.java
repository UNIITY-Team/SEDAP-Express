/**
 * Note: This license has also been called the “Simplified BSD License” and the “FreeBSD License”.
 *
 * Copyright 2024-2026 UNIITY POC: Volker Voß, Federal Armed Forces of Germany
 *
 * Redistribution and use in source and binary forms, with or without modification, are permitted
 * provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this list of
 * conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice, this list of
 * conditions and the following disclaimer in the documentation and/or other materials provided with
 * the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS “AS IS” AND ANY EXPRESS OR
 * IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND
 * FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
 * SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY
 * THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR
 * OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY
 * OF SUCH DAMAGE.
 */
package de.bundeswehr.uniity.sedapexpress.network;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.logging.Level;
import java.util.logging.Logger;

import de.bundeswehr.uniity.sedapexpress.messages.SEDAPExpressMessage;
import de.bundeswehr.uniity.sedapexpress.messages.SEDAPExpressMessage.Acknowledgement;
import de.bundeswehr.uniity.sedapexpress.messages.SEDAPExpressMessage.MessageType;
import de.bundeswehr.uniity.sedapexpress.messages.TIMESYNC;
import de.bundeswehr.uniity.sedapexpress.processing.SEDAPExpressInputLoggingSubscriber;
import de.bundeswehr.uniity.sedapexpress.processing.SEDAPExpressOutputLoggingSubscriber;
import de.bundeswehr.uniity.sedapexpress.processing.SEDAPExpressSubscriber;
import de.bundeswehr.uniity.sedapexpress.utils.EncryptionUtils;
import de.bundeswehr.uniity.sedapexpress.utils.MACUtils;
import de.bundeswehr.uniity.sedapexpress.utils.TimeUtils;

/**
 * Represents or provides the sedapexpress communicator functionality.
 *
 * @author Volker Voß
 *
 */
public abstract class SEDAPExpressCommunicator {

	protected static final Logger logger = Logger.getLogger(Logger.GLOBAL_LOGGER_NAME);
	static {
		SEDAPExpressCommunicator.logger.setLevel(Level.ALL);
	}

	protected CopyOnWriteArraySet<SEDAPExpressInputLoggingSubscriber> inputLogger = new CopyOnWriteArraySet<>();
	protected CopyOnWriteArraySet<SEDAPExpressOutputLoggingSubscriber> outputLogger = new CopyOnWriteArraySet<>();

	/**
	 * Subscribe for logging messages related to data input
	 * 
	 * @param subscriber The class which should process the logging message
	 */
	public void subscribeForInputLogging(SEDAPExpressInputLoggingSubscriber subscriber) {
		this.inputLogger.add(subscriber);
	}

	/**
	 * Unsubscribe for logging messages related to data input
	 * 
	 * @param subscriber The class which should NOT process the logging message
	 *                   anymore
	 */
	public void unsubscribeForInputLogging(SEDAPExpressInputLoggingSubscriber subscriber) {
		this.inputLogger.remove(subscriber);
	}

	/**
	 * Subscribe for logging messages related to data output
	 * 
	 * @param subscriber The class which should process the logging message
	 */
	public void subscribeForOutputLogging(SEDAPExpressOutputLoggingSubscriber subscriber) {
		this.outputLogger.add(subscriber);
	}

	/**
	 * Unsubscribe for logging messages related to data output
	 * 
	 * @param subscriber The class which should NOT process the logging message
	 *                   anymore
	 */
	public void unsubscribeForOutputLogging(SEDAPExpressOutputLoggingSubscriber subscriber) {
		this.outputLogger.remove(subscriber);
	}

	protected void logInput(String message) {
		this.inputLogger.forEach(il -> il.processSEDAPExpressInputLoggingMessage(message));
	}

	protected void logOutput(String message) {
		this.outputLogger.forEach(il -> il.processSEDAPExpressOutputLoggingMessage(message));
	}

	protected ConcurrentHashMap<MessageType, Set<SEDAPExpressSubscriber>> subscriptions = new ConcurrentHashMap<>();

	/**
	 * Returns the subscriptions.
	 * @return the subscriptions
	 */
	public ConcurrentHashMap<MessageType, Set<SEDAPExpressSubscriber>> getSubscriptions() {
		return this.subscriptions;
	}

	/**
	 * Subscribe one or more message types
	 *
	 * @param subscriber the subscriber for the message types
	 * @param clazzes    Collection of message types which should be subscribed
	 */
	public void subscribeMessages(SEDAPExpressSubscriber subscriber, Collection<MessageType> clazzes) {

		clazzes.forEach(clazz -> {

			this.subscriptions.computeIfAbsent(clazz, x -> new CopyOnWriteArraySet<SEDAPExpressSubscriber>());

			this.subscriptions.get(clazz).add(subscriber);
		});

	}

	/**
	 * Subscribe one or more message types
	 *
	 * @param subscriber the subscriber for the message types
	 * @param clazzes    Collection of message types which should be subscribed
	 */
	public void subscribeMessages(SEDAPExpressSubscriber subscriber, MessageType... clazzes) {

		subscribeMessages(subscriber, Arrays.asList(clazzes));

	}

	/**
	 * Unsubscribe one or more message types
	 *
	 * @param subscriber the original subscriber of the message types
	 * @param clazzes    Collection of message types which should be unsubscribe
	 */
	public void unsubscribeMessages(SEDAPExpressSubscriber subscriber, Collection<MessageType> clazzes) {
		clazzes.forEach(clazz ->

		this.subscriptions.computeIfPresent(clazz, (x, value) -> {
			value.remove(subscriber);
			return value;
		}));
	}

	/**
	 * Unsubscribe one or more message types
	 *
	 * @param subscriber the original subscriber of the message types
	 * @param clazzes    Arrays of message types which should be unsubscribe
	 */
	public void unsubscribeMessages(SEDAPExpressSubscriber subscriber, MessageType... clazzes) {

		unsubscribeMessages(subscriber, Arrays.asList(clazzes));
	}

	/**
	 * Unsubscribe all message types
	 *
	 * @param subscriber the original subscriber of the message types
	 */
	public void unsubscribeAll(SEDAPExpressSubscriber subscriber) {
		unsubscribeMessages(subscriber, MessageType.values());
	}

	/**
	 * Distributes a received message to subscribers registered for its message type.
	 *
	 * @param message received message to distribute; {@code null} is ignored
	 */
	protected void distributeReceivedSEDAPExpressMessage(SEDAPExpressMessage message) {

		if ((message != null) && this.subscriptions.containsKey(message.getMessageType())) {
			this.subscriptions.get(message.getMessageType()).forEach(subscriber -> subscriber.processSEDAPExpressMessage(message));
		}
	}

	private static volatile boolean useMessageAuthentication = false;

	/**
	 * Enables the authentication of messages. You also have to set a shared secret
	 * key to get it working. This method gives you the status back, if every
	 * requirement for using the authentication feature has been fullfilled.
	 * 
	 * @return Status of the message authentiation feature. True means the feature
	 *         is activated, false means not and that not all requirements are
	 *         fullfilled or the shared secret key is not useable.
	 */
	public static boolean enableMessageAuthentication() {
		SEDAPExpressCommunicator.useMessageAuthentication = EncryptionUtils.checkKey(SEDAPExpressCommunicator.sharedSecretKey);
		return SEDAPExpressCommunicator.useMessageAuthentication;
	}

	/**
	 * Disables the message authentication feature.
	 */
	public static void disableMessageAuthentication() {
		SEDAPExpressCommunicator.useMessageAuthentication = false;
	}

	private static volatile boolean useMessageEncryption = false;

	/**
	 * Enables the encryption of messages. You also have to set a shared secret key
	 * to get it working. This method gives you the status back, if every
	 * requirement for using the encryption feature has been fullfilled.
	 * 
	 * @return Status of the message encryption feature. True means the feature is
	 *         activated, false means not and that not all requirements are
	 *         fullfilled or the shared secret key is not useable.
	 */
	public static boolean enableMessageEncrytion() {
		SEDAPExpressCommunicator.useMessageEncryption = EncryptionUtils.checkKey(SEDAPExpressCommunicator.sharedSecretKey);
		return SEDAPExpressCommunicator.useMessageEncryption;
	}

	/**
	 * Disables the message encryption feature.
	 */
	public static void disableMessageEncryption() {
		SEDAPExpressCommunicator.useMessageEncryption = false;
	}

	private static volatile byte[] sharedSecretKey;
	private volatile byte[][] directionalEncryptionKeys;

	/**
	 * Configures directional AES-GCM keys for this communicator after a confirmed key exchange.
	 * Passing two null values clears the directional configuration.
	 *
	 * @param transmitKey a 16- or 32-byte local transmit key, or null when clearing
	 * @param receiveKey a distinct key of the same size for receive traffic, or null when clearing
	 * @throws IllegalArgumentException if the keys have invalid or unequal lengths, are equal,
	 *                                  or only one is null
	 */
	public void setDirectionalEncryptionKeys(byte[] transmitKey, byte[] receiveKey) {
		if (transmitKey == null && receiveKey == null) {
			this.directionalEncryptionKeys = null;
			return;
		}
		if (!EncryptionUtils.checkKey(transmitKey) || !EncryptionUtils.checkKey(receiveKey)
				|| transmitKey.length != receiveKey.length || Arrays.equals(transmitKey, receiveKey)) {
			throw new IllegalArgumentException("Distinct transmit and receive AES keys of the same length are required");
		}
		this.directionalEncryptionKeys = new byte[][] { transmitKey.clone(), receiveKey.clone() };
	}

	/**
	 * Returns a copy of the installed AES-GCM key for local transmission.
	 * The communicator applies this key automatically when sending SEDAP-Express messages.
	 * Callers using a copy directly must preserve nonce uniqueness across all traffic encrypted with this key.
	 *
	 * @return the 16- or 32-byte local transmit key, or {@code null} if directional keys are not installed
	 */
	public byte[] getTransmitEncryptionKey() {
		byte[][] keys = this.directionalEncryptionKeys;
		return keys == null ? null : keys[0].clone();
	}

	/**
	 * Returns a copy of the installed AES-GCM key for local reception.
	 * The communicator applies this key automatically when receiving SEDAP-Express messages.
	 *
	 * @return the 16- or 32-byte local receive key, or {@code null} if directional keys are not installed
	 */
	public byte[] getReceiveEncryptionKey() {
		byte[][] keys = this.directionalEncryptionKeys;
		return keys == null ? null : keys[1].clone();
	}

	/**
	 * Gives the current shared secret key back, which will be used if encryption or
	 * authentication has been enabled
	 * 
	 * @return the shared secrey key
	 */
	public static byte[] getSharedSecretKey() {
		byte[] key = sharedSecretKey;
		return key == null ? null : key.clone();
	}

	/**
	 * Gives the current shared secret key in a BASE64 encoded format back, which
	 * will be used if encryption or authentication has been enabled
	 * 
	 * @return the shared secrey key
	 */
	public static String getSharedSecretKeyAsBASE64Encoded() {
		return Base64.getEncoder().encodeToString(SEDAPExpressCommunicator.sharedSecretKey);
	}

	/**
	 * Sets the shared secret key, which will be used if encryption or
	 * authentication has been enabled
	 * 
	 * @param sharedSecretKey value for shared secret key
	 */
	public static void setSharedSecretKey(byte[] sharedSecretKey) {
		SEDAPExpressCommunicator.sharedSecretKey = sharedSecretKey == null ? null : sharedSecretKey.clone();
	}

	/**
	 * Sets the shared secret key, which will be used if encryption or
	 * authentication has been enabled
	 * 
	 * @param base64EncodedSharedSecretKey the shared secret key in BASE64 encoded
	 *                                     format
	 */
	public static void setSharedSecretKeyfromBASE64(String base64EncodedSharedSecretKey) {
		SEDAPExpressCommunicator.sharedSecretKey = Base64.getDecoder().decode(base64EncodedSharedSecretKey);
	}

	/**
	 * Let the communicator establish a connection
	 * 
	 * @return Result of the connection attempt
	 */
	public abstract boolean connect();

	/**
	 * Sends a SEDAP-Express message to the connected node(s)
	 * 
	 * @param message SEDAP-Express to send
	 * @return Result if the sending was successfully
	 * 
	 * @throws IOException While sending the SEDAP-Express message, somthing gone
	 *                     wrong
	 */
	public abstract boolean sendSEDAPExpressMessage(SEDAPExpressMessage message) throws IOException;

	String protectWireMessage(String message) throws IOException {
		byte[][] directionalKeys = this.directionalEncryptionKeys;
		boolean encrypt = directionalKeys != null || useMessageEncryption;
		boolean authenticate = useMessageAuthentication;
		if (!encrypt && !authenticate) {
			return message;
		}
		byte[] key = sharedSecretKey;
		byte[] encryptionKey = directionalKeys == null ? key : directionalKeys[0];
		if ((encrypt && !EncryptionUtils.checkKey(encryptionKey)) || (authenticate && !EncryptionUtils.checkKey(key))) {
			throw new IOException("Message protection requires a valid shared key");
		}
		String wire = removeLineTerminator(message);
		if (authenticate && !usesConfirmationMac(wire)) {
			String[] fields = Arrays.copyOf(wire.split(";", 8), 8);
			for (int i = 0; i < fields.length; i++) {
				if (fields[i] == null) {
					fields[i] = "";
				}
			}
			String header = String.join(";", Arrays.copyOf(fields, 6)) + ";";
			String payload = fields[7].isEmpty() ? "" : ";" + fields[7];
			wire = header + MACUtils.computeWireHMAC(key, header + payload) + payload;
		} else if (authenticate && !encrypt) {
			throw new IOException("Phase-2 KEYEXCHANGE requires a separate authenticated transport");
		}
		if (encrypt) {
			try {
				wire = Base64.getEncoder().encodeToString(EncryptionUtils.encrypt_AES_GCM(wire.getBytes(StandardCharsets.ISO_8859_1), encryptionKey));
			} catch (GeneralSecurityException | IllegalArgumentException e) {
				throw new IOException("Could not encrypt SEDAP-Express message", e);
			}
		}
		return message.endsWith("\n") ? wire + "\n" : wire;
	}

	SEDAPExpressMessage decodeWireMessage(String message) {
		if (message == null) {
			return null;
		}
		byte[][] directionalKeys = this.directionalEncryptionKeys;
		boolean encrypted = directionalKeys != null || useMessageEncryption;
		boolean authenticated = useMessageAuthentication;
		byte[] key = sharedSecretKey;
		byte[] encryptionKey = directionalKeys == null ? key : directionalKeys[1];
		if ((encrypted && !EncryptionUtils.checkKey(encryptionKey)) || (authenticated && !EncryptionUtils.checkKey(key))) {
			return null;
		}
		try {
			String wire = removeLineTerminator(message);
			if (encrypted) {
				byte[] cleartext = EncryptionUtils.decrypt_AES_GCM(Base64.getDecoder().decode(wire), encryptionKey);
				wire = new String(cleartext, StandardCharsets.ISO_8859_1);
			}
			if (authenticated) {
				if (usesConfirmationMac(wire)) {
					if (!encrypted) {
						return null;
					}
				} else {
					String[] fields = wire.split(";", 8);
					if (fields.length < 7 || fields[6].length() != 64 || !MessageDigest.isEqual(
							HexFormat.of().parseHex(fields[6]), HexFormat.of().parseHex(MACUtils.computeWireHMAC(key, wire)))) {
						return null;
					}
				}
			}
			return SEDAPExpressMessage.deserialize(wire);
		} catch (GeneralSecurityException | IllegalArgumentException e) {
			return null;
		}
	}

	private static boolean usesConfirmationMac(String wire) {
		String[] fields = wire.split(";", 11);
		return fields.length >= 10 && "KEYEXCHANGE".equalsIgnoreCase(fields[0]) && "2".equals(fields[9]);
	}

	private static String removeLineTerminator(String message) {
		if (message.endsWith("\r\n")) {
			return message.substring(0, message.length() - 2);
		}
		return message.endsWith("\n") ? message.substring(0, message.length() - 1) : message;
	}

	public byte timesyncNumber = 0;
	private Thread timeSyncThread;

	/**
	 * Starts one asynchronous time synchronization. A concurrent request is ignored.
	 * The local clock is updated only if a peer supplies a timestamp within the response timeout
	 * and the operating system grants the required permission.
	 */
	public synchronized void doTimesync() {
		if (timeSyncThread != null && timeSyncThread.isAlive()) {
			return;
		}
		byte number = (byte) (timesyncNumber & 0x7F);
		timesyncNumber = (byte) ((number + 1) & 0x7F);
		timeSyncThread = new Thread(() -> synchronizeTime(number), "SEDAP-Express TIMESYNC");
		timeSyncThread.setDaemon(true);
		timeSyncThread.start();
	}

	private void synchronizeTime(byte number) {
		String sender = createSenderId();
		CompletableFuture<Long> targetTime = new CompletableFuture<>();
		long sentAt = System.nanoTime();
		SEDAPExpressSubscriber subscriber = message -> {
			TIMESYNC answer = (TIMESYNC) message;
			if (answer.getTimestamp() != null && !sender.equals(answer.getSender())) {
				long correction = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - sentAt) / 2;
				try {
					targetTime.complete(Math.addExact(answer.getTimestamp(), correction));
				} catch (ArithmeticException e) {
					logger.log(Level.FINE, "Invalid TIMESYNC timestamp", e);
				}
			}
		};
		subscribeMessages(subscriber, MessageType.TIMESYNC);
		try {
			if (!sendSEDAPExpressMessage(new TIMESYNC(number, System.currentTimeMillis(), sender, null, Acknowledgement.FALSE, null))) {
				logger.warning("Could not send TIMESYNC request");
				return;
			}
			if (!applySynchronizedTime(targetTime.get(2, TimeUnit.SECONDS))) {
				logger.warning("The operating system did not apply the synchronized time");
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (IOException | ExecutionException | TimeoutException e) {
			logger.log(Level.WARNING, "Time synchronization failed", e);
		} finally {
			unsubscribeMessages(subscriber, MessageType.TIMESYNC);
		}
	}

	boolean applySynchronizedTime(long timestamp) {
		return TimeUtils.setLocalTime(timestamp);
	}

	/**
	 * Generates and returns the sender id.
	 * @return the result of the operation
	 */
	public String createSenderId() {

		return HexFormat.of().toHexDigits((short) Math.round(Math.random() * 65535));
	}

	/**
	 * Stops and disconnects the communicator
	 */
	public abstract void stopCommunicator();

	/**
	 * Returns the last exception.
	 * @return the last exception
	 */
	public abstract Exception getLastException();

}

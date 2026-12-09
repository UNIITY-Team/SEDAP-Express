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
import java.util.ArrayList;
import java.net.InetSocketAddress;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import de.bundeswehr.uniity.sedapexpress.json.Message;
import de.bundeswehr.uniity.sedapexpress.json.SEDAPExpressJSONMessage;
import de.bundeswehr.uniity.sedapexpress.messages.SEDAPExpressMessage;

/**
 * REST server class for SEDAP-Express
 *
 * @author Volker Voß
 *
 */
public class SEDAPExpressRESTServer extends SEDAPExpressCommunicator implements HttpHandler {

	protected static Logger logger = Logger.getLogger(Logger.GLOBAL_LOGGER_NAME);
	static {
		SEDAPExpressRESTServer.logger.setLevel(Level.ALL);
	}

	private Exception lastException = null;

	private HttpServer server;

	private final int port;

	private volatile boolean status;

	private final Gson gson = new Gson();

	private ThreadPoolExecutor threadPoolExecutor;

	private final LinkedBlockingQueue<String> messageBuffer = new LinkedBlockingQueue<>();

	/**
	 * Instantiate a new SEDAP-Express REST server
	 *
	 * @param port Port to be used
	 */
	public SEDAPExpressRESTServer(final int port) {

		super();

		this.port = port;
	}

	/**
	 * Establishes the connection to the configured endpoint.
	 * 
	 * @return {@code true} if the condition is satisfied; otherwise {@code false}.
	 */
	public synchronized boolean connect() {
		if (this.status) {
			return true;
		}

		SEDAPExpressRESTServer.logger.logp(Level.INFO, "SEDAPExpressRESTServer", "run()", "Starting REST server");
		logInput("Starting REST server");

		try {

			this.server = HttpServer.create(new InetSocketAddress(this.port), 64);
			this.threadPoolExecutor = (ThreadPoolExecutor) Executors.newFixedThreadPool(10);
			this.server.setExecutor(this.threadPoolExecutor);
			this.server.createContext("/SEDAPEXPRESS", this);
			this.server.start();
			this.status = true;

			SEDAPExpressRESTServer.logger.logp(Level.INFO, "SEDAPExpressRESTServer", "run()", "REST server listening on port: " + this.port);
			logInput("REST server listening on port: " + this.port);

			return true;

		} catch (final IOException e) {
			SEDAPExpressRESTServer.logger.logp(Level.SEVERE, "SEDAPExpressRESTServer", "run()", "REST server cannot listening on port: " + this.port);
			logInput("REST server cannot listening on port: " + this.port);

			lastException = e;
			return false;
		}

	}

	/**
	 * Processes the incoming communication or work item.
	 * 
	 * @param exchange value for exchange
	 * @throws IOException if the operation cannot be completed because of this condition
	 */
	@Override
	public void handle(HttpExchange exchange) throws IOException {

		try (exchange) {
			if (!"/SEDAPEXPRESS".equals(exchange.getRequestURI().getPath())) {
				handleResponse(exchange, "{\"success\":\"false\"}", 404);
				return;
			}
			switch (exchange.getRequestMethod()) {
			case "GET" -> {
				var messages = new ArrayList<String>();
				this.messageBuffer.drainTo(messages);
				SEDAPExpressJSONMessage jsonMessage = new SEDAPExpressJSONMessage();
				messages.forEach(wire -> jsonMessage.getMessages().add(new Message(wire)));
				handleResponse(exchange, this.gson.toJson(jsonMessage), 200);
			}
			case "POST", "PUT" -> {
				final ArrayList<SEDAPExpressMessage> messages = new ArrayList<>();
				try {
					String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
					var envelope = JsonParser.parseString(requestBody).getAsJsonObject();
					if (!envelope.has("messages") || !envelope.get("messages").isJsonArray()) {
						throw new IllegalArgumentException("Expected a messages array");
					}
					for (var value : envelope.getAsJsonArray("messages")) {
						var entry = value.getAsJsonObject().get("message");
						SEDAPExpressMessage parsed = entry != null && entry.isJsonPrimitive() && entry.getAsJsonPrimitive().isString()
								? decodeWireMessage(entry.getAsString()) : null;
						if (parsed == null || !hasValidHeader(parsed.getReceivedWireText())) {
							throw new IllegalArgumentException("Invalid SEDAP-Express message");
						}
						messages.add(parsed);
					}
				} catch (RuntimeException e) {
					this.lastException = e;
					handleResponse(exchange, "{\"success\":\"false\"}", 400);
					return;
				}
				messages.forEach(this::distributeReceivedSEDAPExpressMessage);
				handleResponse(exchange, "{\"success\":\"true\"}", 200);
			}
			default -> {
				exchange.getResponseHeaders().set("Allow", "GET, POST, PUT");
				handleResponse(exchange, "{\"success\":\"false\"}", 405);
			}
			}
		}
	}

	private static boolean hasValidHeader(String wire) {
		String[] fields = wire.split(";", 8);
		return (fields.length <= 1 || fields[1].isEmpty() || SEDAPExpressMessage.NUMBER_MATCHER.matcher(fields[1]).matches())
				&& (fields.length <= 6 || fields[6].isEmpty() || SEDAPExpressMessage.MAC_MATCHER.matcher(fields[6]).matches());
	}

	private void handleResponse(HttpExchange exchange, String response, int statusCode) throws IOException {
		byte[] body = response.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
		exchange.sendResponseHeaders(statusCode, body.length);
		exchange.getResponseBody().write(body);
	}

	/**
	 * Sends the supplied message through the configured transport.
	 * 
	 * @param message value for message
	 * @return whether the message was queued for an active server
	 * @throws IOException if message protection fails
	 */
	@Override
	public boolean sendSEDAPExpressMessage(SEDAPExpressMessage message) throws IOException {

		if (!this.status) {

			SEDAPExpressRESTServer.logger.logp(Level.INFO, "SEDAPExpressRESTServer", "sendSEDAPExpressMessage()", "Could not send message, the HTTP server has been stopped!");
			logInput("Could not send message, the HTTP server has been stopped!");

			this.lastException = new IOException("Could not send message, the HTTP server has been stopped!");
			return false;
		}

		this.messageBuffer.add(protectWireMessage(message.toString()));

		return true;
	}

	/**
	 * Stops the communication resource and releases its active connection.
	 */
	@Override
	public synchronized void stopCommunicator() {
		this.status = false;
		if (this.server != null) {
			this.server.stop(0);
			this.threadPoolExecutor.shutdownNow();
			this.server = null;
		}

		SEDAPExpressRESTServer.logger.logp(Level.INFO, "SEDAPExpressRESTServer", "stopCommunicator()", "REST server stopped");
		logInput("REST server stopped");
	}

	/**
	 * Returns the last exception.
	 * 
	 * @return the last exception
	 */
	@Override
	public Exception getLastException() {

		return this.lastException;
	}

}

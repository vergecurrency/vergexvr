package com.vergepay.stratumj;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.AbstractExecutionThreadService;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import com.google.common.util.concurrent.SettableFuture;
import com.vergepay.stratumj.messages.BaseMessage;
import com.vergepay.stratumj.messages.CallMessage;
import com.vergepay.stratumj.messages.MessageException;
import com.vergepay.stratumj.messages.ResultMessage;

import org.json.JSONException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.atomic.AtomicLong;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.HttpsURLConnection;


/**
 * @author John L. Jegutanis
 */
public class StratumClient extends AbstractExecutionThreadService {
    private static final Logger log = LoggerFactory.getLogger(StratumClient.class);
    private static final int SOCKET_CONNECT_TIMEOUT_MS = 45_000;
    private final int NUM_OF_WORKERS = 1;

    private final AtomicLong idCounter = new AtomicLong();
    private final Object writeLock = new Object();
    private final ServerAddress serverAddress;
    final private ExecutorService pool = Executors.newFixedThreadPool(NUM_OF_WORKERS);
    final private ConcurrentHashMap<Long, SettableFuture<ResultMessage>> callers =
            new ConcurrentHashMap<>();
    final private ConcurrentHashMap<String, List<SubscribeResultHandler>> subscribersHandlers =
            new ConcurrentHashMap<>();
    final private BlockingQueue<BaseMessage> queue = new LinkedBlockingDeque<BaseMessage>();
    @VisibleForTesting
    DataOutputStream toServer;
    BufferedReader fromServer;
    private Socket socket;


    public StratumClient(ServerAddress address) {
        serverAddress = address;
    }

    public StratumClient(String host, int port) {
        serverAddress = new ServerAddress(host, port);
    }

    public long getCurrentId() {
        return idCounter.get();
    }

    protected Socket createSocket() throws IOException {
        ServerAddress address = serverAddress;
        log.debug("Opening {} socket to {}:{}",
                address.getTransport(), address.getHost(), address.getPort());

        Socket socket = address.getProxy() == null ? new Socket() : new Socket(address.getProxy());
        InetSocketAddress endpoint = address.getProxy() == null
                ? new InetSocketAddress(address.getHost(), address.getPort())
                : InetSocketAddress.createUnresolved(address.getHost(), address.getPort());
        socket.connect(endpoint, SOCKET_CONNECT_TIMEOUT_MS);

        if (address.getTransport() == ServerAddress.Transport.SSL_TLS) {
            return upgradeToTls(socket, address);
        }

        return socket;
    }

    private Socket upgradeToTls(Socket socket, ServerAddress address) throws IOException {
        SSLSocketFactory sslSocketFactory =
                (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket sslSocket = (SSLSocket) sslSocketFactory.createSocket(
                socket, address.getHost(), address.getPort(), true);
        SSLParameters sslParameters = sslSocket.getSSLParameters();
        sslParameters.setEndpointIdentificationAlgorithm("HTTPS");
        sslSocket.setSSLParameters(sslParameters);
        sslSocket.startHandshake();

        SSLSession session = sslSocket.getSession();
        if (!HttpsURLConnection.getDefaultHostnameVerifier()
                .verify(address.getHost(), session)) {
            throw new IOException("TLS hostname verification failed for " + address.getHost());
        }

        return sslSocket;
    }

    @Override
    protected void startUp() {
        for (int i = 0; i < NUM_OF_WORKERS; i++) {
            pool.submit(new MessageHandler());
        }
        try {
            socket = createSocket();
            log.info("Creating I/O streams to socket: {}", socket);
            toServer = new DataOutputStream(socket.getOutputStream());
            fromServer = new BufferedReader(new InputStreamReader(socket.getInputStream()));
        } catch (Exception e) {
            log.info("Unable to create socket for {}", serverAddress);
            log.info("Reason: {}", e.getMessage());
            triggerShutdown();
        }
    }

    @Override
    protected void triggerShutdown() {
        log.info("Shutting down {}", serverAddress);
        disconnect();
        pool.shutdownNow();
        for (SettableFuture<ResultMessage> future : callers.values()) {
            future.cancel(true);
        }
        callers.clear();
        subscribersHandlers.clear();
    }

    @Override
    protected void run() {
        log.debug("Started listening for server replies");

        String serverMessage;
        while (isRunning() && isConnected()) {
            try {
                serverMessage = fromServer.readLine();
            } catch (IOException e) {
                if (isRunning()) {
                    log.info("Error communicating with server: {}", e.getMessage());
                    triggerShutdown();
                }
                break;
            }

            if (serverMessage == null) {
                log.info("Server closed communications. Shutting down");
                triggerShutdown();
                break;
            }

            log.info("Received message from {}: {}", serverAddress, serverMessage);

            BaseMessage reply;
            try {
                reply = BaseMessage.fromJson(serverMessage);
            } catch (JSONException e) {
                log.error("Server sent malformed data", e);
                continue;
            }

            if (reply.errorOccured()) {
                Exception e = new MessageException(reply.getError(), reply.getFailedRequest());
                log.error("Server reported error from {}: {}", serverAddress, serverMessage);
                log.error("Failed call", e);
                SettableFuture<ResultMessage> caller = callers.remove(reply.getId());
                if (caller != null) caller.setException(e);
            } else {
                boolean added = false;

                try {
                    if (reply.isResult()) {
                        reply = ResultMessage.fromJson(serverMessage);
                    } else if (reply.isCall()) {
                        reply = CallMessage.fromJson(serverMessage);
                    }
                } catch (JSONException e) {
                    // Should not happen as we already checked this exception
                    throw new RuntimeException(e);
                }

                while (!added) {
                    try {
                        queue.put(reply);
                        added = true;
                    } catch (InterruptedException e) {
                        log.debug("Interrupted while adding server reply to queue. Retrying...");
                    }
                }

            }
        }
        log.info("Finished listening for server replies");
    }

    public boolean isConnected() {
        return socket != null && socket.isConnected();
    }

    public void disconnect() {
        if (isConnected()) {
            try {
                socket.close();
            } catch (IOException e) {
                log.error("Unable to close socket", e);
            }
        }
    }

    public ListenableFuture<ResultMessage> call(CallMessage message) {
        SettableFuture<ResultMessage> future = SettableFuture.create();

        try {
            // Discovery and address subscriptions share this socket. Write one complete
            // newline-delimited frame and be ready for a reply before the first byte leaves.
            synchronized (writeLock) {
                long id = idCounter.getAndIncrement();
                message.setId(id);
                byte[] frame = message.toString().getBytes(StandardCharsets.UTF_8);
                callers.put(id, future);
                future.addListener(() -> callers.remove(id, future), MoreExecutors.directExecutor());
                log.info("Sending call to {}: {}", serverAddress, message.getMethod());
                toServer.write(frame);
            }
        } catch (Throwable e) {
            future.setException(e);
            log.error("Error making a call to the server: {}", e.getMessage());
            triggerShutdown();
        }

        return future;
    }

    public ListenableFuture<ResultMessage> subscribe(CallMessage message, SubscribeResultHandler handler) {
        // Add the subscription handler the the subscribersHandlers map so that any future
        // subscription call will be handled by it.

        // If this particular method was not used before, initialize a list of handlers
        if (!subscribersHandlers.containsKey(message.getMethod())) {
            subscribersHandlers.put(message.getMethod(),
                    Collections.synchronizedList(new ArrayList<SubscribeResultHandler>()));
        }

        // Add handler if needed
        if (!subscribersHandlers.get(message.getMethod()).contains(handler)) {
            subscribersHandlers.get(message.getMethod()).add(handler);
        }

        // Make the subscription call, the server will reply immediately
        log.info("Sending subscription to {}: {}", serverAddress, message);
        return call(message);
    }

    public interface SubscribeResultHandler {
        void handle(CallMessage message);
    }

    private class MessageHandler implements Runnable {
        @Override
        public void run() {
            while (!pool.isShutdown()) {
                BaseMessage message = null;
                try {
                    message = queue.take();
                } catch (InterruptedException ignored) {
                }

                if (message != null) {
                    handle(message);
                }
            }
            log.info("Shutdown message handler thread: {}", Thread.currentThread().getName());
        }

        private void handle(BaseMessage message) {
            if (message instanceof ResultMessage) {
                ResultMessage reply = (ResultMessage) message;
                SettableFuture<ResultMessage> future = callers.remove(reply.getId());
                if (future != null) {
                    log.info("Matched result from {} to request id {}", serverAddress, reply.getId());
                    future.set(reply);
                } else {
                    log.error("Received reply from server, but could not find caller",
                            new MessageException("Orphaned reply", reply.toString()));
                }
            } else if (message instanceof CallMessage) {
                CallMessage reply = (CallMessage) message;
                if (subscribersHandlers.containsKey(reply.getMethod())) {
                    List<SubscribeResultHandler> subs;

                    synchronized (subscribersHandlers.get(reply.getMethod())) {
                        // Make a defensive copy
                        subs = ImmutableList.copyOf(subscribersHandlers.get(reply.getMethod()));
                    }

                    for (SubscribeResultHandler handler : subs) {
                        try {
                            log.debug("Running subscriber handler with result: " + reply);
                            handler.handle(reply);
                        } catch (Exception e) {
                            log.error("Error while executing subscriber handler", e);
                        }
                    }
                } else {
                    log.error("Received call from server, but not could find subscriber",
                            new MessageException("Orphaned call", reply.toString()));
                }

            } else {
                log.error("Unable to handle message",
                        new MessageException("Unhandled message", message.toString()));
            }
        }
    }
}

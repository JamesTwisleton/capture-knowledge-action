package com.cka.provider.eventbus;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Sits between the client and the broker, and can drop the client's side of every connection
 * while the broker's stays open, which is what a network change looks like from both ends.
 */
final class HalfClosingProxy implements AutoCloseable {

    private final ServerSocket listening;
    private final String host;
    private final int port;
    private final List<Socket> clientSide = new CopyOnWriteArrayList<>();
    private final List<Socket> brokerSide = new CopyOnWriteArrayList<>();

    HalfClosingProxy(String host, int port) throws IOException {
        this.host = host;
        this.port = port;
        listening = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread.ofVirtual().start(this::accept);
    }

    int port() {
        return listening.getLocalPort();
    }

    void closeClientSideOnly() throws IOException {
        for (var socket : clientSide) {
            socket.close();
        }
    }

    private void accept() {
        while (!listening.isClosed()) {
            try {
                var client = listening.accept();
                var broker = new Socket(host, port);
                clientSide.add(client);
                brokerSide.add(broker);
                Thread.ofVirtual().start(() -> copy(client, broker));
                Thread.ofVirtual().start(() -> copy(broker, client));
            } catch (IOException e) {
                // Closed at the end of the test.
            }
        }
    }

    /** Leaves both sockets as they are when either fails: closing the other is what is avoided. */
    private static void copy(Socket from, Socket to) {
        try {
            from.getInputStream().transferTo(to.getOutputStream());
        } catch (IOException e) {
            // One side has gone.
        }
    }

    @Override
    public void close() throws IOException {
        listening.close();
        closeClientSideOnly();
        for (var socket : brokerSide) {
            socket.close();
        }
    }
}

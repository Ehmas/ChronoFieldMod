package com.chronofield.gametest;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;

/** A TCP proxy on localhost that holds back every chunk for a one way delay (plus jitter), keeping the order. */
final class LagProxy {
    private record Chunk(byte[] data, long due) {}

    private final ServerSocket listener;
    private final List<Socket> open = new CopyOnWriteArrayList<>();
    private volatile int delayMillis;
    private volatile int jitterMillis;

    LagProxy(int targetPort) throws IOException {
        listener = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
        daemon(() -> {
            while (true) {
                Socket client = listener.accept();
                Socket server = new Socket("127.0.0.1", targetPort);
                client.setTcpNoDelay(true);
                server.setTcpNoDelay(true);
                open.add(client);
                open.add(server);
                pipe(client, server);
                pipe(server, client);
            }
        });
    }

    int port() {
        return listener.getLocalPort();
    }

    void delay(int millis, int jitter) {
        delayMillis = millis;
        jitterMillis = jitter;
    }

    /** Resets every connection, as a pulled cable or a crashed client would. */
    void cut() throws IOException {
        for (Socket socket : open) {
            socket.setSoLinger(true, 0);
            socket.close();
        }
        open.clear();
    }

    private void pipe(Socket from, Socket to) {
        BlockingQueue<Chunk> queue = new LinkedBlockingQueue<>();
        Random random = new Random();
        daemon(() -> {
            InputStream in = from.getInputStream();
            byte[] buffer = new byte[65536];
            long last = 0;
            try {
                for (int read; (read = in.read(buffer)) >= 0; ) {
                    long wait = delayMillis + (jitterMillis > 0 ? random.nextInt(jitterMillis + 1) : 0);
                    last = Math.max(last, System.nanoTime() + wait * 1_000_000L);
                    queue.add(new Chunk(Arrays.copyOf(buffer, read), last));
                }
            } finally {
                queue.add(new Chunk(null, last));
            }
        });
        daemon(() -> {
            OutputStream out = to.getOutputStream();
            while (true) {
                Chunk chunk = queue.take();
                for (long left; (left = chunk.due - System.nanoTime()) > 0; ) Thread.sleep(left / 1_000_000L, (int) (left % 1_000_000L));
                if (chunk.data == null) break;
                out.write(chunk.data);
            }
            to.close();
        });
    }

    private interface Work {
        void run() throws Exception;
    }

    private static void daemon(Work work) {
        Thread thread = new Thread(() -> {
            try {
                work.run();
            } catch (Exception closed) {
                // The connection was closed or cut
            }
        }, "lag-proxy");
        thread.setDaemon(true);
        thread.start();
    }
}

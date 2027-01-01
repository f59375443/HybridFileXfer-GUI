package top.weixiansen574.hybridfilexfer.droidcore;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.channels.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import top.weixiansen574.hybridfilexfer.core.SessionAuth;
import top.weixiansen574.hybridfilexfer.core.bean.ServerNetInterface;

/** A single accepting thread, one listener per selected address. No wildcard bind. */
final class SelectedListeners implements Closeable {
    private final Selector selector;
    private final Map<InetAddress, ServerSocketChannel> sockets = new LinkedHashMap<>();
    final List<ServerNetInterface> active = new ArrayList<>();
    final List<ServerNetInterface> skipped = new ArrayList<>();

    SelectedListeners(int port, List<ServerNetInterface> requested) throws IOException {
        selector = Selector.open();
        boolean ok = false;
        try {
            for (ServerNetInterface item : requested) {
                InetAddress address = item.address;
                if (active.size() >= SessionAuth.MAX_TRACKS || address.isAnyLocalAddress()
                        || address.isMulticastAddress()) {
                    skipped.add(item);
                    continue;
                }
                if (!sockets.containsKey(address)) {
                    ServerSocketChannel listener = ServerSocketChannel.open();
                    try {
                        listener.configureBlocking(false);
                        listener.bind(new InetSocketAddress(address, port));
                        listener.register(selector, SelectionKey.OP_ACCEPT);
                        sockets.put(address, listener);
                        if (port == 0) port = listener.socket().getLocalPort();
                    } catch (IOException failure) {
                        listener.close();
                        skipped.add(item);
                        continue;
                    }
                }
                active.add(item);
            }
            if (active.isEmpty()) throw new IOException("No selected address available");
            ok = true;
        } finally {
            if (!ok) close();
        }
    }

    ServerSocketChannel first() { return sockets.values().iterator().next(); }

    // Only the expected listener may supply a data channel. Closing the
    // selector wakes a pending accept, including when no peer is present.
    SocketChannel accept(InetAddress expected, long deadline) throws IOException {
        try {
            for (Map.Entry<InetAddress, ServerSocketChannel> e : sockets.entrySet()) {
                SelectionKey key = e.getValue().keyFor(selector);
                if (key == null) throw new ClosedChannelException();
                key.interestOps(expected == null || expected.equals(e.getKey()) ? SelectionKey.OP_ACCEPT : 0);
            }
            while (selector.isOpen()) {
                selector.selectedKeys().clear();
                long remaining = deadline - System.nanoTime();
                if (deadline != 0 && remaining <= 0) throw new SocketTimeoutException();
                selector.select(deadline == 0 ? 0 : Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining)));
                if (Thread.currentThread().isInterrupted()) throw new ClosedByInterruptException();
                for (SelectionKey key : selector.selectedKeys()) {
                    if (!key.isAcceptable()) continue;
                    SocketChannel peer = ((ServerSocketChannel) key.channel()).accept();
                    if (peer == null) continue;
                    InetAddress local = peer.socket().getLocalAddress();
                    if (sockets.containsKey(local) && (expected == null || expected.equals(local))) return peer;
                    peer.close();
                }
            }
        } catch (ClosedSelectorException | CancelledKeyException closed) {
            throw new ClosedChannelException();
        }
        throw new ClosedChannelException();
    }

    @Override public void close() {
        try { selector.close(); } catch (IOException ignored) { }
        for (ServerSocketChannel listener : sockets.values()) {
            try { listener.close(); } catch (IOException ignored) { }
        }
    }
}

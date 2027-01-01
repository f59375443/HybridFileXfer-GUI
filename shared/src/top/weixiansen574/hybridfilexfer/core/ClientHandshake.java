package top.weixiansen574.hybridfilexfer.core;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import top.weixiansen574.hybridfilexfer.core.bean.ServerNetInterface;
import top.weixiansen574.hybridfilexfer.core.callback.ConnectServerCallback;
import top.weixiansen574.nio.DataByteChannel;

/** Same admission, limits and skip rules on desktop and phone. */
final class ClientHandshake {
    private static final int CONNECT_MS = 6000;

    static boolean connect(HFXClient client, ConnectServerCallback callback, char[] code) throws IOException {
        boolean usb = client.usesAdb();
        int version = SessionAuth.VERSION;
        while (true) {
            callback.onConnectingControlChannel(client.serverControllerAddress, client.controlPort());
            try {
                InetSocketAddress endpoint = new InetSocketAddress(client.serverControllerAddress, client.controlPort());
                if (usb && (endpoint.isUnresolved() || !endpoint.getAddress().isLoopbackAddress())) {
                    throw new SessionAuth.Rejected();
                }
                DataByteChannel control = new DataByteChannel(client.open(endpoint, null, CONNECT_MS));
                client.ctChannel = control;
                control.write(HFXService.CLIENT_HEADER.getBytes(StandardCharsets.UTF_8));
                control.writeInt(version);
                if (control.readBoolean()) break;
                int remote = control.readInt();
                control.close();
                // Only an explicitly forwarded cable can retry an older peer.
                if (usb && version == SessionAuth.VERSION && remote == SessionAuth.LEGACY_USB_VERSION) {
                    version = remote;
                    continue;
                }
                callback.onVersionMismatch(version, remote);
                return false;
            } catch (SessionAuth.Rejected failure) {
                throw failure;
            } catch (IOException failure) {
                callback.onConnectControlFailed();
                return false;
            }
        }
        DataByteChannel control = client.ctChannel;
        try (SessionAuth auth = version == SessionAuth.VERSION
                ? SessionAuth.client(control, control, usb, code) : null) {
            return tracks(client, callback, control, auth);
        }
    }

    private static InetAddress address(DataByteChannel control, boolean optional) throws IOException {
        int length = control.readUnsignedByte();
        if (optional && length == 0) return null;
        if (length != 4 && length != 16) throw new IOException("Invalid IP address length");
        byte[] raw = new byte[length];
        control.readFully(raw);
        return InetAddress.getByAddress(raw);
    }

    private static boolean tracks(HFXClient client, ConnectServerCallback callback,
                                  DataByteChannel control, SessionAuth auth) throws IOException {
        int count = control.readInt();
        if (count < 1 || count > SessionAuth.MAX_TRACKS) throw new IOException("Invalid channel count: " + count);
        List<ServerNetInterface> tracks = new ArrayList<>(count);
        List<String> names = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String name = control.readUTF();
            ServerNetInterface item = new ServerNetInterface(name, address(control, false), address(control, true));
            if (auth != null) SessionAuth.verify(control, auth.offer(count, i, item));
            tracks.add(item);
            names.add(name);
        }

        // Even many unavailable addresses share a bounded connection budget.
        int timeout = Math.min(CONNECT_MS, 2 * CONNECT_MS / count);
        for (int i = 0; i < count; i++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            ServerNetInterface item = tracks.get(i);
            String name = item.name;
            callback.onConnectingTransferChannel(name, item.address, item.clientBindAddress);
            SocketChannel socket = null;
            boolean retained = false;
            try {
                try {
                    if (auth == null && !name.equals("USB_ADB")) throw new IOException("Legacy USB only");
                    if (name.equals("USB_ADB") && !client.usesAdb()) throw new IOException("No USB forwarding");
                    socket = client.open(client.transferAddress(name, item.address), item.clientBindAddress, timeout);
                    if (auth != null) new DataByteChannel(socket).write(auth.track(i, true));
                } catch (IOException failure) {
                    if (Thread.currentThread().isInterrupted() || !client.isRun) throw failure;
                    boolean skip = !client.connections.isEmpty() || i + 1 < count;
                    control.writeBoolean(false);
                    control.writeUTF(skip ? "skip:" + name : name);
                    if (skip && control.readBoolean()) {
                        callback.onTransferChannelSkipped(name, item.address, failure);
                        continue;
                    }
                    callback.onConnectTransferChannelFailed(name, item.address, failure);
                    return false;
                }
                control.writeBoolean(true);
                control.writeUTF(name);
                if (!control.readBoolean()) throw new IOException("Channel rejected: " + name);
                DataByteChannel data = new DataByteChannel(socket);
                if (auth != null) SessionAuth.verify(data, auth.track(i, false));
                client.connections.add(new TransferConnection(TransferConnection.label(names, name, item.address), data));
                retained = true;
                if (!client.isRun) throw new IOException("Session closed");
            } finally {
                if (!retained && socket != null) socket.close();
            }
        }
        return !client.connections.isEmpty();
    }

    private ClientHandshake() {}
}

package top.weixiansen574.hybridfilexfer.droidcore;

import android.os.RemoteException;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import top.weixiansen574.hybridfilexfer.aidl.IIOService;
import top.weixiansen574.hybridfilexfer.core.bean.Directory;
import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;
import top.weixiansen574.hybridfilexfer.core.bean.TrafficInfo;
import top.weixiansen574.hybridfilexfer.core.callback.TransferFileCallback;
import top.weixiansen574.nio.DataByteChannel;

import static top.weixiansen574.hybridfilexfer.core.ControllerIdentifiers.*;

/** A phone-approved directory, valid for one open desktop window on one connection. */
public final class DesktopAccess implements TransferFileCallback {
    private final Runnable changed;
    private volatile String root;
    private volatile boolean pending, transferring, closed;
    private volatile boolean failed;
    private int request;
    // The desktop sends names only. Keep the types it actually saw, scoped to
    // one grant and the last fully written listing. Never mutate a published map.
    private String listedPath;
    private Map<String, Boolean> listedTypes;

    DesktopAccess(Runnable changed) { this.changed = changed; }

    public boolean pending() { return pending; }
    public String root() { return root; }
    public boolean transferring() { return transferring; }
    public boolean failed() { return failed; }
    public synchronized int request() { return request; }
    boolean active() { return pending || root != null; }

    private synchronized void ask() {
        if (closed || active()) return;
        ++request;
        pending = true;
        changed.run();
    }

    public synchronized boolean grant(int id, File directory) {
        if (closed || !pending || request != id || directory.getParentFile() == null) return false;
        root = directory.getAbsolutePath();
        pending = false;
        failed = false;
        changed.run();
        return true;
    }

    public synchronized void revoke(int id) {
        if (request != id || transferring) return;
        pending = false;
        root = null;
        listedPath = null;
        listedTypes = null;
        failed = false;
        changed.run();
    }

    synchronized void close() {
        closed = true;
        transferring = false;
        revoke(request);
    }

    void poll(DataByteChannel channel, HFXServer server) throws IOException {
        String scope;
        short state;
        synchronized (this) {
            // A grant switches pending and root together. Never report a transient
            // denial to the desktop while the user is approving a request.
            scope = root;
            state = scope != null ? DESKTOP_SHARED : pending ? DESKTOP_WAITING : DESKTOP_LOCKED;
        }
        channel.writeShort(state);
        short action = channel.readShort();
        if (action == DESKTOP_IDLE) return;
        if (action == RELEASE_ACCESS) {
            revoke(request());
            return;
        }
        if (action == REQUEST_ACCESS && state == DESKTOP_LOCKED) {
            ask();
            return;
        }
        if (scope == null) throw new IOException("Desktop access not granted");
        try {
            String path = channel.readUTF();
            if (path.isEmpty()) path = scope;
            if (action == LIST_FILES) {
                list(channel, server.ioService, scope, path);
                return;
            }
            if (action != REQUEST_SEND && action != REQUEST_RECEIVE) throw new IOException("Unknown desktop action");
            boolean valid = directory(server.ioService, scope, path);
            List<RemoteFile> files = null;
            if (action == REQUEST_SEND) {
                int count = channel.readInt();
                if (count < 1 || count > MAX_DESKTOP_FILES) throw new IOException("Invalid selection size");
                Map<String, Boolean> types;
                synchronized (this) {
                    types = path.equals(listedPath) ? listedTypes : null;
                }
                if (types == null) valid = false;
                files = new ArrayList<>(count);
                Set<String> names = new HashSet<>();
                for (int i = 0; i < count; i++) {
                    String name = channel.readUTF();
                    if (name.length() > 255) throw new IOException("Invalid file name");
                    if (!valid) continue;
                    Boolean directory = types.get(name);
                    RemoteFile item = directory == null ? null : child(server.ioService, scope, path, name);
                    if (item == null || item.isDirectory() != directory || !names.add(name)) valid = false;
                    else files.add(item);
                }
            }
            if (!valid || !begin(scope)) {
                channel.writeBoolean(false);
                return;
            }
            try {
                channel.writeBoolean(true);
                if (!server.transferDesktop(scope, path, files)) throw new IOException("Desktop transfer interrupted");
            } finally {
                transferring = false;
                changed.run();
            }
        } catch (RemoteException e) {
            throw new IOException("File service unavailable", e);
        }
    }

    private synchronized boolean begin(String scope) {
        if (closed || !scope.equals(root)) return false;
        failed = false;
        transferring = true;
        changed.run();
        return true;
    }

    // Recheck paths in the process with file permissions. Never accept a path
    // supplied by the PC as a new authority or as a substitute for the grant.
    private boolean directory(IIOService io, String scope, String path) throws RemoteException {
        if (path.length() > 4096 || !scope.equals(root)
                || (!path.equals(scope) && !path.startsWith(scope + File.separator))) return false;
        try {
            if (!new File(path).getCanonicalPath().equals(path)) return false;
        } catch (IOException | SecurityException invalid) {
            return false;
        }
        RemoteFile dir = io.sharedFileInfo(scope, path);
        return dir != null && dir.isDirectory();
    }

    private static RemoteFile child(IIOService io, String scope, String path, String name) throws RemoteException {
        File file = new File(path, name);
        if (name.isEmpty() || name.equals(".") || name.equals("..") || name.indexOf(0) >= 0
                || !name.equals(file.getName()) || !path.equals(file.getParent())) return null;
        return io.sharedFileInfo(scope, file.getPath());
    }

    private void list(DataByteChannel ch, IIOService io, String scope, String path)
            throws IOException, RemoteException {
        List<RemoteFile> items = directory(io, scope, path) ? HFXServer.listLocalFiles(io, path) : null;
        if (items == null || items.size() > MAX_DESKTOP_FILES || !scope.equals(root)) {
            ch.writeInt(-1);
            return;
        }
        ch.writeInt(items.size());
        ch.writeUTF(path);
        ch.writeInt(Directory.getCurrentFileSystem());
        Map<String, Boolean> types = new HashMap<>();
        for (RemoteFile file : items) {
            if (!scope.equals(root)) {
                // Empty file names cannot occur. End this listing immediately
                // without disclosing more entries or tearing down the session.
                ch.writeUTF("");
                return;
            }
            ch.writeUTF(file.getName());
            ch.writeLong(file.lastModified());
            ch.writeLong(file.getSize());
            ch.writeBoolean(file.isDirectory());
            types.put(file.getName(), file.isDirectory());
        }
        synchronized (this) {
            if (scope.equals(root)) {
                listedPath = path;
                listedTypes = types;
            }
        }
    }

    // The PC reports per-file progress. Keep the phone's main screen informed
    // without posting UI work for every block on every track.
    @Override public void onFileUploading(String n, String p, long size, long total) {}
    @Override public void onFileDownloading(String n, String p, long size, long total) {}
    @Override public void onSpeedInfo(List<TrafficInfo> stats) {}
    @Override public void onChannelComplete(String n, long bytes, long ms) {}
    @Override public void onChannelError(String n, int type, String message) { failed = true; }
    @Override public void onReadFileError(String message) { failed = true; }
    @Override public void onWriteFileError(String message) { failed = true; }
    @Override public void onComplete(boolean sending, long bytes, long ms) {}
    @Override public void onIncomplete() { failed = true; }
}

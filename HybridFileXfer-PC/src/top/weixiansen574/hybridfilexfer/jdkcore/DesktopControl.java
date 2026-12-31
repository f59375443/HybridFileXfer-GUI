package top.weixiansen574.hybridfilexfer.jdkcore;

import top.weixiansen574.hybridfilexfer.core.bean.Directory;
import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;
import top.weixiansen574.nio.DataByteChannel;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static top.weixiansen574.hybridfilexfer.core.ControllerIdentifiers.*;

/**
 * One outstanding action per connection. Swing only submits snapshots. The original
 * client loop owns every byte on the control channel, including desktop requests.
 */
public final class DesktopControl {
    public static final class Listing {
        public final String path;
        public final List<RemoteFile> files;
        public final String parent;
        private final int fileSystem;

        Listing(String path, int fs, List<RemoteFile> files, String root) {
            this.path = path;
            this.fileSystem = fs;
            this.files = Collections.unmodifiableList(files);
            this.parent = path.equals(root) ? null : path.substring(0, path.lastIndexOf(fs == 0 ? '/' : '\\'));
        }
    }

    private interface Job {
        boolean run(DataByteChannel channel, JdkHFXClient client) throws IOException;
    }

    private volatile boolean supported, busy, waiting;
    private volatile Listing listing;
    private volatile String error = "";
    private boolean open, requesting, releasing;
    private String root;
    private Job pending;

    public boolean supported() { return supported; }
    public boolean busy() { return busy; }
    public boolean waiting() { return waiting; }
    public Listing listing() { return listing; }
    public String error() { return error; }

    public synchronized void open() {
        if (open && (waiting || listing != null || busy)) return;
        if (open) releasing = true;
        open = true;
        requesting = true;
        waiting = true;
        error = "";
    }

    public synchronized void close() {
        open = requesting = waiting = false;
        releasing = true;
        listing = null;
        pending = null;
        root = null;
        error = "";
    }

    private synchronized boolean submit(Listing current, Job job) {
        if (!open || current == null || current != listing || busy || pending != null) return false;
        error = "";
        pending = job;
        return true;
    }

    public synchronized boolean idle() { return !busy && pending == null; }

    public boolean refresh(Listing current) {
        return submit(current, (ch, client) -> list(ch, current.path));
    }

    public boolean up(Listing current) {
        return current != null && current.parent != null && submit(current, (ch, client) -> list(ch, current.parent));
    }

    public boolean enter(Listing current, RemoteFile dir) {
        return current != null && dir.isDirectory() && current.files.contains(dir)
                && submit(current, (ch, client) -> list(ch, dir.getPath()));
    }

    /** Capture the kinds shown in the confirmation before queuing any work. */
    public static final class Upload {
        private final Path[] paths;
        private final BitSet directories = new BitSet();

        public Upload(File[] selection) throws IOException {
            paths = new Path[selection.length];
            for (int i = 0; i < selection.length; i++) {
                Path path = selection[i].toPath();
                BasicFileAttributes entry = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (path.getParent() == null || entry.isSymbolicLink() || entry.isOther()
                        || (!entry.isRegularFile() && !entry.isDirectory())) throw new IOException();
                paths[i] = path;
                directories.set(i, entry.isDirectory());
            }
        }

        public int folderCount() { return directories.cardinality(); }
    }

    public boolean upload(Listing current, File[] selection) {
        try {
            return submitUpload(current, new Upload(selection));
        } catch (IOException | RuntimeException invalid) {
            return false;
        }
    }

    public boolean submitUpload(Listing current, Upload selection) {
        if (selection.paths.length == 0) return false;
        return submit(current, (ch, client) -> {
            List<RemoteFile> items = new ArrayList<>();
            SharedFolder source;
            try {
                Path parent = selection.paths[0].getParent();
                source = new SharedFolder(parent, true);
                Set<Path> seen = new HashSet<>();
                for (int i = 0; i < selection.paths.length; i++) {
                    Path path = selection.paths[i];
                    if (!parent.equals(path.getParent()) || !seen.add(path)) throw new IOException();
                    File checked = source.check(source.root.resolve(path.getFileName()).toString()).toFile();
                    RemoteFile item = new RemoteFile(checked);
                    if (item.isDirectory() != selection.directories.get(i)
                            || (!item.isDirectory() && !checked.isFile())) throw new IOException();
                    items.add(item);
                }
            } catch (IOException | RuntimeException invalid) {
                error = "所选文件或文件夹已变化或无法读取，请重新选择同一目录下的项目。";
                ch.writeShort(DESKTOP_IDLE);
                return true;
            }
            ch.writeShort(REQUEST_RECEIVE);
            ch.writeUTF(current.path);
            if (!ch.readBoolean()) return unavailable();
            boolean alive = client.sendSelection(items, source, new Directory(current.path, current.fileSystem));
            synchronized (this) {
                if (alive && open && current == listing) pending = (next, ignored) -> list(next, current.path);
            }
            return alive;
        });
    }

    public boolean download(Listing current, List<RemoteFile> selection) {
        if (current == null || selection.isEmpty()) return false;
        List<RemoteFile> files = new ArrayList<>(selection);
        if (files.size() > current.files.size() || !new HashSet<>(current.files).containsAll(files)) return false;
        return submit(current, (ch, client) -> {
            ch.writeShort(REQUEST_SEND);
            ch.writeUTF(current.path);
            ch.writeInt(files.size());
            for (RemoteFile file : files) ch.writeUTF(file.getName());
            if (!ch.readBoolean()) return unavailable();
            return client.receiveSelection();
        });
    }

    private boolean unavailable() {
        error = "手机上的文件或文件夹已变化或不可用，请刷新后重新选择。";
        return true;
    }

    private synchronized void stopped() {
        listing = null;
        root = null;
        pending = null;
        waiting = false;
        error = "手机已拒绝或停止共享。";
    }

    private boolean list(DataByteChannel ch, String target) throws IOException {
        ch.writeShort(LIST_FILES);
        ch.writeUTF(target);
        int count = ch.readInt();
        if (count == -1) return unavailable();
        if (count < 0 || count > MAX_DESKTOP_FILES) throw new IOException("手机文件数量无效");
        String path = ch.readUTF();
        int fs = ch.readInt();
        if (path.isEmpty() || path.length() > 4096 || (!target.isEmpty() && !target.equals(path))
                || (fs != Directory.FILE_SYSTEM_UNIX && fs != Directory.FILE_SYSTEM_WINDOWS)) {
            throw new IOException("手机目录无效");
        }
        String base = new Directory(path, fs).path;
        List<RemoteFile> items = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String name = ch.readUTF();
            // The phone revoked access while writing this listing.
            if (name.isEmpty()) {
                stopped();
                return true;
            }
            if (name.equals(".") || name.equals("..") || name.indexOf('/') >= 0
                    || (fs == Directory.FILE_SYSTEM_WINDOWS && name.indexOf('\\') >= 0) || name.length() > 255) {
                throw new IOException("手机文件名无效");
            }
            items.add(new RemoteFile(name, base + name, ch.readLong(), ch.readLong(), ch.readBoolean()));
        }
        items.sort(Comparator.comparing(RemoteFile::isDirectory).reversed()
                .thenComparing(RemoteFile::getName, String.CASE_INSENSITIVE_ORDER));
        synchronized (this) {
            if (open && !releasing) {
                if (target.isEmpty()) root = path;
                listing = new Listing(path, fs, items, root);
                error = "";
            }
        }
        return true;
    }

    // Only the phone initiates frames. This avoids a second port and interleaving with
    // normal phone commands. Never hold the Swing state lock across socket or disk I/O.
    boolean poll(short state, DataByteChannel ch, JdkHFXClient client) throws IOException {
        short reply = DESKTOP_IDLE;
        Job job = null;
        synchronized (this) {
            supported = true;
            if (releasing && state != DESKTOP_LOCKED) {
                reply = RELEASE_ACCESS;
            } else if (state == DESKTOP_LOCKED) {
                releasing = false;
                if (open && requesting) {
                    reply = REQUEST_ACCESS;
                    requesting = false;
                } else if (open && (waiting || listing != null)) {
                    stopped();
                }
            } else if (!open) {
                reply = RELEASE_ACCESS;
            } else if (state == DESKTOP_SHARED) {
                requesting = false;
                waiting = false;
                if (listing == null && error.isEmpty()) job = (channel, unused) -> list(channel, "");
                else job = pending;
                pending = null;
                busy = job != null;
            }
        }
        if (job == null) {
            ch.writeShort(reply);
            return true;
        }
        try {
            return job.run(ch, client);
        } finally {
            busy = false;
        }
    }
}

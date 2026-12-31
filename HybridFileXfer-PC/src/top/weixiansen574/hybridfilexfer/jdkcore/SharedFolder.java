package top.weixiansen574.hybridfilexfer.jdkcore;

import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;
import top.weixiansen574.hybridfilexfer.core.TransferNames;

import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/** A GUI session shares one directory, not every drive visible to the Java process. */
public final class SharedFolder {
    public final Path root;

    public SharedFolder(Path directory) throws IOException {
        this(directory, false);
    }

    // An explicit selection may contain individual files at a drive root.
    // This scope is used only by the local reader, never by phone commands.
    SharedFolder(Path directory, boolean selection) throws IOException {
        if (!directory.isAbsolute() || (!selection && directory.normalize().getParent() == null)) {
            throw new IOException("请选择一个具体的共享文件夹。");
        }
        // Check the user's selection before toRealPath can resolve a link to a different folder.
        if (!ordinary(directory)) throw new IOException("请选择实际的共享文件夹，不能选择链接。");
        root = directory.toRealPath();
        if ((!selection && root.getParent() == null) || !Files.isDirectory(root)) throw new IOException("请选择一个有效的共享目录。");
        // Windows ACL preflight can disagree with real directory access. Open the directory;
        // check creation permissions on actual receives so read-only sources can still send.
        try (DirectoryStream<Path> ignored = Files.newDirectoryStream(root)) {
            checkEntry(root);
        }
    }

    Path check(String path) throws IOException {
        try {
            Path target = Paths.get(path);
            if (!target.isAbsolute() || !target.startsWith(root) || !target.equals(target.normalize())) {
                throw new AccessDeniedException(path);
            }
            Path current = root;
            checkEntry(current);
            if (target.equals(root)) return root;
            for (Path child : root.relativize(target)) {
                current = current.resolve(child);
                if (File.separatorChar == '\\' && (child.toString().endsWith(".") || child.toString().endsWith(" "))) {
                    throw new AccessDeniedException(path);
                }
                checkEntry(current);
            }
            return target;
        } catch (InvalidPathException e) {
            throw new IOException("文件路径无效", e);
        }
    }

    private static boolean ordinary(Path path) throws IOException {
        BasicFileAttributes entry = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        return !entry.isSymbolicLink() && !entry.isOther() && (entry.isDirectory() || entry.isRegularFile());
    }

    private void checkEntry(Path path) throws IOException {
        try {
            if (!ordinary(path)) throw new AccessDeniedException(path.toString());
        } catch (NoSuchFileException e) {
            if (path.equals(root)) throw e;
            // A new incoming directory or file may not exist yet.
        }
    }

    boolean allows(String path) {
        try { check(path); return true; }
        catch (IOException e) { return false; }
    }

    List<RemoteFile> list(String path, boolean sending) throws IOException {
        File[] entries = check(path).toFile().listFiles();
        if (entries == null) return null;
        List<RemoteFile> result = new ArrayList<>(entries.length);
        for (File entry : entries) {
            try {
                if (ordinary(entry.toPath())) result.add(new RemoteFile(entry));
            } catch (IOException e) {
                // Browsing hides inaccessible entries. A selected tree must not silently lose files.
                if (sending) throw e;
            }
        }
        return result;
    }

    boolean mkdir(String parent, String child) {
        try {
            Path name = Paths.get(child);
            if (name.getRoot() != null || name.getNameCount() != 1 || child.isEmpty()) return false;
            Path dir = check(check(parent).resolve(name).toString());
            Files.createDirectory(dir);
            return true;
        } catch (IOException | InvalidPathException e) {
            return false;
        }
    }

    /** Publish only after all blocks were written, without replacing an existing PC file. */
    static void publish(Path source, Path requested) throws IOException {
        String name = requested.getFileName().toString();
        Path candidate = requested;
        for (int i = 1; ; i++) {
            try {
                Files.move(source, candidate);
                return;
            } catch (FileAlreadyExistsException e) {
                if (i > 9999) throw e;
                candidate = requested.resolveSibling(numberedName(name, i));
            }
        }
    }

    // Reserve room for the complete suffix on Windows, even when its digit count changes.
    static String numberedName(String name, int number) {
        return TransferNames.fileName(name, number, File.separatorChar == '\\');
    }
}

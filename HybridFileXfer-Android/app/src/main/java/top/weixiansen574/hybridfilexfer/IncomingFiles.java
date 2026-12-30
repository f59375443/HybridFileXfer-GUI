package top.weixiansen574.hybridfilexfer;

import android.os.Build;

import java.io.File;
import java.io.IOException;

/** Runs in the process with file permissions, including in Shizuku mode. */
final class IncomingFiles {
    private final File root;

    IncomingFiles(String rootPath) throws IOException {
        root = new File(rootPath).getCanonicalFile();
        if (!root.isDirectory()) throw new IOException("Invalid receive directory: " + rootPath);
    }

    File checked(String path) throws IOException {
        File file = new File(path);
        if (!file.isAbsolute() || file.getParentFile() == null || path.indexOf(0) >= 0) {
            throw new IOException("Invalid file path");
        }
        File target = file.getCanonicalFile();
        String prefix = root.getPath();
        if (!prefix.endsWith(File.separator)) prefix += File.separator;
        if (target.equals(root) || !target.getPath().startsWith(prefix)) {
            throw new IOException("Outside the receive directory: " + path);
        }
        // Keep the requested leaf. Never follow a link when choosing the final name.
        if (!target.equals(new File(file.getParentFile().getCanonicalFile(), file.getName()))) {
            throw new IOException("Invalid destination: " + path);
        }
        return target;
    }

    private static void ensureDirectory(File dir) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("Cannot create directory: " + dir);
        }
    }

    void mkdirs(String path) throws IOException {
        ensureDirectory(checked(path));
    }

    File prepare(String path) throws IOException {
        File parent = checked(path).getParentFile();
        ensureDirectory(parent);
        return File.createTempFile(".hfx-", ".part", parent);
    }

    File finish(String temporary, String requested) throws IOException {
        File staging = checked(temporary);
        File dest = checked(requested);
        File parent = dest.getParentFile();
        if (!staging.isFile() || !staging.getName().startsWith(".hfx-")
                || !staging.getName().endsWith(".part") || !parent.equals(staging.getParentFile())) {
            throw new IOException("Invalid temporary file: " + temporary);
        }
        String name = dest.getName();
        int split = name.lastIndexOf('.');
        if (split <= 0) split = name.length();
        for (int n = 0; n < Integer.MAX_VALUE; n++) {
            File candidate = n == 0 ? dest : new File(parent,
                    name.substring(0, split) + " (" + n + ")" + name.substring(split));
            if (candidate.exists()) continue;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    java.nio.file.Files.move(staging.toPath(), candidate.toPath());
                    return candidate;
                } catch (java.nio.file.FileAlreadyExistsException taken) {
                    continue;
                }
            }
            // Android 7 lacks Files.move. Reserve a new name before the POSIX rename.
            if (!candidate.createNewFile()) continue;
            if (staging.renameTo(candidate)) return candidate;
            if (!candidate.delete()) throw new IOException("Cannot release reservation: " + candidate);
            throw new IOException("Cannot publish file: " + candidate);
        }
        throw new IOException("No free file name: " + dest);
    }
}

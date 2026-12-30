package top.weixiansen574.hybridfilexfer.core;

import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

import top.weixiansen574.hybridfilexfer.core.bean.Directory;

/** One instance per list of siblings. Reserve names before blocks are split across tracks. */
public final class TransferNames {
    private final boolean windows;
    private final Set<String> used;

    TransferNames(Directory destination) {
        windows = destination.fileSystem == Directory.FILE_SYSTEM_WINDOWS;
        used = windows ? new TreeSet<>(String.CASE_INSENSITIVE_ORDER) : new HashSet<>();
    }

    String reserve(String path, boolean directory) {
        int start = path.lastIndexOf(windows ? '\\' : '/') + 1;
        String leaf = path.substring(start);
        for (int n = 0; ; n++) {
            String name = fit(leaf, n, windows, directory);
            String candidate = name.equals(leaf) ? path : path.substring(0, start) + name;
            if (used.add(candidate)) return candidate;
        }
    }

    public static String fileName(String name, int number, boolean windows) {
        return fit(name, number, windows, false);
    }

    // Windows counts UTF-16 units. Android filenames must fit in 255 UTF-8 bytes.
    private static String fit(String name, int number, boolean windows, boolean directory) {
        if (number == 0 && (windows ? name.length() <= 255 : name.length() <= 85)) return name;
        String suffix = number == 0 ? "" : " (" + number + ")";
        int room = 255 - suffix.length();
        int dot = directory ? -1 : name.lastIndexOf('.');
        if (dot <= 0) dot = name.length();
        int extensionSize = 0;
        for (int i = dot; i < name.length();) {
            int cp = name.codePointAt(i);
            extensionSize += width(cp, windows);
            i += Character.charCount(cp);
        }
        // If even one character plus the extension cannot fit, trim the whole name.
        if (extensionSize + width(name.codePointAt(0), windows) > room) dot = name.length();
        else room -= extensionSize;
        int end = 0;
        while (end < dot) {
            int cp = name.codePointAt(end);
            room -= width(cp, windows);
            if (room < 0) break;
            end += Character.charCount(cp);
        }
        if (number == 0 && end == dot) return name;
        return name.substring(0, end) + suffix + name.substring(dot);
    }

    private static int width(int cp, boolean windows) {
        if (windows) return Character.charCount(cp);
        return cp <= 0x7f ? 1 : cp <= 0x7ff ? 2 : cp <= 0xffff ? 3 : 4;
    }
}

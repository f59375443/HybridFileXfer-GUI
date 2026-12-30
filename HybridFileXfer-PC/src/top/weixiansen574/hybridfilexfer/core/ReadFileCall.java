package top.weixiansen574.hybridfilexfer.core;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.LinkedBlockingDeque;

import top.weixiansen574.hybridfilexfer.core.bean.Directory;
import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;

public abstract class ReadFileCall implements Callable<Void> {
    public static final FileBlock END_POINT = new FileBlock(true, -1, "END_POINT", 0, 0, -1, null);
    public static final FileBlock INTERRUPT = new FileBlock(true, -1, "INTERRUPT", 0, 0, -1, null);
    public static final FileBlock READ_ERROR = new FileBlock(true, -1, "READ_ERROR", 0, 0, -1, null);
    public static final FileBlock WRITE_ERROR = new FileBlock(true, -1, "WRITE_ERROR", 0, 0, -1, null);

    private final LinkedBlockingDeque<FileBlock> deque = new LinkedBlockingDeque<>();
    private final LinkedBlockingDeque<ByteBuffer> buffers;
    private final List<RemoteFile> files;
    private final Directory localDir;
    private final Directory remoteDir;
    private final int operateThreadCount;
    private int fileIndex = -1;

    public ReadFileCall(LinkedBlockingDeque<ByteBuffer> buffers, List<RemoteFile> files, Directory localDir, Directory remoteDir, int operateThreadCount) {
        this.buffers = buffers;
        this.files = files;
        this.localDir = localDir;
        this.remoteDir = remoteDir;
        this.operateThreadCount = operateThreadCount;
    }

    @Override
    public Void call() throws Exception {
        try {
            readSelection(files, localDir, remoteDir, true);
            for (int i = 0; i < operateThreadCount; i++) {
                deque.add(END_POINT);
            }
        } catch (Exception e) {
            //当发生读取错误时
            for (int i = 0; i < operateThreadCount; i++) {
                deque.add(READ_ERROR);
            }
            throw e;
        }
        return null;
    }

    private void readSelection(List<RemoteFile> entries, Directory source, Directory dest,
                               boolean selected) throws Exception {
        TransferNames names = new TransferNames(dest);
        for (RemoteFile file : entries) {
            if (selected && !fileExists(file.getPath())) {
                throw new FileNotFoundException("文件已移走或无法读取：" + file.getPath());
            }
            String target = names.reserve(source.generateTransferPath(file.getPath(), dest), file.isDirectory());
            fileIndex++;
            if (!file.isDirectory()) {
                readToDeque(file, target);
                continue;
            }
            deque.add(new FileBlock(false, fileIndex, target, file.lastModified(), 0, 0, null));
            List<RemoteFile> children = listFiles(file.getPath());
            if (children == null) throw new IOException("无法列出文件夹：" + file.getPath());
            // Descendants must follow the actual, possibly numbered directory.
            readSelection(children, new Directory(file.getPath(), source.fileSystem),
                    new Directory(target, dest.fileSystem), false);
        }
    }

    private void readToDeque(RemoteFile file, String target) throws Exception {
        FileChannel channel = openFile(file.getPath());
        try {
            long length = channel.size();
            long remaining = length;
            int index = 0;
            // A zero length file still needs a single header.
            do {
                int size = (int) Math.min(remaining, FileBlock.BLOCK_SIZE);
                ByteBuffer buffer = buffers.take();
                buffer.clear();
                buffer.limit(size);
                try {
                    while (buffer.hasRemaining()) {
                        if (channel.read(buffer) < 0) throw new java.io.EOFException(file.getPath());
                    }
                } catch (java.io.IOException e) {
                    recycleBuffer(buffer);
                    throw e;
                }
                deque.add(new FileBlock(true, fileIndex, target, file.lastModified(), length, index++, buffer));
                remaining -= size;
            } while (remaining > 0);
        } finally {
            closeFile();
        }
    }

    public void recycleBuffer(ByteBuffer buffer) {
        buffers.add(buffer);
    }

    public FileBlock takeBlock() throws InterruptedException {
        return deque.take();
    }

    public void shutdownByRemoteError(boolean interrupted) {
        for (int i = 0; i < operateThreadCount; i++) {
            deque.addFirst(interrupted ? INTERRUPT : WRITE_ERROR);
        }
    }

    //当其中任意一条通道断开时
    public void shutdownByConnectionBreak() {
        for (int i = 0; i < operateThreadCount - 1; i++) {
            deque.addFirst(INTERRUPT);
        }
    }

    protected abstract boolean fileExists(String path) throws Exception;

    protected abstract List<RemoteFile> listFiles(String path) throws Exception;

    protected abstract FileChannel openFile(String path) throws Exception;

    protected abstract void closeFile() throws Exception;

}

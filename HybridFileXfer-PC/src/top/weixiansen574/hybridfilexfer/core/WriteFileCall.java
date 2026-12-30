package top.weixiansen574.hybridfilexfer.core;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.LinkedBlockingDeque;

public abstract class WriteFileCall implements Callable<Void> {
    private final LinkedBlockingDeque<ByteBuffer> buffers;
    private final boolean[] channelFinished;
    private final ArrayList<LinkedList<FileBlock>> dequeArray;
    private boolean canceled = false;
    private IOException channelFailure;

    // Another track can deliver a file before its directory header. Record missing
    // parents before mkdirs/prepare implicitly creates them. Never stamp an old directory.
    private final Map<File, DirectoryState> directories = new HashMap<>();

    private static final class DirectoryState {
        final boolean existed;
        Long modified;

        DirectoryState(boolean existed) { this.existed = existed; }
    }

    private void rememberDirectories(File dir) throws Exception {
        while (dir != null && !directories.containsKey(dir)) {
            boolean existed = directoryExists(dir.getPath());
            directories.put(dir, new DirectoryState(existed));
            if (existed) break;
            dir = dir.getParentFile();
        }
    }

    // Keep only gaps between tracks. A single high block number must not allocate a huge bitmap.
    private static final class Sequence {
        private long next;
        private final Set<Integer> ahead = new HashSet<>();

        boolean contains(int index) { return index < next || ahead.contains(index); }

        void add(int index) {
            if (index != next) { ahead.add(index); return; }
            do { next++; } while (next <= Integer.MAX_VALUE && ahead.remove((int) next));
        }
    }

    private static final class Pending {
        final String path, destination;
        final long size;
        final Sequence blocks = new Sequence();

        Pending(FileBlock first, String destination) {
            this.path = first.path;
            this.size = first.totalSize;
            this.destination = destination;
        }
    }

    public WriteFileCall(LinkedBlockingDeque<ByteBuffer> buffers, int dequeCount) {
        this.buffers = buffers;
        dequeArray = new ArrayList<>(dequeCount);
        channelFinished = new boolean[dequeCount];  // 初始化通道结束状态
        for (int i = 0; i < dequeCount; i++) {
            dequeArray.add(new LinkedList<>());
        }
    }

    @Override
    public Void call() throws Exception {
        FileChannel channel = null;
        int currentFile = -1;
        String destination = null;
        long cursor = 0;
        Sequence finished = new Sequence();
        Map<Integer, Pending> pending = new HashMap<>();
        try {
            FileBlock block;
            while ((block = takeBlock()) != null) {
                if (finished.contains(block.fileIndex)) throw new IOException("重复的文件分块：" + block.path);
                Pending file = pending.get(block.fileIndex);
                if (block.isDirectory()) {
                    if (file != null) throw new IOException("文件和文件夹编号冲突：" + block.path);
                    File dir = new File(block.path);
                    rememberDirectories(dir);
                    DirectoryState state = directories.get(dir);
                    if (state.modified != null) {
                        throw new IOException("同一批文件包含重名目录，请更新发送端或分开传输。");
                    }
                    tryMkdirs(block.path);
                    state.modified = block.lastModified;
                    finished.add(block.fileIndex);
                    continue;
                }
                if (file != null && (!file.path.equals(block.path) || file.size != block.totalSize
                        || file.blocks.contains(block.index))) {
                    throw new IOException("文件分块重复或信息不一致：" + block.path);
                }
                if (currentFile != block.fileIndex) {
                    if (channel != null) {
                        closeFile();
                        channel = null;
                    }
                    if (file == null) {
                        rememberDirectories(new File(block.path).getParentFile());
                        createParentDirIfNotExists(block.path);
                        destination = destinationFor(block);
                        if (block.calcBlockCount() > 1) {
                            file = new Pending(block, destination);
                            pending.put(block.fileIndex, file);
                        }
                    } else destination = file.destination;
                    channel = createAndOpenFile(destination, block.totalSize);
                    currentFile = block.fileIndex;
                    cursor = 0;
                }
                if (cursor != block.getStartPosition()) {
                    cursor = block.getStartPosition();
                    channel.position(cursor);
                }
                ByteBuffer data = block.data;
                data.flip();
                while (data.hasRemaining()) cursor += channel.write(data);
                buffers.add(data);
                if (file != null) file.blocks.add(block.index);
                if (file == null || file.blocks.next == block.calcBlockCount()) {
                    closeFile();
                    channel = null;
                    setLastModified(destination, block.lastModified);
                    finishFile(destination, block.path);
                    finished.add(block.fileIndex);
                    pending.remove(block.fileIndex);
                }
            }
            if (channelFailure != null) throw channelFailure;
            if (!canceled && (!pending.isEmpty() || !finished.ahead.isEmpty()))
                throw new IOException("收到的文件或分块不完整，请重新传输。");
            if (!canceled) {
                for (Map.Entry<File, DirectoryState> entry : directories.entrySet()) {
                    DirectoryState dir = entry.getValue();
                    if (!dir.existed && dir.modified != null) {
                        setLastModified(entry.getKey().getPath(), dir.modified);
                    }
                }
            }
        } catch (Exception e) {
            cancel();
            throw e;
        } finally {
            if (channel != null) closeFile();
        }
        return null;
    }

    public ByteBuffer getBuffer() throws InterruptedException {
        return buffers.take();
    }

    // 新增方法：标记通道结束
    public synchronized void finishChannel(int tIndex) {
        channelFinished[tIndex] = true;
        notify();  // 唤醒可能阻塞的写线程
    }

    public synchronized void failChannel(IOException error) {
        if (channelFailure == null) channelFailure = error;
        cancel();
    }

    // A disk failure can race a socket failure. Classify the actual exception that won.
    synchronized boolean isChannelFailure(Throwable cause) {
        return cause != null && cause == channelFailure;
    }

    public synchronized void cancel(){
        if (canceled) return;
        canceled = true;
        //回收未写入硬盘的块的ByteBuffer
        for (LinkedList<FileBlock> deque : dequeArray) {
            for (FileBlock fileBlock : deque) {
                if (fileBlock.data != null){
                    buffers.add(fileBlock.data);
                }
            }
            deque.clear();
        }
        notify();
    }

    // 修改后的putBlock（保持原有逻辑）
    public synchronized void putBlock(FileBlock block, int tIndex) {
        if (canceled) {
            if (block.data != null) buffers.add(block.data);
            return;
        }
        dequeArray.get(tIndex).add(block);
        notify();  // 唤醒可能阻塞的写线程
    }


    // 重构后的takeBlock（实现阻塞等待）
    private synchronized FileBlock takeBlock() throws InterruptedException {
        while (true) {
            FileBlock block = tryTakeBlockInternal();

            if (block != null) return block;

            //检查终止条件：所有通道结束 + 所有队列为空
            if (canceled || (allChannelsFinished() && allQueuesEmpty())) {
                return null;
            }

            wait();  // 阻塞等待直到被唤醒
        }
    }

    public synchronized FileBlock tryTakeBlockInternal() {
        FileBlock minHead = null;
        int mdqIndex = -1;

        for (int i = 0; i < dequeArray.size(); i++) {
            LinkedList<FileBlock> deque = dequeArray.get(i);
            if (!deque.isEmpty()) {
                FileBlock head = deque.getFirst();
                if (minHead == null || head.compareTo(minHead) < 0) {
                    minHead = head;
                    mdqIndex = i;
                }
            }
        }
        if (minHead != null) {
            dequeArray.get(mdqIndex).removeFirst();
        }
        return minHead;
    }

    private boolean allChannelsFinished() {
        for (boolean finished : channelFinished) {
            if (!finished) return false;
        }
        return true;
    }

    // 辅助方法：检查所有队列是否为空
    private boolean allQueuesEmpty() {
        for (LinkedList<FileBlock> deque : dequeArray) {
            if (!deque.isEmpty()) return false;
        }
        return true;
    }

    private void setLastModified(String file, long time) throws Exception {
        if (!setFileLastModified(file,time)) {
            System.err.println("Could not preserve the modification time");
        }
    }

    protected String destinationFor(FileBlock block) throws Exception { return block.path; }

    protected void finishFile(String destination, String requested) throws Exception { }

    protected abstract void createParentDirIfNotExists(String path) throws Exception;
    protected abstract boolean directoryExists(String path) throws Exception;
    protected abstract void tryMkdirs(String path) throws Exception;
    protected abstract FileChannel createAndOpenFile(String path,long length) throws Exception;
    protected abstract void closeFile() throws Exception;
    protected abstract boolean setFileLastModified(String path,long time) throws Exception;
}

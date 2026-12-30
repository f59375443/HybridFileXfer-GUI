package top.weixiansen574.hybridfilexfer.jdkcore;

import top.weixiansen574.hybridfilexfer.core.WriteFileCall;
import top.weixiansen574.hybridfilexfer.core.FileBlock;
import java.nio.file.Files;
import java.nio.file.Path;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.concurrent.LinkedBlockingDeque;

public class JdkWriteFileCall extends WriteFileCall {
    private final SharedFolder folder;
    private RandomAccessFile file;
    private FileChannel channel;

    public JdkWriteFileCall(LinkedBlockingDeque<ByteBuffer> buffers, int dequeCount) {
        this(buffers, dequeCount, null);
    }

    JdkWriteFileCall(LinkedBlockingDeque<ByteBuffer> buffers, int dequeCount, SharedFolder folder) {
        super(buffers, dequeCount);
        this.folder = folder;
    }

    @Override protected String destinationFor(FileBlock block) throws IOException {
        if (folder == null) return block.path;
        Path target = folder.check(block.path);
        return Files.createTempFile(target.getParent(), ".hfx-", ".part").toString();
    }

    @Override protected void finishFile(String destination, String requested) throws IOException {
        if (folder != null) folder.publish(destination, requested);
    }

    @Override
    protected void createParentDirIfNotExists(String path) throws Exception {
        if (folder != null) {
            Path target = folder.check(path);
            if (target.equals(folder.root)) throw new IOException("不能覆盖共享目录");
            Files.createDirectories(target.getParent());
            return;
        }
        File file = new File(path);
        File parentFile = file.getParentFile();
        //如果就是根目录的情况
        if (parentFile == null) {
            return;
        }
        mkdirOrThrow(parentFile);
    }

    @Override
    protected void tryMkdirs(String path) throws Exception {
        if (folder == null) mkdirOrThrow(new File(path));
        else Files.createDirectories(folder.check(path));
    }

    @Override
    protected FileChannel createAndOpenFile(String path, long length) throws Exception {
        if (folder != null) folder.check(path);
        file = new RandomAccessFile(path, "rw");
        try {
            file.setLength(length);
            channel = file.getChannel();
            return channel;
        } catch (IOException e) {
            file.close();
            throw e;
        }
    }

    @Override
    protected void closeFile() throws Exception {
        channel.close();
        file.close();
    }

    @Override
    protected boolean setFileLastModified(String path, long time) throws Exception {
        if (folder != null) folder.check(path);
        return new File(path).setLastModified(time);
    }

    private void mkdirOrThrow(File file) throws IOException {
        if (file.exists()) {
            //如果存在且是一个文件则删除再创建成文件夹
            if (file.isFile()) {
                if (file.delete()) {
                    if (!file.mkdirs()) {
                        throw new IOException("cannot mkdirs " + file);
                    }
                } else {
                    throw new IOException("cannot delete file " + file);
                }
            }
        } else {
            if (!file.mkdirs()) {
                throw new IOException("cannot mkdirs " + file);
            }
        }
    }
}

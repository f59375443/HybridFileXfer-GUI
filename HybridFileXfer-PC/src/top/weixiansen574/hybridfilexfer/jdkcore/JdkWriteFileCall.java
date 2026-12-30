package top.weixiansen574.hybridfilexfer.jdkcore;

import top.weixiansen574.hybridfilexfer.core.WriteFileCall;
import top.weixiansen574.hybridfilexfer.core.FileBlock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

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

    private Path checked(String path) throws IOException {
        return folder == null ? Paths.get(path).toAbsolutePath() : folder.check(path);
    }

    @Override protected String destinationFor(FileBlock block) throws IOException {
        Path target = checked(block.path);
        return Files.createTempFile(target.getParent(), ".hfx-", ".part").toString();
    }

    @Override protected void finishFile(String destination, String requested) throws IOException {
        SharedFolder.publish(checked(destination), checked(requested));
    }

    @Override
    protected void createParentDirIfNotExists(String path) throws Exception {
        Path target = checked(path);
        if (target.getParent() == null || (folder != null && target.equals(folder.root))) {
            throw new IOException("不能覆盖共享目录");
        }
        Files.createDirectories(target.getParent());
    }

    @Override
    protected void tryMkdirs(String path) throws Exception {
        Files.createDirectories(checked(path));
    }

    @Override protected boolean directoryExists(String path) throws IOException {
        return Files.exists(checked(path));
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

}

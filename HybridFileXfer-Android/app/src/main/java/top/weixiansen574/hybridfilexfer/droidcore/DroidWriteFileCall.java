package top.weixiansen574.hybridfilexfer.droidcore;

import android.os.ParcelFileDescriptor;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.concurrent.LinkedBlockingDeque;

import top.weixiansen574.hybridfilexfer.aidl.IIOService;
import top.weixiansen574.hybridfilexfer.core.FileBlock;
import top.weixiansen574.hybridfilexfer.core.WriteFileCall;

public class DroidWriteFileCall extends WriteFileCall {
    private final IIOService ioService;
    private final String root;
    private FileOutputStream stream;

    public DroidWriteFileCall(LinkedBlockingDeque<ByteBuffer> buffers, int dequeCount,
                              IIOService ioService, String root) {
        super(buffers, dequeCount);
        this.ioService = ioService;
        this.root = root;
    }

    @Override
    protected String destinationFor(FileBlock block) throws Exception {
        return ioService.prepareIncomingFile(root, block.path);
    }

    @Override
    protected void finishFile(String destination, String requested) throws Exception {
        String error = ioService.finishIncomingFile(root, destination, requested);
        if (error != null) throw new IOException(error);
    }

    @Override
    protected boolean directoryExists(String path) throws Exception {
        return ioService.fileExists(path);
    }

    @Override
    protected void tryMkdirs(String path) throws Exception {
        String error = ioService.tryMkdirs(root, path);
        if (error != null) throw new IOException(error);
    }

    @Override
    protected FileChannel createAndOpenFile(String path, long length) throws Exception {
        ParcelFileDescriptor descriptor = ioService.createAndOpenWriteableFile(path, length);
        if (descriptor == null) throw new IOException("Cannot open temporary file: " + path);
        stream = new ParcelFileDescriptor.AutoCloseOutputStream(descriptor);
        return stream.getChannel();
    }

    @Override protected void closeFile() throws Exception {
        stream.close();
    }

    @Override protected boolean setFileLastModified(String path, long time) throws Exception {
        return ioService.setFileLastModified(root, path, time);
    }
}

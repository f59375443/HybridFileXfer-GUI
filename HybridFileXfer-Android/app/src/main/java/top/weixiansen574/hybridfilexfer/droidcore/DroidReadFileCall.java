package top.weixiansen574.hybridfilexfer.droidcore;

import android.os.ParcelFileDescriptor;

import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.List;
import java.util.concurrent.LinkedBlockingDeque;

import top.weixiansen574.hybridfilexfer.aidl.IIOService;
import top.weixiansen574.hybridfilexfer.core.ReadFileCall;
import top.weixiansen574.hybridfilexfer.core.bean.Directory;
import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;

public class DroidReadFileCall extends ReadFileCall {
    private final IIOService ioService;
    private final String share;

    private FileInputStream fileInputStream;

    public DroidReadFileCall(IIOService ioService,LinkedBlockingDeque<ByteBuffer> buffers, List<RemoteFile> files, Directory localDir, Directory remoteDir, int operateThreadCount) {
        this(ioService, buffers, files, localDir, remoteDir, operateThreadCount, null);
    }

    public DroidReadFileCall(IIOService ioService, LinkedBlockingDeque<ByteBuffer> buffers, List<RemoteFile> files,
                             Directory localDir, Directory remoteDir, int operateThreadCount, String share) {
        super(buffers, files, localDir, remoteDir, operateThreadCount);
        this.share = share;
        this.ioService = ioService;
    }

    @Override
    protected boolean fileExists(String path) throws Exception {
        return ioService.fileExists(path);
    }

    @Override
    protected List<RemoteFile> listFiles(String path) throws Exception {
        if (share != null && !ioService.isSharedPath(share, path, true)) return null;
        return HFXServer.listLocalFiles(ioService,path);
    }

    @Override
    protected FileChannel openFile(String path) throws Exception {
        if (share != null && !ioService.isSharedPath(share, path, false)) throw new FileNotFoundException(path);
        ParcelFileDescriptor pfd = ioService.openReadableFile(path);
        if (pfd == null) throw new FileNotFoundException(path);
        fileInputStream = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
        return fileInputStream.getChannel();
    }

    @Override
    protected void closeFile() throws Exception {
        fileInputStream.close();
    }

}

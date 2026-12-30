package top.weixiansen574.hybridfilexfer;

import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

import top.weixiansen574.hybridfilexfer.aidl.IFileListCallback;
import top.weixiansen574.hybridfilexfer.aidl.IIOService;
import top.weixiansen574.hybridfilexfer.aidl.ParcelableRemoteFile;

public class IOServiceImpl extends IIOService.Stub {
    // Leave room for the interface token, list header and Binder framing.
    static final int LIST_PAYLOAD_BYTES = 60 * 1024;

    public void destroy(){
        System.exit(0);
    }

    public ParcelFileDescriptor createAndOpenWriteableFile(String path,long length){
        try {
            File file = new File(path);
            try (RandomAccessFile writable = new RandomAccessFile(file, "rw")) {
                writable.setLength(length);
            }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_WRITE_ONLY);
        } catch (IOException e) {
            e.printStackTrace();
            return null;
        }
    }

    public ParcelFileDescriptor openReadableFile(String path){
        try {
            return ParcelFileDescriptor.open(new File(path),ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (FileNotFoundException e) {
            e.printStackTrace();
            return null;
        }
    }

    @Override
    public boolean listFiles(String path, IFileListCallback receiver) throws RemoteException {
        File[] files = new File(path).listFiles();
        if (files == null) return false;

        // Measure the actual parcelable, including the full path and typed-list presence flag.
        // Each request owns its list. There are no IDs to leak after a failed Binder call.
        List<ParcelableRemoteFile> batch = new ArrayList<>();
        Parcel scratch = Parcel.obtain();
        try {
            int bytes = 0;
            for (File file : files) {
                ParcelableRemoteFile item = new ParcelableRemoteFile(file);
                scratch.setDataPosition(0);
                scratch.writeTypedObject(item, 0);
                int encoded = scratch.dataPosition();
                if (encoded > LIST_PAYLOAD_BYTES) throw new RemoteException("File entry too large");
                if (bytes + encoded > LIST_PAYLOAD_BYTES) {
                    receiver.onFiles(batch);
                    batch.clear();
                    bytes = 0;
                }
                batch.add(item);
                bytes += encoded;
            }
            if (!batch.isEmpty()) receiver.onFiles(batch);
            return true;
        } finally {
            scratch.recycle();
        }
    }

    @Override
    public ParcelableRemoteFile sharedFileInfo(String root, String path) {
        if (!isSharedPath(root, path, true)) return null;
        File file = new File(path);
        return file.exists() ? new ParcelableRemoteFile(file) : null;
    }

    public boolean setFileLastModified(String root, String path, long time) {
        try {
            return time >= 0 && new IncomingFiles(root).checked(path).setLastModified(time);
        } catch (IOException e) {
            return false;
        }
    }

    public boolean isSharedPath(String root, String path, boolean allowRoot) {
        try {
            File directory = new File(root).getCanonicalFile();
            if (!directory.isDirectory()) return false;
            if (allowRoot && new File(path).getCanonicalFile().equals(directory)) return true;
            new IncomingFiles(root).checked(path);
            return true;
        } catch (IOException | SecurityException e) {
            return false;
        }
    }

    public boolean deleteFile(String path){
        File file = new File(path);
        if (!file.exists()) {
            System.out.println("文件或目录不存在: " + path);
            return false;
        }

        // 如果是目录，递归删除
        if (file.isDirectory()) {
            try {
                File parent = file.getParentFile();
                if (parent == null || !file.getCanonicalFile().equals(
                        new File(parent.getCanonicalFile(), file.getName()))) return false;
            } catch (IOException e) {
                return false;
            }
            File[] files = file.listFiles();
            if (files != null) { // 检查是否为空
                for (File subFile : files) {
                    deleteFile(subFile.getAbsolutePath());
                }
            }
        }

        // 删除文件或空目录
        return file.delete();
    }

    public boolean appendAndMkdirs(String parent, String child){
        return new File(parent,child).mkdirs();
    }

    public boolean mkdirs(String path){
        return new File(path).mkdirs();
    }

    public boolean fileExists(String path){
        return new File(path).exists();
    }

    public boolean isFile(String path){
        return new File(path).isFile();
    }

    public String getFileParent(String path){
        return new File(path).getParent();
    }

    public String prepareIncomingFile(String root, String path) {
        try {
            return new IncomingFiles(root).prepare(path).getPath();
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    public String tryMkdirs(String root, String path) {
        try {
            new IncomingFiles(root).mkdirs(path);
            return null;
        } catch (IOException e) {
            return e.toString();
        }
    }

    public String finishIncomingFile(String root, String temporary, String requested) {
        try {
            new IncomingFiles(root).finish(temporary, requested);
            return null;
        } catch (IOException e) {
            return e.toString();
        }
    }
}

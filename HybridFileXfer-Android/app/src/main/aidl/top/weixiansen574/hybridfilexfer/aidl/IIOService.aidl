// IIOService.aidl
package top.weixiansen574.hybridfilexfer.aidl;

import top.weixiansen574.hybridfilexfer.aidl.ParcelableRemoteFile;
import top.weixiansen574.hybridfilexfer.aidl.IFileListCallback;

interface IIOService {
    ParcelFileDescriptor createAndOpenWriteableFile(String path, long length) = 1;
    String prepareIncomingFile(String root, String path) = 12;
    String finishIncomingFile(String root, String temporary, String requested) = 14;
    boolean setFileLastModified(String root, String path, long time) = 5;
    ParcelFileDescriptor openReadableFile(String path) = 2;
    String tryMkdirs(String root, String path) = 13;
    boolean listFiles(String path, IFileListCallback receiver) = 16;
    ParcelableRemoteFile sharedFileInfo(String root, String path) = 17;
    boolean deleteFile(String path) = 6;
    boolean fileExists(String path) = 7;
    boolean appendAndMkdirs(String parent, String child) = 8;
    boolean mkdirs(String path) = 9;
    boolean isFile(String path) = 10;
    String getFileParent(String path) = 11;
    boolean isSharedPath(String root, String path, boolean allowRoot) = 15;
    void destroy() = 16777114;
}

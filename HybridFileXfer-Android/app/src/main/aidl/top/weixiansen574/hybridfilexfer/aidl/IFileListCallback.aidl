package top.weixiansen574.hybridfilexfer.aidl;

import top.weixiansen574.hybridfilexfer.aidl.ParcelableRemoteFile;

// Synchronous: only one batch per request can be in flight.
interface IFileListCallback {
    void onFiles(in List<ParcelableRemoteFile> files);
}

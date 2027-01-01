package top.weixiansen574.hybridfilexfer.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;

import top.weixiansen574.hybridfilexfer.core.bean.Directory;
import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;
import top.weixiansen574.hybridfilexfer.core.callback.TransferFileCallback;
import top.weixiansen574.nio.DataByteChannel;

public abstract class HFXService {
    public static final String CLIENT_HEADER = "HFXC";
    public static final int VERSION_CODE = SessionAuth.VERSION;
    // Protocol 300 already carries a UTF error message on failure. Keep the same framing.
    private static final String CHANNEL_ERROR = "Transfer channel interrupted: ";
    protected final LinkedBlockingDeque<ByteBuffer> buffers = new LinkedBlockingDeque<>();
    protected volatile DataByteChannel ctChannel;
    protected volatile List<TransferConnection> connections;
    // File readers can be waiting on an empty buffer pool when the phone disconnects.
    private final ExecutorService workers = Executors.newCachedThreadPool();
    private SpeedMonitorThread monitor;

    // A user can stop just after sending a request but before its workers are queued.
    // Use the same lock as stopWorkers so no submission can race shutdownNow.
    private Future<Void> submitWorker(Callable<Void> task) throws IOException {
        synchronized (workers) {
            if (workers.isShutdown()) throw new java.nio.channels.ClosedChannelException();
            return workers.submit(task);
        }
    }

    private void startMonitor(TransferFileCallback callback) throws IOException {
        synchronized (workers) {
            if (workers.isShutdown()) throw new IOException("Session closed");
            monitor = new SpeedMonitorThread(connections, callback);
            monitor.start();
        }
    }

    protected void stopWorkers() {
        synchronized (workers) {
            if (monitor != null) monitor.cancel();
            workers.shutdownNow();
        }
    }

    // Only on a background thread, after closing sockets. JNI memory must outlive the workers.
    protected void awaitWorkers() {
        boolean interrupted = false;
        while (!workers.isTerminated()) {
            try {
                workers.awaitTermination(1, TimeUnit.DAYS);
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    protected boolean sendFiles(List<RemoteFile> fileList,Directory localDir, Directory remoteDir, TransferFileCallback callback) throws IOException {
        ReadFileCall readFileCall = createReadFileCall(buffers, fileList, localDir, remoteDir, connections.size());
        Future<Void> readFileTask = submitWorker(readFileCall);
        startMonitor(callback);
        long startTime = System.currentTimeMillis();
        List<Future<Void>> transferTasks = new ArrayList<>(connections.size());
        for (TransferConnection connection : connections) {
            transferTasks.add(submitWorker(new SendFileCall(readFileCall, connection, callback)));
        }

        //其中一条通道断掉，可能控制器通道也一起跟着断了
        boolean complete;
        try {
            //等待客户端接收成功或者写入到硬盘时发生IO错误
            complete = ctChannel.readBoolean();
        } catch (IOException e) {
            monitor.cancel();
            callback.onIncomplete();
            return false;
        }
        monitor.cancel();

        if (!complete) {
            String errMsg = ctChannel.readUTF();
            // Older peers sent a bare EOFException on a dropped data socket.
            boolean interrupted = errMsg.startsWith(CHANNEL_ERROR) || errMsg.equals("java.io.EOFException")
                    || errMsg.startsWith("java.net.SocketException:");
            if (interrupted) callback.onIncomplete();
            else callback.onWriteFileError(errMsg);
            readFileCall.shutdownByRemoteError(interrupted);
            readFileTask.cancel(true);
            return false;
        }

        for (Future<Void> transferTask : transferTasks) {
            try {
                transferTask.get();
            } catch (ExecutionException | InterruptedException e) {
                callback.onIncomplete();
                return false;
            }
        }

        long totalUploadTraffic = 0;
        for (TransferConnection connection : connections) {
            totalUploadTraffic += connection.resetTotalTrafficInfo().uploadTraffic;
        }

        try {
            readFileTask.get();
            ctChannel.writeBoolean(true);
        } catch (ExecutionException | InterruptedException e) {
            Throwable cause = e.getCause();
            String ex = cause != null ? cause.toString() : e.toString();
            ctChannel.writeBoolean(false);
            ctChannel.writeUTF(ex);
            callback.onReadFileError(ex);
            return true;
        }

        callback.onComplete(true,totalUploadTraffic, System.currentTimeMillis() - startTime);
        return true;
    }

    protected boolean receiveFiles(TransferFileCallback callback) throws IOException {
        WriteFileCall writeFileCall = createWriteFileCall(buffers, connections.size());
        long startTime = System.currentTimeMillis();

        startMonitor(callback);
        List<Future<Void>> transferTasks = new ArrayList<>(connections.size());
        for (int i = 0; i < connections.size(); i++) {
            transferTasks.add(submitWorker(new ReceiveFileCall(i, connections.get(i), writeFileCall, callback)));
        }
        Future<Void> writeFileTask = submitWorker(writeFileCall);
        try {
            writeFileTask.get();
        } catch (InterruptedException e) {
            monitor.cancel();
            Thread.currentThread().interrupt();
            callback.onIncomplete();
            return false;
        } catch (ExecutionException e) {
            monitor.cancel();
            Throwable cause = e.getCause();
            boolean interrupted = writeFileCall.isChannelFailure(cause);
            if (interrupted) callback.onIncomplete();
            ctChannel.writeBoolean(false);
            String ex = cause != null ? cause.toString() : e.toString();
            ctChannel.writeUTF(interrupted ? CHANNEL_ERROR + ex : ex);
            if (!interrupted) callback.onWriteFileError(ex);
            return false;
        }

        for (Future<Void> task : transferTasks) {
            try {
                task.get();
            } catch (InterruptedException | ExecutionException e) {
                monitor.cancel();
                //此时没有连同控制器通道一起断掉，要通知对方，写线程没问题（对方的传输线程通道已出问题）
                ctChannel.writeBoolean(true);
                callback.onIncomplete();
                return false;
            }
        }
        monitor.cancel();
        ctChannel.writeBoolean(true);
        if (ctChannel.readBoolean()) {
            long totalDownloadTraffic = 0;
            for (TransferConnection connection : connections) {
                totalDownloadTraffic += connection.resetTotalTrafficInfo().downloadTraffic;
            }
            callback.onComplete(false,totalDownloadTraffic, System.currentTimeMillis() - startTime);
        } else {
            callback.onReadFileError(ctChannel.readUTF());
        }
        return true;
    }

    protected abstract WriteFileCall createWriteFileCall(LinkedBlockingDeque<ByteBuffer> buffers, int dequeCount);

    protected abstract ReadFileCall createReadFileCall(LinkedBlockingDeque<ByteBuffer> buffers, List<RemoteFile> files, Directory localDir, Directory remoteDir, int operateThreadCount);

}

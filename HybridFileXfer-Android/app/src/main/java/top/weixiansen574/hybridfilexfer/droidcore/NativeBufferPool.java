package top.weixiansen574.hybridfilexfer.droidcore;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import top.weixiansen574.hybridfilexfer.NativeMemory;

/** A buffer in flight is absent from the free queue. Own each allocation separately. */
class NativeBufferPool {
    private final List<ByteBuffer> allocated = new ArrayList<>();
    private boolean closed;

    ByteBuffer allocateNative(int size) { return NativeMemory.allocateLargeBuffer(size); }
    void releaseNative(ByteBuffer buffer) { NativeMemory.freeBuffer(buffer); }

    synchronized ByteBuffer allocate(int size) {
        if (closed) return null;
        ByteBuffer buffer = allocateNative(size);
        if (buffer != null) {
            try {
                allocated.add(buffer);
            } catch (OutOfMemoryError error) {
                releaseNative(buffer);
                throw error;
            }
        }
        return buffer;
    }

    /** Must be called after all transfer workers have exited. */
    synchronized void close() {
        closed = true;
        for (ByteBuffer buffer : allocated) releaseNative(buffer);
        allocated.clear();
    }
}

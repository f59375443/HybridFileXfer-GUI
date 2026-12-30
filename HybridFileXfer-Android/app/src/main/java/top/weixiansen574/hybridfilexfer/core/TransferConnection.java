package top.weixiansen574.hybridfilexfer.core;

import java.io.IOException;
import java.net.InetAddress;
import java.util.Collections;
import java.util.List;

import top.weixiansen574.hybridfilexfer.core.bean.TrafficInfo;
import top.weixiansen574.nio.DataByteChannel;

public class TransferConnection {
    public final String iName;
    private TrafficInfo currentTraffic;
    private TrafficInfo totalTraffic;
    public final DataByteChannel channel;

    // Keep wire names intact (especially USB_ADB). Only the local UI and traffic
    // callbacks need a distinct key for each address of a multi-address interface.
    public static String label(List<String> names, String name, InetAddress address) {
        return Collections.frequency(names, name) > 1 ? name + " · " + address.getHostAddress() : name;
    }

    public TransferConnection(String iName, DataByteChannel channel) throws IOException {
        this.iName = iName;
        this.channel = channel;
        currentTraffic = new TrafficInfo();
        totalTraffic = new TrafficInfo();
    }

    public synchronized void addUploadedBytes(long byteCount) {
        currentTraffic.uploadTraffic += byteCount;
        totalTraffic.uploadTraffic += byteCount;
    }

    public synchronized void addDownloadedBytes(long byteCount) {
        currentTraffic.downloadTraffic += byteCount;
        totalTraffic.downloadTraffic += byteCount;
    }

    public synchronized TrafficInfo resetCurrentTrafficInfo() {
        TrafficInfo info = currentTraffic;
        currentTraffic = new TrafficInfo(iName);
        return info;
    }

    public synchronized TrafficInfo resetTotalTrafficInfo() {
        TrafficInfo info = totalTraffic;
        totalTraffic = new TrafficInfo(iName);
        return info;
    }

    public synchronized TrafficInfo getTotalTraffic(){
        return totalTraffic;
    }

    public void close() throws IOException {
        channel.close();
    }
}


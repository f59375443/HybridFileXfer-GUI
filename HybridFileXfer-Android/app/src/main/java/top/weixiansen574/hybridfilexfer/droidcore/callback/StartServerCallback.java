package top.weixiansen574.hybridfilexfer.droidcore.callback;

import top.weixiansen574.async.BackstageTask;
import top.weixiansen574.hybridfilexfer.core.bean.ServerNetInterface;

public interface StartServerCallback extends BackstageTask.BaseEventHandler {
    void onBindFailed(int port);
    void onStatedServer();
    void onAccepted(ServerNetInterface network);
    void onAcceptFailed(String name);
    void onPcOOM();
    void onMeOOM(int created, int localBufferCount);
    void onConnectSuccess();
}

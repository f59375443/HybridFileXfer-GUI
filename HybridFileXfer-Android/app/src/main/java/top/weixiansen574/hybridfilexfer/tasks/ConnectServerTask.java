package top.weixiansen574.hybridfilexfer.tasks;

import top.weixiansen574.async.BackstageTask;
import java.util.Timer;
import java.util.TimerTask;
import top.weixiansen574.hybridfilexfer.core.callback.ConnectServerCallback;
import top.weixiansen574.hybridfilexfer.droidcore.DroidHFXClient;

public class ConnectServerTask extends BackstageTask<ConnectServerTask.Callback> {
    private final DroidHFXClient client;
    public ConnectServerTask(Callback uiHandler, DroidHFXClient client) {
        super(uiHandler);
        this.client = client;
    }

    @Override
    protected void onStart(Callback callback) throws Throwable {
        Timer timer = new Timer("HFX-client-handshake", true);
        try {
            timer.schedule(new TimerTask() {
                @Override public void run() { client.close(); }
            }, 30000);
            if (!client.connect(callback)) client.close();
        } finally {
            timer.cancel();
        }
    }

    @Override
    protected void onError(Throwable th) {
        client.close();
    }

    public interface Callback extends ConnectServerCallback,BackstageTask.BaseEventHandler{
    }
}

package top.weixiansen574.hybridfilexfer;

import androidx.appcompat.app.AppCompatActivity;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.IBinder;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.EditText;
import android.view.WindowManager;
import android.text.InputType;
import android.text.InputFilter;
import top.weixiansen574.hybridfilexfer.core.SessionAuth;
import android.widget.TextView;
import android.widget.Toast;

import java.net.InetAddress;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import rikka.shizuku.Shizuku;
import top.weixiansen574.hybridfilexfer.aidl.IIOService;
import top.weixiansen574.hybridfilexfer.core.Utils;
import top.weixiansen574.hybridfilexfer.core.bean.TrafficInfo;
import top.weixiansen574.hybridfilexfer.core.callback.TransferFileCallback;
import top.weixiansen574.hybridfilexfer.droidcore.DroidHFXClient;
import top.weixiansen574.hybridfilexfer.tasks.ClientTask;
import top.weixiansen574.hybridfilexfer.tasks.ConnectServerTask;

public class ClientActivity extends AppCompatActivity implements ServiceConnection {
    Activity context;
    boolean isShizuku = false;
    private boolean bound;
    int ioMode;
    String controllerIp;
    String homeDir;
    ProgressDialog progressDialog;
    private AlertDialog pairing;
    private char[] code;
    DroidHFXClient client;
    IIOService iioService;
    TextView txvState;
    TextView txvUploadSpeed, txvDownloadSpeed;
    LinearLayout lConnections;
    private final Map<String, Holder> holderMap = new HashMap<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_client);
        context = this;
        Intent intent = getIntent();
        Bundle extras = intent.getExtras();
        if (extras == null) {
            Toast.makeText(context, "need launch extras", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }


        ioMode = extras.getInt("io_mode");
        isShizuku = ioMode != 0;
        controllerIp = extras.getString("controller_ip");
        homeDir = extras.getString("home_dir");

        progressDialog = new ProgressDialog(context);
        progressDialog.setCancelable(false);
        progressDialog.setTitle(getString(R.string.connecting));
        progressDialog.setMessage(getString(R.string.starting_io_service));

        txvState = findViewById(R.id.state);
        txvUploadSpeed = findViewById(R.id.upload_speed);
        txvDownloadSpeed = findViewById(R.id.download_speed);
        lConnections = findViewById(R.id.connections);

        requestPairingCode();
    }

    // Request the code here rather than putting it in the launch intent or settings.
    private void requestPairingCode() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(SessionAuth.PIN_LENGTH)});
        input.setHint(R.string.pairing_hint);
        input.setContentDescription(getString(R.string.pairing_hint));
        input.setSaveEnabled(false);
        if (android.os.Build.VERSION.SDK_INT >= 26) input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        pairing = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.pairing_enter, controllerIp))
                .setView(input)
                .setNegativeButton(R.string.cancel, (dialog, which) -> finish())
                .setOnCancelListener(dialog -> finish())
                .setPositiveButton(R.string.ok, null).create();
        pairing.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        pairing.show();
        pairing.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            char[] entry = new char[input.length()];
            input.getText().getChars(0, entry.length, entry, 0);
            if (!SessionAuth.valid(entry)) {
                SessionAuth.erase(entry);
                input.setError(getString(R.string.pairing_hint));
                return;
            }
            code = entry;
            input.getText().clear();
            pairing.dismiss();
            pairing = null;
            progressDialog.show();
            bindAndStartService();
        });
    }

    private void bindAndStartService() {
        try {
            if (isShizuku) {
                Shizuku.bindUserService(IOService.getUserServiceArgs(context), this);
                bound = true;
            } else {
                bound = bindService(new Intent(context, IOService.class), this, Service.BIND_AUTO_CREATE);
                if (!bound) onServiceDisconnected(null);
            }
        } catch (RuntimeException e) {
            onServiceDisconnected(null);
        }
    }

    private void unbindService() {
        if (!bound) return;
        bound = false;
        try {
            if (isShizuku) Shizuku.unbindUserService(IOService.getUserServiceArgs(context), this, true);
            else unbindService(this);
        } catch (IllegalStateException | IllegalArgumentException | SecurityException ignored) {
            // The service may already have stopped.
        }
    }

    @Override
    public void onServiceConnected(ComponentName name, IBinder service) {
        if (isFinishing() || isDestroyed() || client != null) return;
        iioService = IIOService.Stub.asInterface(service);
        progressDialog.setMessage(getString(R.string.connecting_server));
        client = new DroidHFXClient(controllerIp, 5740, homeDir, iioService, context);
        client.pairWith(code);
        code = null;
        new ConnectServerTask(new ConnectServerTask.Callback() {
            @Override
            public void onConnectSuccess(List<String> channelNames) {
                if (isFinishing() || isDestroyed()) return;
                Config.getInstance(context).setConnectServerControllerIp(controllerIp);
                txvState.setText(R.string.waiting_for_tasks);
                Toast.makeText(context, R.string.connection_successful, Toast.LENGTH_SHORT).show();
                progressDialog.dismiss();
                LayoutInflater inflater = LayoutInflater.from(context);
                for (String channelName : channelNames) {
                    View itemView = inflater.inflate(R.layout.item_net_interface_status, lConnections, false);
                    Holder holder = new Holder(itemView);
                    NetCardIcon.setChannel(holder.channelName, channelName);
                    lConnections.addView(itemView);
                    holderMap.put(channelName, holder);
                }
                start();
            }

            @Override
            public void onConnectingControlChannel(String address, int port) {
                progressDialog.setMessage(getString(R.string.connecting_controller,address));
            }

            @Override
            public void onVersionMismatch(int localVersion, int remoteVersion) {
                progressDialog.dismiss();
                dialogErrorMessage(getString(R.string.connection_failed),
                        remoteVersion == 300 ? getString(R.string.pairing_required)
                                : getString(R.string.Inconsistent_protocol_versions,localVersion,remoteVersion));
            }

            @Override
            public void onConnectControlFailed() {
                progressDialog.dismiss();
                dialogErrorMessage(getString(R.string.connection_failed),
                        getString(R.string.control_channel_connection_failed));
            }

            @Override
            public void onConnectingTransferChannel(String name, InetAddress inetAddress, InetAddress bindAddress) {
                progressDialog.setMessage(getString(R.string.connecting_transfer_channel,
                        name, inetAddress.getHostAddress(), bindAddress == null ?
                        "null" : bindAddress.getHostAddress()));
            }

            @Override
            public void onTransferChannelSkipped(String name, InetAddress address, Exception reason) {
                if (!isFinishing() && !isDestroyed()) {
                    progressDialog.setMessage(getString(R.string.skipped_track, name));
                }
            }

            @Override
            public void onConnectTransferChannelFailed(String name, InetAddress inetAddress, Exception e) {
                progressDialog.dismiss();
                dialogErrorMessage(getString(R.string.connection_failed),
                        String.format(getString(R.string.transfer_channel_connection_failed),
                        name, inetAddress.getHostAddress(), e));
            }

            @Override
            public void onOOM(int createdBuffers, int requiredBuffers, long maxMemoryMB, String osArch) {
                progressDialog.dismiss();
                dialogErrorMessage(getString(R.string.c_oom_title),
                        getString(R.string.failed_to_create_buffer_block,
                                createdBuffers,requiredBuffers,maxMemoryMB));
            }

            @Override
            public void onRemoteOOM() {
                progressDialog.dismiss();
                dialogErrorMessage(getString(R.string.c_remote_oom_title), getString(R.string.c_remote_oom_message));
            }

            @Override
            public void onError(Throwable th) {
                progressDialog.dismiss();
                dialogErrorMessage(getString(R.string.lian_jie_shi_fa_sheng_cuo_wu),
                        th instanceof SessionAuth.Rejected ? getString(R.string.pairing_failed) : th.toString());
            }
        }, client).execute();
    }

    @Override
    public void onServiceDisconnected(ComponentName name) {
        if (isFinishing() || isDestroyed()) return;
        progressDialog.dismiss();
        Toast.makeText(context, R.string.bind_failed, Toast.LENGTH_LONG).show();
        finish();
    }

    @Override public void onNullBinding(ComponentName name) { onServiceDisconnected(name); }
    @Override public void onBindingDied(ComponentName name) { onServiceDisconnected(name); }

    private void start() {
        ClientTask.Callback callback = new ClientTask.Callback() {
            @Override
            public void onReceiving() {
                txvState.setText(R.string.zheng_zai_jie_shou_wen_jian);
            }

            @Override
            public void onSending() {
                txvState.setText(R.string.zheng_zai_fa_song_wen_jian);
            }

            @Override
            public void onExit() {
                Toast.makeText(context, R.string.lian_jie_yi_guan_bi, Toast.LENGTH_SHORT).show();
                finish();
            }

            @Override
            public void onFileUploading(String iName, String path, long targetSize, long totalSize) {
                showEvent(iName, String.format("▲ [%s/%s] %s",
                        Utils.formatFileSize(targetSize),
                        Utils.formatFileSize(totalSize),
                        path));
            }

            @Override
            public void onFileDownloading(String iName, String path, long targetSize, long totalSize) {
                showEvent(iName, String.format("▼ [%s/%s] %s",
                        Utils.formatFileSize(targetSize),
                        Utils.formatFileSize(totalSize),
                        path));
            }

            @Override
            public void onSpeedInfo(List<TrafficInfo> trafficInfoList) {
                long totalUploadSpeed = 0;
                long totalDownloadSpeed = 0;
                for (TrafficInfo trafficInfo : trafficInfoList) {
                    Holder holder = holderMap.get(trafficInfo.iName);
                    if (holder != null) {
                        holder.uploadSpeed.setText(Utils.formatSpeed(trafficInfo.uploadTraffic));
                        holder.downloadSpeed.setText(Utils.formatSpeed(trafficInfo.downloadTraffic));
                        totalUploadSpeed += trafficInfo.uploadTraffic;
                        totalDownloadSpeed += trafficInfo.downloadTraffic;
                    }
                }
                txvUploadSpeed.setText(Utils.formatSpeed(totalUploadSpeed));
                txvDownloadSpeed.setText(Utils.formatSpeed(totalDownloadSpeed));
            }

            @Override
            public void onChannelComplete(String iName, long traffic, long time) {
                showEvent(iName, getString(R.string.transfer_completed,Utils.averageSpeed(traffic, time)));
            }

            @Override
            public void onChannelError(String iName, int errorType, String message) {
                switch (errorType) {
                    case TransferFileCallback.ERROR_TYPE_EXCEPTION:
                        showEvent(iName, message);
                        break;
                    case TransferFileCallback.ERROR_TYPE_INTERRUPT:
                        showEvent(iName, context.getString(R.string.transmission_interrupted));
                        break;
                    case TransferFileCallback.ERROR_TYPE_READ_ERROR:
                        showEvent(iName, getString(R.string.du_qu_wen_jian_shi_chu_cuo));
                        break;
                    case TransferFileCallback.ERROR_TYPE_WRITE_ERROR:
                        showEvent(iName, getString(R.string.xie_ru_wen_jian_shi_chu_cuo));
                        break;
                }
            }

            @Override
            public void onReadFileError(String message) {
                txvState.setText(R.string.du_qu_wen_jian_shi_fa_sheng_cuo_wu);
            }

            @Override
            public void onWriteFileError(String message) {
                dialogErrorMessage(getString(R.string.xie_ru_wen_jian_shi_fa_sheng_cuo_wu), message);
            }

            @SuppressLint("SetTextI18n")
            @Override
            public void onComplete(boolean isUpload, long traffic, long time) {
                txvState.setText((isUpload ? "▲ " : "▼ ") + Utils.averageSpeed(traffic, time) +
                        " · " + Utils.formatTime(Math.max(0, time)) + " · " + Utils.formatFileSize(traffic));
                for (Map.Entry<String, Holder> entry : holderMap.entrySet()) {
                    Holder holder = entry.getValue();
                    holder.downloadSpeed.setText(Utils.formatSpeed(0));
                    holder.uploadSpeed.setText(Utils.formatSpeed(0));
                }
                txvUploadSpeed.setText(R.string.zero_speed);
                txvDownloadSpeed.setText(R.string.zero_speed);
            }

            @Override
            public void onIncomplete() {
                Toast.makeText(context, R.string.chuan_shu_shi_fa_sheng_yi_chang, Toast.LENGTH_LONG).show();
                finish();
            }

            @Override
            public void onError(Throwable th) {
                dialogErrorMessage(getString(R.string.disconnection), th.toString());
            }
        };
        new ClientTask(callback, client).execute();
    }

    private void showEvent(String iName, String event) {
        Objects.requireNonNull(holderMap.get(iName))
                .transferEvent.setText(event);
    }

    private void dialogErrorMessage(String title, String message) {
        if (isFinishing() || isDestroyed()) return;
        new AlertDialog.Builder(context)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(R.string.ok, null)
                .setOnDismissListener(dialog -> {
                    finish();
                }).show();
    }

    @Override
    protected void onDestroy() {
        if (pairing != null) pairing.dismiss();
        SessionAuth.erase(code);
        if (progressDialog != null) progressDialog.dismiss();
        if (client != null) new Thread(client::close, "HFX-client-close").start();
        unbindService();
        super.onDestroy();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            Toast.makeText(this, R.string.need_to_disconnect_on_the_server_side, Toast.LENGTH_SHORT).show();
            return true;

        }
        return false;
    }

    private static class Holder {
        final View itemView;
        TextView channelName, uploadSpeed, downloadSpeed, transferEvent;

        public Holder(View itemView) {
            this.itemView = itemView;
            channelName = itemView.findViewById(R.id.channel_name);
            uploadSpeed = itemView.findViewById(R.id.upload_speed);
            downloadSpeed = itemView.findViewById(R.id.download_speed);
            transferEvent = itemView.findViewById(R.id.txv_transfer_event);
        }
    }

}

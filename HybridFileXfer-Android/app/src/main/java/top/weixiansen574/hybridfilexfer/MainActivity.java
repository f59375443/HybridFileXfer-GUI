package top.weixiansen574.hybridfilexfer;

import android.Manifest;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.Service;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.IBinder;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.Toast;
import android.widget.TextView;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.List;

import rikka.shizuku.Shizuku;
import top.weixiansen574.async.BackstageTask;
import top.weixiansen574.hybridfilexfer.aidl.IIOService;
import top.weixiansen574.hybridfilexfer.core.SessionAuth;
import top.weixiansen574.hybridfilexfer.core.bean.ServerNetInterface;
import top.weixiansen574.hybridfilexfer.droidcore.HFXServer;
import top.weixiansen574.hybridfilexfer.droidcore.DesktopAccess;
import top.weixiansen574.hybridfilexfer.droidcore.StartServerTask;
import top.weixiansen574.hybridfilexfer.droidcore.callback.StartServerCallback;
import top.weixiansen574.hybridfilexfer.listadapter.NetCardsAdapter;

public class MainActivity extends AppCompatActivity implements View.OnClickListener {
    public static final int REQUEST_CODE_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION = 1;
    public static final int REQUEST_CODE_TRANSFER = 2;
    public static final int RESULT_CODE_SERVER_DISCONNECT = 1;
    private NetCardsAdapter netCardsAdapter;
    private Spinner spinnerMode;
    Button startServerBtn;
    Button toTransfer;
    Context context;
    private static final int ACTION_SERVER = 1;
    private static final int ACTION_CLIENT = 2;
    private int pendingAction;
    private Bundle pendingCards;
    private ServiceConnection binding;
    private boolean isShizuku;
    private HFXServer server;
    private DesktopAccess desktop;
    private DesktopShareDialog sharing;
    private boolean foreground;
    private Config config;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        context = this;
        config = Config.getInstance(context);
        startServerBtn = findViewById(R.id.start_server);
        startServerBtn.setOnClickListener(this);
        toTransfer = findViewById(R.id.to_transfer);
        toTransfer.setOnClickListener(this);
        spinnerMode = findViewById(R.id.spinner_mode);
        findViewById(R.id.refresh).setOnClickListener(this);
        findViewById(R.id.select_all_tracks).setOnClickListener(this);
        findViewById(R.id.usb_only).setOnClickListener(this);
        findViewById(R.id.select_lan).setOnClickListener(this);

        RecyclerView recyclerView = findViewById(R.id.rec_view_net_cards);
        LinearLayoutManager layoutManager = new LinearLayoutManager(this);
        layoutManager.setOrientation(RecyclerView.VERTICAL);
        recyclerView.setLayoutManager(layoutManager);

        netCardsAdapter = new NetCardsAdapter(this);
        recyclerView.setAdapter(netCardsAdapter);
        if (savedInstanceState != null) {
            pendingAction = savedInstanceState.getInt("pendingAction");
            pendingCards = savedInstanceState.getBundle("pendingCards");
            Bundle cards = savedInstanceState.getBundle("cards");
            if (cards != null) netCardsAdapter.reload(cards);
        }

        spinnerMode.setSelection(config.getMode());

        spinnerMode.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                config.setMode(position);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {

            }
        });
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("pendingAction", pendingAction);
        outState.putBundle("pendingCards", pendingCards);
        outState.putBundle("cards", netCardsAdapter.snapshot());
    }

    @Override
    public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.start_server) {
            if (binding == null) requestAction(ACTION_SERVER);
            else disconnect(true);
        } else if (id == R.id.to_transfer) {
            if (server != null && HFXServer.instance == server) {
                if (desktop != null && desktop.root() != null) {
                    desktop.revoke(desktop.request());
                    return;
                }
                startActivityForResult(new Intent(context, TransferActivity.class), REQUEST_CODE_TRANSFER);
            }
        } else if (binding == null) {
            if (id == R.id.select_all_tracks) {
                netCardsAdapter.selectAll();
            } else if (id == R.id.usb_only) {
                netCardsAdapter.selectOnly(0);
            } else if (id == R.id.refresh) {
                if (!netCardsAdapter.reload(netCardsAdapter.snapshot())) {
                    Toast.makeText(this, R.string.network_changed, Toast.LENGTH_LONG).show();
                }
            } else if (id == R.id.select_lan) {
                netCardsAdapter.reload(netCardsAdapter.snapshot());
                String[] choices = netCardsAdapter.lanOptions();
                if (choices.length == 0) {
                    Toast.makeText(this, R.string.no_lan, Toast.LENGTH_LONG).show();
                } else if (choices.length == 1) {
                    netCardsAdapter.selectOnly(1);
                } else {
                    new AlertDialog.Builder(this).setTitle(R.string.select_lan)
                            .setItems(choices, (dialog, index) -> netCardsAdapter.selectOnly(index + 1))
                            .setNegativeButton(R.string.cancel, null).show();
                }
            }
        }
    }

    private void startServer() {
        List<ServerNetInterface> selectedInterfaces = netCardsAdapter.getSelectedInterfaces();
        if (selectedInterfaces == null) return;
        if (selectedInterfaces.isEmpty()) {
            Toast.makeText(context, R.string.mei_you_wang_ka_xuan_ze, Toast.LENGTH_SHORT).show();
            return;
        }
        long availableMemoryMB = getAvailableMemoryMB();
        if (config.getLocalBufferCount() > availableMemoryMB) {
            Toast.makeText(context, R.string.shou_ji_ke_yong_nei_cun_bu_zu, Toast.LENGTH_SHORT).show();
            return;
        }

        if (spinnerMode.getSelectedItemPosition() == 0) {
            isShizuku = false;
        } else {
            if (checkShizukuOrReq(spinnerMode.getSelectedItemPosition())) {
                return;
            }
            isShizuku = true;
        }
        if (selectedInterfaces.size() > SessionAuth.MAX_TRACKS) {
            Toast.makeText(this, getString(R.string.too_many_tracks, SessionAuth.MAX_TRACKS), Toast.LENGTH_LONG).show();
        }
        bindAndStartService(selectedInterfaces);
    }

    private void setEditing(boolean enabled) {
        netCardsAdapter.setEnableModify(enabled);
        spinnerMode.setEnabled(enabled);
        findViewById(R.id.select_all_tracks).setEnabled(enabled);
        findViewById(R.id.usb_only).setEnabled(enabled);
        findViewById(R.id.select_lan).setEnabled(enabled);
        findViewById(R.id.refresh).setEnabled(enabled);
    }

    private void bindAndStartService(List<ServerNetInterface> selected) {
        setEditing(false);
        startServerBtn.setText(R.string.ting_zhi_fu_wu);
        binding = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder service) {
                if (binding != this || server != null) return;
                startListening(IIOService.Stub.asInterface(service), selected);
            }

            @Override public void onServiceDisconnected(ComponentName name) {
                if (binding == this) bindingFailed();
            }

            @Override public void onBindingDied(ComponentName name) {
                onServiceDisconnected(name);
            }

            @Override public void onNullBinding(ComponentName name) {
                onServiceDisconnected(name);
            }
        };
        try {
            if (isShizuku) {
                Shizuku.bindUserService(IOService.getUserServiceArgs(context), binding);
            } else if (!bindService(new Intent(context, IOService.class), binding, Service.BIND_AUTO_CREATE)) {
                bindingFailed();
            }
        } catch (RuntimeException e) {
            bindingFailed();
        }
    }

    private void bindingFailed() {
        Toast.makeText(context, R.string.bind_failed, Toast.LENGTH_LONG).show();
        disconnect(false);
    }

    private void unbindService() {
        ServiceConnection previous = binding;
        binding = null;
        if (previous == null) return;
        try {
            if (isShizuku) Shizuku.unbindUserService(IOService.getUserServiceArgs(context), previous, true);
            else unbindService(previous);
        } catch (IllegalArgumentException | IllegalStateException | SecurityException ignored) {
            // The service may already have died, or binding failed before registration.
        }
    }

    void showPairingCode(@Nullable String code) {
        TextView status = findViewById(R.id.pairing_status);
        if (code == null) {
            status.setText(R.string.trusted_tracks);
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            status.setText(getString(R.string.pairing_code, code.substring(0, 4), code.substring(4)));
        }
    }

    private void startListening(IIOService io, List<ServerNetInterface> selected) {
        HFXServer current = new HFXServer(io);
        server = current;
        desktop = current.enableDesktopControl(() -> runOnUiThread(() -> {
            if (server == current) showDesktopAccess();
        }));
        StartServerCallback callback = new StartServerCallback() {
            @Override
            public void onBindFailed(int port) {
                if (server != current) return;
                Toast.makeText(context, getString(R.string.service_start_failed, port), Toast.LENGTH_SHORT).show();
                changeToStartState();
            }

            @Override
            public void onStatedServer() {
                if (server != current) return;
                startServerBtn.setEnabled(true);
                Toast.makeText(context, R.string.fu_wu_yi_qi_dong, Toast.LENGTH_SHORT).show();
                for (ServerNetInterface selectedInterface : selected) {
                    netCardsAdapter.changeItemState(selectedInterface, getString(R.string.deng_dai_lian_jie));
                }
            }

            @Override
            public void onPairingCode(String code) {
                if (server == current) showPairingCode(code);
            }

            @Override
            public void onPairingExpired() {
                if (server != current) return;
                Toast.makeText(context, R.string.pairing_expired, Toast.LENGTH_LONG).show();
                changeToStartState();
            }

            @Override
            public void onAccepted(ServerNetInterface network) {
                if (server != current) return;
                netCardsAdapter.changeItemState(network, getString(R.string.yi_lian_jie));
            }

            @Override
            public void onSkipped(ServerNetInterface network) {
                if (server == current) netCardsAdapter.changeItemState(network, getString(R.string.track_skipped));
            }

            @Override
            public void onAcceptFailed(String name) {
                if (server != current) return;
                Toast.makeText(context, getString(R.string.track_failed, name), Toast.LENGTH_LONG).show();
                changeToStartState();
            }

            @Override
            public void onPcOOM() {
                if (server != current) return;
                Toast.makeText(context, R.string.dui_fang_nei_cun_bu_zu, Toast.LENGTH_LONG).show();
                changeToStartState();
            }

            @Override
            public void onMeOOM(int created, int localBufferCount) {
                if (server != current) return;
                Toast.makeText(context, getString(R.string.buffer_block_creation_failed_toast,
                        created, localBufferCount), Toast.LENGTH_LONG).show();
                changeToStartState();
            }

            @Override
            public void onConnectSuccess() {
                if (server != current) return;
                toTransfer.setEnabled(true);
                HFXServer.instance = current;
                showDesktopAccess();
                startServerBtn.setText(R.string.duan_kai_lian_jie);
            }

            @Override
            public void onError(Throwable th) {
                if (server != current) return;
                if (HFXServer.instance == current) finishActivity(REQUEST_CODE_TRANSFER);
                Toast.makeText(context, th instanceof SessionAuth.Rejected
                        ? R.string.pairing_failed : R.string.service_stopped_retry, Toast.LENGTH_LONG).show();
                changeToStartState();
            }
        };
        new StartServerTask(callback, current, config.getServerPort(), selected,
                config.getLocalBufferCount(), config.getRemoteBufferCount()).execute();
    }

    private boolean hasFileAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return Environment.isExternalStorageManager();
        return ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestAction(int action) {
        if (binding != null) {
            Toast.makeText(this, R.string.qing_xian_ting_zhi_fu_wu_duan, Toast.LENGTH_SHORT).show();
            return;
        }
        if (pendingAction != 0) return;
        pendingAction = action;
        pendingCards = action == ACTION_SERVER ? netCardsAdapter.snapshot() : null;
        if (hasFileAccess()) {
            resumeRequestedAction();
            return;
        }
        Toast.makeText(this, R.string.xu_yao_wen_jian_du_xie_quan_xian, Toast.LENGTH_LONG).show();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    Manifest.permission.READ_EXTERNAL_STORAGE}, REQUEST_CODE_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            return;
        }
        try {
            startActivityForResult(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())), REQUEST_CODE_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            try {
                startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
                        REQUEST_CODE_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            } catch (ActivityNotFoundException | SecurityException noSettings) {
                pendingAction = 0;
                pendingCards = null;
                Toast.makeText(this, R.string.storage_settings_missing, Toast.LENGTH_LONG).show();
            }
        }
    }

    private void resumeRequestedAction() {
        int action = pendingAction;
        Bundle cards = pendingCards;
        pendingAction = 0;
        pendingCards = null;
        if (action == 0 || binding != null || isFinishing() || isDestroyed()) return;
        if (!hasFileAccess()) {
            Toast.makeText(this, R.string.xu_yao_wen_jian_du_xie_quan_xian, Toast.LENGTH_LONG).show();
            return;
        }
        if (action == ACTION_SERVER) {
            if (cards == null || !netCardsAdapter.reload(cards)) {
                Toast.makeText(this, R.string.network_changed, Toast.LENGTH_LONG).show();
                return;
            }
            startServer();
        } else if (action == ACTION_CLIENT) {
            startClient();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQUEST_CODE_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION) resumeRequestedAction();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_CODE_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION) {
            resumeRequestedAction();
        } else if (requestCode == REQUEST_CODE_TRANSFER && resultCode == RESULT_CODE_SERVER_DISCONNECT) {
            disconnect(false);
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.main_menu, menu);
        return super.onCreateOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int itemId = item.getItemId();
        if (itemId == R.id.github) {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setData(Uri.parse("https://github.com/weixiansen574/HybridFileXfer"));
            startActivity(intent);
            return true;
        } else if (itemId == R.id.update) {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setData(Uri.parse("https://github.com/weixiansen574/HybridFileXfer/releases"));
            startActivity(intent);
            return true;
        } else if (itemId == R.id.open_wifi_p2p_settings) {
            try {
                Intent intent = new Intent();
                intent.setClassName("com.android.settings", "com.android.settings.Settings$WifiP2pSettingsActivity");
                startActivity(intent);
            } catch (android.content.ActivityNotFoundException e) {
                Toast.makeText(context, e.getMessage(), Toast.LENGTH_SHORT).show();
            }
            return true;
        } else if (itemId == R.id.buffer_count) {
            View view = View.inflate(context, R.layout.dialog_buffer_settings, null);
            EditText editLocalCount = view.findViewById(R.id.edit_local_buffer_count);
            EditText editRemoteCount = view.findViewById(R.id.edit_remote_buffer_count);
            editLocalCount.setText(String.valueOf(config.getLocalBufferCount()));
            editRemoteCount.setText(String.valueOf(config.getRemoteBufferCount()));
            editLocalCount.setHint(getString(R.string.dang_qian_zui_gao_ke_she_zhi,getAvailableMemoryMB()));

            AlertDialog dialog = new AlertDialog.Builder(context)
                    .setTitle(R.string.she_zhi_huan_chong_qu_kuai_shu)
                    .setView(view)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.ok, null)
                    .create();

            dialog.setOnShowListener(dialogInterface -> {
                Button positiveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                positiveButton.setOnClickListener(v -> {
                    String localCountStr = editLocalCount.getText().toString();
                    String remoteCountStr = editRemoteCount.getText().toString();

                    // 清除之前的错误提示
                    editLocalCount.setError(null);
                    editRemoteCount.setError(null);

                    // 校验是否为空
                    if (localCountStr.isEmpty()) {
                        editLocalCount.setError(getString(R.string.huan_chong_qu_kuai_shu_bu_neng_wei_kong));
                        return;
                    }
                    if (remoteCountStr.isEmpty()) {
                        editRemoteCount.setError(getString(R.string.huan_chong_qu_kuai_shu_bu_neng_wei_kong));
                        return;
                    }

                    int localCount = parseBufferCount(editLocalCount, getAvailableMemoryMB());
                    int remoteCount = parseBufferCount(editRemoteCount, Integer.MAX_VALUE);
                    if (localCount < 0 || remoteCount < 0) return;

                    config.setLocalBufferCount(localCount);
                    config.setRemoteBufferCount(remoteCount);
                    dialog.dismiss();
                });
            });

            dialog.show();
        } else if (itemId == R.id.client) {
            requestAction(ACTION_CLIENT);
        }

        return super.onOptionsItemSelected(item);
    }

    private int parseBufferCount(EditText field, long maximum) {
        try {
            int value = Integer.parseInt(field.getText().toString());
            if (value >= 16 && value <= maximum) return value;
        } catch (NumberFormatException ignored) {
            // Pasted text may exceed the integer range.
        }
        field.setError(maximum < 16 ? getString(R.string.shou_ji_ke_yong_nei_cun_bu_zu)
                : getString(R.string.buffer_range, maximum));
        return -1;
    }

    private void startClient() {
        View view = View.inflate(context, R.layout.dialog_connect_server, null);
        EditText editIp = view.findViewById(R.id.edit_server_controller_ip);
        editIp.setText(config.getConnectServerControllerIp());
        EditText editMainDir = view.findViewById(R.id.edit_home_dir);
        editMainDir.setText(Environment.getExternalStorageDirectory().getAbsolutePath());
        Spinner spinner = view.findViewById(R.id.spinner_mode);
        spinner.setSelection(config.getClientIOMode());
        AlertDialog dialog = new AlertDialog.Builder(context)
                .setView(view)
                .setTitle(R.string.connect_to_server)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.ok, null)
                .show();

        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            String ip = editIp.getText().toString().trim();
            if (TextUtils.isEmpty(ip)) {
                editIp.setError(getString(R.string.please_enter_the_server_ip));
                return;
            }
            if (!new java.io.File(editMainDir.getText().toString()).isAbsolute()) {
                editMainDir.setError(getString(R.string.please_enter_the_home_dir));
                return;
            }
            int mode = spinner.getSelectedItemPosition();
            if (mode != 0) {
                if (checkShizukuOrReq(mode)) {
                    return;
                }
            }
            config.setClientIOMode(mode);
            Intent intent = new Intent(context, ClientActivity.class);
            intent.putExtra("io_mode", spinner.getSelectedItemPosition());
            intent.putExtra("controller_ip", ip);
            intent.putExtra("home_dir", editMainDir.getText().toString());
            startActivity(intent);
            dialog.dismiss();
        });
    }

    public boolean checkShizukuOrReq(int mode) {
        if (!Shizuku.pingBinder()) {
            showInstallShizukuDialog(context);
            return true;
        } else {
            if (Shizuku.checkSelfPermission() != 0) {
                Toast.makeText(context, R.string.wei_shou_quan_sui_ti_shi, Toast.LENGTH_SHORT).show();
                Shizuku.requestPermission(1);
                return true;
            }
        }
        if (mode == 1) {
            if (Shizuku.getUid() != 0) {
                new AlertDialog.Builder(context)
                        .setTitle(R.string.shizuku_startup_method_are_inconsistent_title)
                        .setMessage(R.string.shizuku_startup_method_are_inconsistent_message_root)
                        .setPositiveButton(R.string.ok, null)
                        .show();
                return true;
            }
        } else if (mode == 2) {
            if (Shizuku.getUid() != 2000) {
                new AlertDialog.Builder(context)
                        .setTitle(R.string.shizuku_startup_method_are_inconsistent_title)
                        .setMessage(R.string.shizuku_startup_method_are_inconsistent_message_adb)
                        .setPositiveButton(R.string.ok, null)
                        .show();
                return true;
            }
        }
        return false;
    }

    public void showInstallShizukuDialog(Context context) {
        // 创建对话框
        new AlertDialog.Builder(context)
                .setTitle(R.string.shizuku_not_running)
                .setMessage(R.string.shizuku_not_running_message)
                .setPositiveButton(R.string.open_shizuku, (dialog, which) -> {
                    try {
                        Intent intent = context.getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
                        context.startActivity(intent);
                    } catch (Exception e) {
                        Toast.makeText(context, R.string.please_install_shizuku, Toast.LENGTH_SHORT).show();
                        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/"));
                        context.startActivity(intent);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        showDesktopAccess();
    }

    @Override protected void onPause() {
        foreground = false;
        super.onPause();
    }

    private void showDesktopAccess() {
        if (desktop == null || server == null || HFXServer.instance != server || isFinishing() || isDestroyed()) return;
        // A release and another request may both arrive before the main queue runs.
        if (sharing != null && (!desktop.pending() || !sharing.matches(desktop))) dismissSharing();
        if (foreground && desktop.pending() && sharing == null) {
            sharing = new DesktopShareDialog(this, desktop, this::showDesktopAccess);
        }
        String scope = desktop.root();
        toTransfer.setEnabled(!desktop.pending() && !desktop.transferring());
        if (scope == null) toTransfer.setText(R.string.transfer_files);
        else if (desktop.transferring()) toTransfer.setText(R.string.desktop_busy);
        else toTransfer.setText(getString(desktop.failed() ? R.string.desktop_failed : R.string.desktop_stop, scope));
    }

    private void dismissSharing() {
        if (sharing != null) sharing.dismiss();
        sharing = null;
    }

    private void changeToStartState() {
        showPairingCode(null);
        dismissSharing();
        desktop = null;
        toTransfer.setText(R.string.transfer_files);
        if (HFXServer.instance == server) HFXServer.instance = null;
        server = null;
        unbindService();
        setEditing(true);
        toTransfer.setEnabled(false);
        startServerBtn.setEnabled(true);
        startServerBtn.setText(R.string.qi_dong_fu_wu_qi_bing_deng_dai_lian_jie);
    }

    private void disconnect(boolean toast) {
        showPairingCode(null);
        HFXServer previous = server;
        if (previous == null) {
            changeToStartState();
            return;
        }
        if (HFXServer.instance == previous) HFXServer.instance = null;
        server = null; // Ignore callbacks already queued by the old connection.
        dismissSharing();
        desktop = null;
        startServerBtn.setEnabled(false);
        toTransfer.setEnabled(false);
        previous.disconnect(new BackstageTask.BaseEventHandler() {
            @Override public void onComplete() {
                if (isDestroyed() || isFinishing()) return;
                if (toast) Toast.makeText(context, R.string.fu_wu_yi_guan_bi, Toast.LENGTH_SHORT).show();
                changeToStartState();
            }

            @Override public void onError(Throwable error) {
                onComplete();
            }
        });
    }

    private long getAvailableMemoryMB() {
        ActivityManager activityManager = context.getSystemService(ActivityManager.class);
        ActivityManager.MemoryInfo memoryInfo = new ActivityManager.MemoryInfo();
        activityManager.getMemoryInfo(memoryInfo);

        long totalMemory = memoryInfo.totalMem;

        long availableMemory = memoryInfo.availMem;

        long totalMemoryMB = totalMemory / (1024 * 1024);
        long availableMemoryMB = availableMemory / (1024 * 1024);

        return (long) (availableMemoryMB - (totalMemoryMB * 0.05));
    }

    @Override
    protected void onDestroy() {
        dismissSharing();
        desktop = null;
        HFXServer previous = server;
        server = null;
        if (HFXServer.instance == previous) HFXServer.instance = null;
        if (previous != null) previous.disconnect(new BackstageTask.BaseEventHandler() {});
        unbindService();
        super.onDestroy();
    }
}

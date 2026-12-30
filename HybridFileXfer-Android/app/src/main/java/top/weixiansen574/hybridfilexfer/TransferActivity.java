package top.weixiansen574.hybridfilexfer;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.Animation;
import android.view.animation.AnimationUtils;
import android.view.animation.LayoutAnimationController;
import android.widget.EditText;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.List;
import java.util.Objects;

import top.weixiansen574.hybridfilexfer.core.Utils;
import top.weixiansen574.hybridfilexfer.core.bean.Directory;
import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;
import top.weixiansen574.hybridfilexfer.core.bean.TrafficInfo;
import top.weixiansen574.hybridfilexfer.core.callback.TransferFileCallback;
import top.weixiansen574.hybridfilexfer.droidcore.HFXServer;
import top.weixiansen574.hybridfilexfer.listadapter.BookmarkAdapter;
import top.weixiansen574.hybridfilexfer.listadapter.FileSelectAdapter;
import top.weixiansen574.hybridfilexfer.listadapter.LocalFileSelectAdapter;
import top.weixiansen574.hybridfilexfer.listadapter.RemoteFileSelectAdapter;
import top.weixiansen574.hybridfilexfer.tasks.BTransferFileCallback;
import top.weixiansen574.hybridfilexfer.tasks.SendFilesToRemoteTask;
import top.weixiansen574.hybridfilexfer.tasks.SendFilesToShelfTask;

public class TransferActivity extends AppCompatActivity {
    private boolean isLeftFocus = true;
    private TransferDialogHandler transferHandler;
    private AlertDialog transferConfirmation;
    private Activity context;
    //private HFXServer server;
    private HFXServer server;
    private FileSelectAdapter leftRVAdapter, rightRVAdapter;
    RecyclerView leftList;
    RecyclerView rightList;
    ConstraintLayout shadowGroupLeft;
    ConstraintLayout shadowGroupRight;

    @SuppressLint("ClickableViewAccessibility")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        context = this;
        setContentView(R.layout.activity_transfer);
        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);

        Objects.requireNonNull(getSupportActionBar()).setDisplayHomeAsUpEnabled(true);
        leftList = findViewById(R.id.rv_left_files);
        rightList = findViewById(R.id.rv_right_files);
        shadowGroupLeft = findViewById(R.id.shadow_group_left);
        shadowGroupRight = findViewById(R.id.shadow_group_right);
        shadowGroupLeft.setVisibility(View.INVISIBLE);
        Toolbar leftSelectToolbar = findViewById(R.id.toolbar_select_left);
        Toolbar rightSelectToolbar = findViewById(R.id.toolbar_select_right);

        server = HFXServer.instance;
        if (server == null) {
            Toast.makeText(this, R.string.fu_wu_wei_yun_xing, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        //初始化左边
        LinearLayoutManager layoutManager = new LinearLayoutManager(context);
        layoutManager.setOrientation(RecyclerView.VERTICAL);
        leftList.setLayoutManager(layoutManager);
        OnTouchListener onTouchListener = new OnTouchListener(this, true);
        leftRVAdapter = new LocalFileSelectAdapter(context, findViewById(R.id.loading_left),
                leftList, layoutManager, leftSelectToolbar, onTouchListener, server);
        leftList.setAdapter(leftRVAdapter);
        Animation animation = AnimationUtils.loadAnimation(context, R.anim.list_anim);
        LayoutAnimationController layoutAnimationController = new LayoutAnimationController(animation);
        layoutAnimationController.setOrder(LayoutAnimationController.ORDER_NORMAL);
        layoutAnimationController.setDelay(0.2f);
        leftList.setLayoutAnimation(layoutAnimationController);
        leftList.setOnTouchListener(onTouchListener);

        //初始化右边
        layoutManager = new LinearLayoutManager(context);
        layoutManager.setOrientation(RecyclerView.VERTICAL);
        rightList.setLayoutManager(layoutManager);
        onTouchListener = new OnTouchListener(this, false);
        rightRVAdapter = new RemoteFileSelectAdapter(context, findViewById(R.id.loading_right),
                rightList, layoutManager, rightSelectToolbar, onTouchListener, server);
        rightList.setAdapter(rightRVAdapter);
        animation = AnimationUtils.loadAnimation(context, R.anim.list_anim);
        layoutAnimationController = new LayoutAnimationController(animation);
        layoutAnimationController.setOrder(LayoutAnimationController.ORDER_NORMAL);
        layoutAnimationController.setDelay(0.2f);
        rightList.setLayoutAnimation(layoutAnimationController);
        rightList.setOnTouchListener(onTouchListener);

        leftRVAdapter.setOnToTransferListener((files, dir) -> confirmTransfer(files, dir, true));
        rightRVAdapter.setOnToTransferListener((files, dir) -> confirmTransfer(files, dir, false));
    }

    private boolean ready(FileSelectAdapter target) {
        if (target.isDirectoryReady()) return true;
        Toast.makeText(this, R.string.directory_not_ready, Toast.LENGTH_SHORT).show();
        return false;
    }

    private void confirmTransfer(List<RemoteFile> files, Directory source, boolean upload) {
        FileSelectAdapter target = upload ? rightRVAdapter : leftRVAdapter;
        if (!ready(target)) return;
        // The confirmation and the actual transfer must use the same directory.
        Directory destination = target.getCurrentDirectory();
        String message = getResources().getQuantityString(upload ? R.plurals.chuan_shu_dao_dian_nao_mu_lu
                : R.plurals.chuan_shu_dao_shou_ji_mu_lu, files.size(), files.size(), destination.path);
        if (!upload) message += "\n" + getString(R.string.receive_numbered);
        transferConfirmation = new AlertDialog.Builder(this)
                .setTitle(R.string.que_ren_chuan_shu)
                .setMessage(message)
                .setPositiveButton(R.string.ok, (dialog, which) -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (upload) {
                        leftRVAdapter.cancelSelect();
                        sendFilesToRemote(files, source, destination);
                    } else {
                        rightRVAdapter.cancelSelect();
                        sendFilesToShelf(files, destination, source);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    @Override
    protected void onDestroy() {
        if (leftRVAdapter != null) leftRVAdapter.dispose();
        if (rightRVAdapter != null) rightRVAdapter.dispose();
        if (transferConfirmation != null) transferConfirmation.dismiss();
        if (transferHandler != null) transferHandler.detach();
        super.onDestroy();
    }

    private void sendFilesToRemote(List<RemoteFile> files, Directory localDir, Directory remoteDir) {
        transferHandler = new TransferDialogHandler(context, true, server.getConnectionListINames(), rightRVAdapter);
        new SendFilesToRemoteTask(transferHandler, server, files, localDir, remoteDir).execute();
    }

    private void sendFilesToShelf(List<RemoteFile> selectedItems, Directory localDir, Directory remoteDir) {
        transferHandler = new TransferDialogHandler(context, false, server.getConnectionListINames(), leftRVAdapter);
        new SendFilesToShelfTask(transferHandler, server, selectedItems, localDir, remoteDir).execute();
    }


    public void switchTo(boolean isLeft) {
        if (isLeft) {
            //切换内阴影
            if (!this.isLeftFocus) {
                shadowGroupLeft.setVisibility(View.INVISIBLE);
                shadowGroupRight.setVisibility(View.VISIBLE);
            }
            if (leftRVAdapter.isSelectMode()) {
                leftRVAdapter.fileSelectToolbar.setVisibility(View.VISIBLE);
                rightRVAdapter.fileSelectToolbar.setVisibility(View.INVISIBLE);
            } else {
                leftRVAdapter.fileSelectToolbar.setVisibility(View.INVISIBLE);
                rightRVAdapter.fileSelectToolbar.setVisibility(View.INVISIBLE);
            }
        } else {
            if (isLeftFocus) {
                shadowGroupLeft.setVisibility(View.VISIBLE);
                shadowGroupRight.setVisibility(View.INVISIBLE);
            }
            if (rightRVAdapter.isSelectMode()) {
                rightRVAdapter.fileSelectToolbar.setVisibility(View.VISIBLE);
                leftRVAdapter.fileSelectToolbar.setVisibility(View.INVISIBLE);
            } else {
                leftRVAdapter.fileSelectToolbar.setVisibility(View.INVISIBLE);
                rightRVAdapter.fileSelectToolbar.setVisibility(View.INVISIBLE);
            }
        }
        this.isLeftFocus = isLeft;
    }


    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int id = item.getItemId();
        if (id == android.R.id.home) {
            finish();
            return true;
        } else if (id == R.id.refresh) {
            if (leftRVAdapter == null || rightRVAdapter == null) {
                return true;
            }
            if (isLeftFocus) {
                leftRVAdapter.refresh();
            } else {
                rightRVAdapter.refresh();
            }
            return true;
        } else if (id == R.id.bookmark_list) {
            View dialogView = View.inflate(context, R.layout.dialog_bookmarks, null);
            RecyclerView recyclerView = dialogView.findViewById(R.id.bookmark_list);
            LinearLayoutManager layoutManager = new LinearLayoutManager(context);
            layoutManager.setOrientation(RecyclerView.VERTICAL);
            recyclerView.setLayoutManager(layoutManager);
            AlertDialog.Builder builder = new AlertDialog.Builder(context)
                    .setView(dialogView)
                    .setPositiveButton(R.string.close, null);
            if (isLeftFocus) {
                builder.setTitle(R.string.ben_di_wen_jian_jia_shu_qian);
                recyclerView.setAdapter(new BookmarkAdapter(context, builder.show(), leftRVAdapter, false));
            } else {
                builder.setTitle(R.string.dian_nao_wen_jian_jia_shu_qian);
                recyclerView.setAdapter(new BookmarkAdapter(context, builder.show(), rightRVAdapter, true));
            }
            return true;
        } else if (id == R.id.add_bookmark) {
            FileSelectAdapter selected = isLeftFocus ? leftRVAdapter : rightRVAdapter;
            if (!ready(selected)) return true;
            String path = selected.getCurrentDir();
            boolean remote = !isLeftFocus;
            new AlertDialog.Builder(context)
                    .setTitle(remote ? R.string.que_ren_tian_jia_dao_dian_nao_wen_jian_jia_shu_qian_ma
                            : R.string.que_ren_tian_jia_dao_ben_di_wen_jian_jia_shu_qian_ma)
                    .setMessage(path)
                    .setPositiveButton(R.string.ok, (dialog, which) -> addBookmark(remote, path))
                    .setNegativeButton(R.string.cancel, null)
                    .show();
            return true;
        } else if (id == R.id.mkdir) {
            FileSelectAdapter selected = isLeftFocus ? leftRVAdapter : rightRVAdapter;
            if (!ready(selected)) return true;
            String parent = selected.getCurrentDir();
            View dialogView = View.inflate(context, R.layout.edit_text, null);
            EditText editText = dialogView.findViewById(R.id.edit_text);
            String title = isLeftFocus
                    ? context.getString(R.string.create_folder_mobile)
                    : context.getString(R.string.create_folder_computer);
            AlertDialog dialog = new AlertDialog.Builder(context)
                    .setTitle(title)
                    .setView(dialogView)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.ok, null)
                    .show();
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
                String input = editText.getText().toString();
                if (TextUtils.isEmpty(input)) {
                    editText.setError(getString(R.string.qing_shu_ru_wen_jian_ming));
                    return;
                }
                if (Utils.containsIllegalCharacters(input)) {
                    editText.setError(context.getString(R.string.invalid_filename_characters));
                    return;
                }
                dialog.dismiss();
                selected.mkdir(parent, input);
            });
        } else if (id == R.id.jump) {
            View dialogView = View.inflate(context, R.layout.edit_text, null);
            EditText editText = dialogView.findViewById(R.id.edit_text);
            editText.setHint(R.string.qing_shu_ru_lu_jing);
            editText.setText(isLeftFocus ? leftRVAdapter.getCurrentDir() : rightRVAdapter.getCurrentDir());
            String title = isLeftFocus
                    ? context.getString(R.string.jump_path_mobile)
                    : context.getString(R.string.jump_path_computer);
            AlertDialog dialog = new AlertDialog.Builder(context)
                    .setTitle(title)
                    .setView(dialogView)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.ok, null)
                    .show();
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
                String input = editText.getText().toString();
                if (TextUtils.isEmpty(input)) {
                    editText.setError(getString(R.string.qing_shu_ru_lu_jing));
                    return;
                }
                dialog.dismiss();
                if (isLeftFocus) {
                    leftRVAdapter.jump(input);
                } else {
                    rightRVAdapter.jump(input);
                }
            });
        }
        return super.onOptionsItemSelected(item);
    }

    private void addBookmark(boolean isRemote, String path) {
        boolean exists;
        ConfigDB configDB = ConfigDB.getInstance(context);
        if (isRemote) {
            exists = configDB.checkRemoteBookmarkExists(path);
            if (!exists) {
                configDB.addRemoteBookmark(path);
            }
        } else {
            exists = configDB.checkLocalBookmarkExists(path);
            if (!exists) {
                configDB.addLocalBookmark(path);
            }
        }
        if (!exists) {
            String message = isRemote
                    ? getString(R.string.bookmark_added_remote)
                    : getString(R.string.bookmark_added_local);

            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(this, R.string.shu_qian_yi_cun_zai, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.toolbar_menu, menu);
        return super.onCreateOptionsMenu(menu);
    }

    private static class OnTouchListener implements View.OnTouchListener {

        private final TransferActivity activity;
        private final boolean isLeft;

        public OnTouchListener(TransferActivity activity, boolean isLeft) {
            this.activity = activity;
            this.isLeft = isLeft;
        }

        @Override
        @SuppressLint("ClickableViewAccessibility")
        public boolean onTouch(View v, MotionEvent event) {
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                activity.switchTo(isLeft);
            }
            return false;
        }
    }

    private static class TransferDialogHandler implements BTransferFileCallback {
        Activity context;
        TransferDialog transferDialog;
        AlertDialog errorDialog;
        FileSelectAdapter adapter;

        public TransferDialogHandler(Activity context, boolean isUpload, List<String> channelNames, FileSelectAdapter adapter) {
            this.context = context;
            this.adapter = adapter;
            transferDialog = new TransferDialog(context, isUpload, channelNames);
            transferDialog.show(() -> {
                if (!active()) return;
                // MainActivity closes all tracks on its existing background disconnect task.
                context.setResult(MainActivity.RESULT_CODE_SERVER_DISCONNECT);
                context.finish();
            });
        }

        private boolean active() {
            return context != null && !context.isFinishing() && !context.isDestroyed();
        }

        void detach() {
            if (errorDialog != null) {
                errorDialog.setOnDismissListener(null);
                errorDialog.dismiss();
                errorDialog = null;
            }
            transferDialog.dismiss();
            transferDialog = null;
            adapter = null;
            context = null;
        }

        @Override
        public void onFileUploading(String iName, String path, long targetSize, long totalSize) {
            if (!active()) return;
            transferDialog.showEvent(iName, String.format("▲ [%s/%s] %s",
                    Utils.formatFileSize(targetSize),
                    Utils.formatFileSize(totalSize),
                    path));
        }

        @Override
        public void onFileDownloading(String iName, String path, long targetSize, long totalSize) {
            if (!active()) return;
            transferDialog.showEvent(iName, String.format("▼ [%s/%s] %s",
                    Utils.formatFileSize(targetSize),
                    Utils.formatFileSize(totalSize),
                    path));
        }

        @Override
        public void onSpeedInfo(List<TrafficInfo> trafficInfoList) {
            if (!active()) return;
            transferDialog.showSpeeds(trafficInfoList);
        }


        @Override
        public void onChannelComplete(String iName, long traffic, long time) {
            if (!active()) return;
            transferDialog.showEvent(iName, context.getString(R.string.transfer_completed, Utils.averageSpeed(traffic, time)));
        }

        @Override
        public void onChannelError(String iName, int errorType, String message) {
            if (!active()) return;
            switch (errorType) {
                case TransferFileCallback.ERROR_TYPE_EXCEPTION:
                    transferDialog.showEvent(iName, message);
                    break;
                case TransferFileCallback.ERROR_TYPE_INTERRUPT:
                    transferDialog.showEvent(iName, context.getString(R.string.transmission_interrupted));
                    break;
                case TransferFileCallback.ERROR_TYPE_READ_ERROR:
                    transferDialog.showEvent(iName, "读取文件时出错");
                    break;
                case TransferFileCallback.ERROR_TYPE_WRITE_ERROR:
                    transferDialog.showEvent(iName, "写入文件时出错");
                    break;
            }
        }

        @Override
        public void onReadFileError(String message) {
            if (!active()) return;
            transferDialog.setTitle("传输失败");
            transferDialog.setCloseBtnEnable(true);
            errorDialog = new AlertDialog.Builder(context)
                    .setTitle("读取文件时发生错误")
                    .setMessage(message)
                    .setPositiveButton(R.string.ok, null)
                    .show();
        }

        @Override
        public void onWriteFileError(String message) {
            if (!active()) return;
            transferDialog.dismiss();
            context.setResult(MainActivity.RESULT_CODE_SERVER_DISCONNECT);
            errorDialog = new AlertDialog.Builder(context)
                    .setTitle(R.string.xie_ru_wen_jian_shi_fa_sheng_cuo_wu)
                    .setMessage(message)
                    .setPositiveButton(R.string.ok, null)
                    .setOnDismissListener(dialog -> { if (active()) context.finish(); })
                    .show();
        }

        @Override
        public void onComplete(boolean isUpload, long traffic, long time) {
            if (!active()) return;
            //文件传输完成，平均总速度：
            transferDialog.complete(isUpload, traffic, time);
            adapter.refresh();
        }

        @Override
        public void onIncomplete() {
            if (!active()) return;
            transferDialog.setTitle(context.getString(R.string.disconnection));
            Toast.makeText(context, R.string.chuan_shu_shi_fa_sheng_yi_chang, Toast.LENGTH_LONG).show();
            transferDialog.setCloseBtnEnable(true);
            transferDialog.setButton(context.getString(R.string.exit), v -> context.finish());
            context.setResult(MainActivity.RESULT_CODE_SERVER_DISCONNECT);
        }

        @Override
        public void onError(Throwable th) {
            if (!active()) return;
            context.setResult(MainActivity.RESULT_CODE_SERVER_DISCONNECT);
            transferDialog.dismiss();
            errorDialog = new AlertDialog.Builder(context)
                    .setTitle("发生错误")
                    .setMessage(th.toString())
                    .setPositiveButton(R.string.ok, null)
                    .setOnDismissListener(dialog -> { if (active()) context.finish(); })
                    .show();
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (isLeftFocus) {
                if (leftRVAdapter.isSelectMode()) {
                    leftRVAdapter.cancelSelect();
                } else {
                    leftRVAdapter.back();
                }
            } else {
                if (rightRVAdapter.isSelectMode()) {
                    rightRVAdapter.cancelSelect();
                } else {
                    rightRVAdapter.back();
                }
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}

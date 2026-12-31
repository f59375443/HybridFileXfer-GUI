package top.weixiansen574.hybridfilexfer;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Environment;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;

import top.weixiansen574.hybridfilexfer.droidcore.DesktopAccess;

/** Only the local user chooses the directory. No path suggested by a peer is trusted. */
final class DesktopShareDialog {
    private final Activity activity;
    private final DesktopAccess access;
    private final int request;
    private final Runnable refresh;
    private final File storage = Environment.getExternalStorageDirectory();
    private final File inbox = new File(storage, Environment.DIRECTORY_DOWNLOADS + "/多轨快传");
    private final AlertDialog dialog;
    private final TextView label;
    private final Button browse;
    private final ListView folders;
    private File current = inbox;

    DesktopShareDialog(Activity activity, DesktopAccess access, Runnable refresh) {
        this.activity = activity;
        this.access = access;
        this.refresh = refresh;
        request = access.request();
        View view = View.inflate(activity, R.layout.dialog_desktop_share, null);
        label = view.findViewById(R.id.desktop_directory);
        browse = view.findViewById(R.id.desktop_browse);
        folders = view.findViewById(R.id.desktop_folders);
        dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.desktop_request)
                .setView(view)
                .setPositiveButton(R.string.desktop_allow, null)
                .setNegativeButton(R.string.cancel, (d, b) -> access.revoke(request))
                .setOnCancelListener(d -> access.revoke(request))
                .create();
        dialog.show();
        label.setText(inbox.getPath());
        browse.setOnClickListener(v -> showFolder(storage));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> approve());
    }

    boolean matches(DesktopAccess current) {
        return access == current && request == current.request() && dialog.isShowing();
    }

    void dismiss() { dialog.dismiss(); }

    private void showFolder(File directory) {
        current = directory;
        boolean top = storage.equals(directory);
        label.setText(directory.getPath());
        browse.setText(top ? R.string.desktop_inbox : R.string.desktop_parent);
        browse.setOnClickListener(v -> showFolder(top ? inbox : directory.getParentFile()));
        Button allow = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        allow.setEnabled(false);
        folders.setAdapter(null);
        folders.setVisibility(View.VISIBLE);
        new Thread(() -> {
            File[] children = childFolders(directory);
            if (children != null) Arrays.sort(children, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
            activity.runOnUiThread(() -> {
                if (!dialog.isShowing() || current != directory) return;
                allow.setEnabled(!top && (children != null || inbox.equals(directory)));
                if (children == null) {
                    if (!inbox.equals(directory)) label.setError(activity.getString(R.string.desktop_unavailable));
                    return;
                }
                label.setError(null);
                String[] names = new String[children.length];
                for (int i = 0; i < names.length; i++) names[i] = children[i].getName() + "/";
                folders.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1, names));
                folders.setOnItemClickListener((parent, view, index, id) -> showFolder(children[index]));
            });
        }, "HFX-folders").start();
    }

    private static File[] childFolders(File directory) {
        try {
            File parent = directory.getCanonicalFile();
            return directory.listFiles(file -> {
                try {
                    return file.isDirectory() && file.canRead()
                            && new File(parent, file.getName()).equals(file.getCanonicalFile());
                } catch (IOException | SecurityException unavailable) {
                    return false;
                }
            });
        } catch (IOException | SecurityException unavailable) {
            return null;
        }
    }

    private static File checkedFolder(File storage, File chosen, File inbox) throws IOException {
        File base = storage.getCanonicalFile();
        File path = chosen.getCanonicalFile();
        String prefix = storage.getAbsolutePath() + File.separator;
        if (!path.getPath().startsWith(base.getPath() + File.separator)
                || !chosen.getAbsolutePath().startsWith(prefix)
                || !path.equals(new File(base, chosen.getAbsolutePath().substring(prefix.length())))) {
            throw new IOException("Invalid share");
        }
        if (chosen.equals(inbox) && !path.exists() && !path.mkdirs()) throw new IOException("Cannot create inbox");
        if (!path.isDirectory() || !path.canRead()) throw new IOException("Folder unavailable");
        return path;
    }

    private void approve() {
        File choice = current;
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        browse.setEnabled(false);
        folders.setEnabled(false);
        new Thread(() -> {
            try {
                File folder = checkedFolder(storage, choice, inbox);
                activity.runOnUiThread(() -> {
                    if (dialog.isShowing() && !access.grant(request, folder)) {
                        dismiss();
                        refresh.run();
                    }
                });
            } catch (IOException | SecurityException e) {
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing()) return;
                    Toast.makeText(activity, R.string.desktop_unavailable, Toast.LENGTH_SHORT).show();
                    browse.setEnabled(true);
                    folders.setEnabled(true);
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                });
            }
        }, "HFX-grant").start();
    }
}

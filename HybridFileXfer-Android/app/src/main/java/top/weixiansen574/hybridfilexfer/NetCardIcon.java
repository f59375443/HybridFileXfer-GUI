package top.weixiansen574.hybridfilexfer;

import android.graphics.drawable.Drawable;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

public class NetCardIcon {
    public static void setChannel(TextView label, String name) {
        label.setText(name);
        Drawable icon = ContextCompat.getDrawable(label.getContext(), matchIdForIName(name));
        int size = Math.round(25 * label.getResources().getDisplayMetrics().density);
        if (icon != null) icon.setBounds(0, 0, size, size);
        label.setCompoundDrawablesRelative(icon, null, null, null);
    }

    public static int matchIdForIName(String iName){
        if (iName.startsWith("wlan")) {
            return R.drawable.wifi;
        } else if (iName.equals("USB_ADB")) {
            return R.drawable.usb;
        } else if (iName.startsWith("rndis")) {
            return R.drawable.usb;
        } else if (iName.startsWith("bt")) {
            return R.drawable.bt;
        } else if (iName.startsWith("tun")) {//VPN开的虚拟网卡
            return R.drawable.ethernet;
        } else {
            return R.drawable.ethernet;
        }
    }
}

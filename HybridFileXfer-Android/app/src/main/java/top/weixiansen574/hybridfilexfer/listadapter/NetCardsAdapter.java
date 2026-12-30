package top.weixiansen574.hybridfilexfer.listadapter;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import top.weixiansen574.hybridfilexfer.NetCardIcon;
import top.weixiansen574.hybridfilexfer.core.bean.ServerNetInterface;
import top.weixiansen574.hybridfilexfer.R;

public class NetCardsAdapter extends RecyclerView.Adapter<NetCardsAdapter.ViewHolder> {

    private final Context context;
    private List<ItemServerNetInterface> netInterfaceList;
    private boolean enableModify = true;

    public static final String USB = "USB_ADB";

    public NetCardsAdapter(Context context, Set<String> lastInterfaces) {
        this.context = context;
        netInterfaceList = getNetInterfaces();
        // One USB cable is enough on first use. Never add a new LAN track on refresh.
        Set<String> remaining = lastInterfaces == null ? new HashSet<>() : new HashSet<>(lastInterfaces);
        if (lastInterfaces == null) remaining.add(USB);
        for (ItemServerNetInterface item : netInterfaceList) {
            item.enable = remaining.remove(item.name);
        }
    }

    public Set<String> selectedNames() {
        Set<String> names = new HashSet<>();
        for (ItemServerNetInterface item : netInterfaceList) {
            if (item.enable) names.add(item.name);
        }
        return names;
    }

    public String[] lanOptions() {
        List<String> options = new ArrayList<>();
        for (ItemServerNetInterface item : netInterfaceList) {
            if (!USB.equals(item.name)) options.add(item.name + "  " + item.address.getHostAddress());
        }
        return options.toArray(new String[0]);
    }

    @SuppressLint("NotifyDataSetChanged")
    public void selectOnly(int index) {
        if (!enableModify || index < 0 || index >= getItemCount()) return;
        for (int i = 0; i < getItemCount(); i++) netInterfaceList.get(i).enable = index == i;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(LayoutInflater.from(context).inflate(R.layout.item_net_card_info, parent, false));
    }

    @SuppressLint({"UseCompatLoadingForDrawables", "SetTextI18n"})
    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        ItemServerNetInterface item = netInterfaceList.get(position);
        holder.bound = null;
        holder.txvNameAndState.setText(item.name + " | " + item.state);
        boolean usb = USB.equals(item.name);
        holder.txvIP.setText(usb ? context.getString(R.string.allow_usb_debugging) : item.address.getHostAddress());
        holder.clientBindRow.setVisibility(!usb && item.enable ? View.VISIBLE : View.GONE);
        holder.cbEnable.setContentDescription(context.getString(R.string.enable) + " " + item.name);
        holder.itemView.findViewById(R.id.constraintLayout2).setEnabled(enableModify);
        holder.imgInterfaceType.setImageDrawable(context.getDrawable(NetCardIcon.matchIdForIName(item.name)));
        holder.editClientBindIP.setEnabled(enableModify && !usb);
        holder.cbEnable.setEnabled(enableModify);
        holder.cbEnable.setChecked(item.enable);
        if (!TextUtils.equals(holder.editClientBindIP.getText(), item.clientBindAddress)) {
            holder.editClientBindIP.setText(item.clientBindAddress);
        }
        holder.bound = item;
    }

    @Override
    public int getItemCount() {
        return netInterfaceList.size();
    }

    public void changeItemState(ServerNetInterface network, String state) {
        for (int i = 0; i < netInterfaceList.size(); i++) {
            ItemServerNetInterface item = netInterfaceList.get(i);
            if (item.enable && item.name.equals(network.name) && item.address.equals(network.address)) {
                item.state = state;
                notifyItemChanged(i);
                return;
            }
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    public void setEnableModify(boolean enableModify) {
        this.enableModify = enableModify;
        if (enableModify) {
            for (ItemServerNetInterface item : netInterfaceList) {
                item.state = context.getString(R.string.not_run);
            }
        }
        notifyDataSetChanged();
    }

    public List<ServerNetInterface> getSelectedInterfaces() {
        List<ServerNetInterface> serverNetInterfaceList = new ArrayList<>();
        for (ItemServerNetInterface netInterface : netInterfaceList) {
            if (netInterface.enable) {
                try {
                    serverNetInterfaceList.add(netInterface.toServerNetInterface());
                } catch (UnknownHostException e) {
                    Toast.makeText(context, context.getString(R.string.invalid_ip) + netInterface.clientBindAddress, Toast.LENGTH_SHORT).show();
                    return null;
                }
            }
        }
        return serverNetInterfaceList;
    }

    // A transient snapshot includes IPs. Only interface names go into preferences.
    public Bundle snapshot() {
        Bundle state = new Bundle();
        for (ItemServerNetInterface item : netInterfaceList) {
            state.putBoolean(item.key(), item.enable);
            state.putString("bind:" + item.key(), item.clientBindAddress);
        }
        return state;
    }

    @SuppressLint("NotifyDataSetChanged")
    public boolean reload(Bundle state) {
        netInterfaceList = getNetInterfaces();
        Set<String> available = new HashSet<>();
        for (ItemServerNetInterface item : netInterfaceList) {
            available.add(item.key());
            item.enable = state.getBoolean(item.key(), false);
            item.clientBindAddress = state.getString("bind:" + item.key(), "");
        }
        notifyDataSetChanged();
        for (String key : state.keySet()) {
            if (!key.startsWith("bind:") && state.getBoolean(key) && !available.contains(key)) return false;
        }
        return true;
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {
        private ItemServerNetInterface bound;
        View clientBindRow;
        CheckBox cbEnable;
        TextView txvNameAndState;
        TextView txvIP;
        EditText editClientBindIP;
        ImageView imgInterfaceType;

        public ViewHolder(@NonNull View itemView) {
            super(itemView);
            clientBindRow = itemView.findViewById(R.id.client_bind_row);
            cbEnable = itemView.findViewById(R.id.cb_interface_enable);
            txvNameAndState = itemView.findViewById(R.id.txv_interface_name_and_state);
            txvIP = itemView.findViewById(R.id.txv_interface_ip);
            editClientBindIP = itemView.findViewById(R.id.edit_client_bind_ip);
            imgInterfaceType = itemView.findViewById(R.id.img_interface_type);
            itemView.findViewById(R.id.constraintLayout2).setOnClickListener(v -> {
                if (cbEnable.isEnabled()) cbEnable.toggle();
            });
            cbEnable.setOnCheckedChangeListener((button, checked) -> {
                if (bound == null) return;
                bound.enable = checked;
                clientBindRow.setVisibility(checked && !USB.equals(bound.name) ? View.VISIBLE : View.GONE);
            });
            editClientBindIP.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    if (bound != null) bound.clientBindAddress = s.toString();
                }
                @Override public void afterTextChanged(Editable s) {}
            });
        }
    }

    public static class ItemServerNetInterface {

        boolean enable;
        String name;
        InetAddress address;
        String clientBindAddress = "";
        String state;

        public ItemServerNetInterface(String name, InetAddress address, String state) {
            this.name = name;
            this.state = state;
            this.address = address;
        }

        private String key() {
            return name + "/" + address.getHostAddress();
        }

        public ServerNetInterface toServerNetInterface() throws UnknownHostException {
            String input = clientBindAddress.trim();
            if (input.isEmpty() || USB.equals(name)) return new ServerNetInterface(name, address, null);
            // Bind addresses are numeric. Avoid a blocking DNS lookup on the UI thread.
            String[] parts = input.split("\\.", -1);
            if (parts.length != 4) throw new UnknownHostException(input);
            byte[] bytes = new byte[4];
            for (int i = 0; i < parts.length; i++) {
                if (!parts[i].matches("[0-9]{1,3}") || Integer.parseInt(parts[i]) > 255) {
                    throw new UnknownHostException(input);
                }
                bytes[i] = (byte) Integer.parseInt(parts[i]);
            }
            return new ServerNetInterface(name, address, InetAddress.getByAddress(bytes));
        }
    }

    private List<ItemServerNetInterface> getNetInterfaces() {
        List<ItemServerNetInterface> items = new ArrayList<>();
        String state = context.getString(R.string.not_run);
        try {
            items.add(new ItemServerNetInterface(USB, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), state));
            Enumeration<NetworkInterface> networks = NetworkInterface.getNetworkInterfaces();
            while (networks != null && networks.hasMoreElements()) {
                NetworkInterface network = networks.nextElement();
                String name = network.getName();
                if (name.startsWith("rmnet_data")) continue;
                Enumeration<InetAddress> addresses = network.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress address = addresses.nextElement();
                    if (address instanceof Inet4Address && !address.isLoopbackAddress()) {
                        items.add(new ItemServerNetInterface(name, address, state));
                    }
                }
            }
        } catch (SocketException | UnknownHostException | SecurityException e) {
            Toast.makeText(context, R.string.no_lan, Toast.LENGTH_SHORT).show();
        }
        return items;
    }
}

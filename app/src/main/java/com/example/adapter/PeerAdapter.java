package com.example.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.example.R;
import com.example.model.PeerDevice;
import com.google.android.material.button.MaterialButton;

import java.util.ArrayList;
import java.util.List;

public class PeerAdapter extends RecyclerView.Adapter<PeerAdapter.PeerViewHolder> {

    public interface OnPeerConnectListener {
        void onConnectPeer(PeerDevice peer);
    }

    private final List<PeerDevice> peers = new ArrayList<>();
    private final OnPeerConnectListener listener;

    public PeerAdapter(OnPeerConnectListener listener) {
        this.listener = listener;
    }

    public void setPeers(List<PeerDevice> list) {
        peers.clear();
        if (list != null) peers.addAll(list);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public PeerViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_peer, parent, false);
        return new PeerViewHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull PeerViewHolder holder, int position) {
        PeerDevice peer = peers.get(position);
        holder.tvName.setText(peer.getName());
        String transportName = peer.getTransport() == PeerDevice.Transport.BLUETOOTH ? "Bluetooth"
                : (peer.getTransport() == PeerDevice.Transport.WIFI_DIRECT ? "Wi-Fi Direct" : "Local Wi-Fi");
        holder.tvSubtitle.setText(transportName + " • " + peer.getStatusLabel());
        holder.ivType.setImageResource(peer.getTransport() == PeerDevice.Transport.BLUETOOTH
                ? R.drawable.ic_bluetooth : R.drawable.ic_wifi_direct);
        holder.btnConnect.setOnClickListener(v -> listener.onConnectPeer(peer));
    }

    @Override
    public int getItemCount() {
        return peers.size();
    }

    static class PeerViewHolder extends RecyclerView.ViewHolder {
        final ImageView ivType;
        final TextView tvName;
        final TextView tvSubtitle;
        final MaterialButton btnConnect;

        PeerViewHolder(@NonNull View itemView) {
            super(itemView);
            ivType = itemView.findViewById(R.id.iv_peer_type);
            tvName = itemView.findViewById(R.id.tv_peer_name);
            tvSubtitle = itemView.findViewById(R.id.tv_peer_subtitle);
            btnConnect = itemView.findViewById(R.id.btn_connect_peer);
        }
    }
}

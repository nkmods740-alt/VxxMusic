package com.example.adapter;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.example.R;
import com.example.manager.FileManager;
import com.example.model.TransferRecord;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class TransferAdapter extends RecyclerView.Adapter<TransferAdapter.TransferViewHolder> {

    private final FileManager fileManager;
    private final List<TransferRecord> records = new ArrayList<>();
    private final SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault());

    public TransferAdapter(FileManager fileManager) {
        this.fileManager = fileManager;
    }

    public void setRecords(List<TransferRecord> list) {
        records.clear();
        if (list != null) records.addAll(list);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public TransferViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_transfer, parent, false);
        return new TransferViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull TransferViewHolder holder, int position) {
        TransferRecord r = records.get(position);
        Context ctx = holder.itemView.getContext();

        holder.tvFileName.setText(r.getFileName());
        holder.tvMeta.setText(fileManager.formatSize(r.getFileSizeBytes())
                + " • " + r.getTransferType()
                + " • " + r.getPeerName());
        holder.tvDate.setText(fmt.format(new Date(r.getTimestamp())) + " • " + r.getDirection()
                + (r.getDetails() != null && !r.getDetails().isEmpty() ? " • " + r.getDetails() : ""));
        holder.tvStatus.setText(r.getStatus().toUpperCase(Locale.ROOT));

        if ("Success".equalsIgnoreCase(r.getStatus())) {
            holder.tvStatus.setBackgroundColor(ContextCompat.getColor(ctx, R.color.vxx_primary_container));
            holder.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.vxx_on_primary_container));
        } else {
            holder.tvStatus.setBackgroundColor(ContextCompat.getColor(ctx, R.color.vxx_surface_variant));
            holder.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.vxx_error));
        }

        holder.ivIcon.setImageResource("Sent".equalsIgnoreCase(r.getDirection()) ? R.drawable.ic_send : R.drawable.ic_download);
    }

    @Override
    public int getItemCount() {
        return records.size();
    }

    static class TransferViewHolder extends RecyclerView.ViewHolder {
        final ImageView ivIcon;
        final TextView tvFileName;
        final TextView tvMeta;
        final TextView tvStatus;
        final TextView tvDate;

        TransferViewHolder(@NonNull View itemView) {
            super(itemView);
            ivIcon = itemView.findViewById(R.id.iv_transfer_icon);
            tvFileName = itemView.findViewById(R.id.tv_transfer_filename);
            tvMeta = itemView.findViewById(R.id.tv_transfer_meta);
            tvStatus = itemView.findViewById(R.id.tv_transfer_status);
            tvDate = itemView.findViewById(R.id.tv_transfer_date);
        }
    }
}

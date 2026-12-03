package com.example.adapter;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.example.R;
import com.example.manager.FileManager;
import com.example.model.FileItem;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.checkbox.MaterialCheckBox;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class FileAdapter extends RecyclerView.Adapter<FileAdapter.FileViewHolder> {

    public interface FileClickListener {
        void onFileClick(FileItem item);
        void onFileLongClick(FileItem item);
        void onFileMoreClick(FileItem item);
        void onSelectionChanged(int count);
    }

    private static final int TYPE_LIST = 0;
    private static final int TYPE_GRID = 1;

    private final FileManager fileManager;
    private final FileClickListener listener;
    private final List<FileItem> items = new ArrayList<>();
    private final Set<String> selectedIds = new HashSet<>();
    private boolean gridMode = false;
    private boolean selectionMode = false;
    private final SimpleDateFormat dateFmt = new SimpleDateFormat("MMM d, yyyy", Locale.getDefault());

    public FileAdapter(FileManager fileManager, FileClickListener listener) {
        this.fileManager = fileManager;
        this.listener = listener;
    }

    public void setGridMode(boolean gridMode) {
        this.gridMode = gridMode;
        notifyDataSetChanged();
    }

    public boolean isGridMode() {
        return gridMode;
    }

    public void setItems(List<FileItem> newItems) {
        items.clear();
        if (newItems != null) items.addAll(newItems);
        notifyDataSetChanged();
    }

    public boolean isSelectionMode() {
        return selectionMode;
    }

    public void setSelectionMode(boolean enabled) {
        this.selectionMode = enabled;
        if (!enabled) {
            selectedIds.clear();
        }
        listener.onSelectionChanged(selectedIds.size());
        notifyDataSetChanged();
    }

    public void toggleSelection(FileItem item) {
        if (selectedIds.contains(item.getId())) {
            selectedIds.remove(item.getId());
        } else {
            selectedIds.add(item.getId());
        }
        if (selectedIds.isEmpty()) {
            selectionMode = false;
        }
        listener.onSelectionChanged(selectedIds.size());
        notifyDataSetChanged();
    }

    public List<FileItem> getSelectedItems() {
        List<FileItem> result = new ArrayList<>();
        for (FileItem item : items) {
            if (selectedIds.contains(item.getId())) {
                result.add(item);
            }
        }
        return result;
    }

    @Override
    public int getItemViewType(int position) {
        return gridMode ? TYPE_GRID : TYPE_LIST;
    }

    @NonNull
    @Override
    public FileViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        int layout = (viewType == TYPE_GRID) ? R.layout.item_file_grid : R.layout.item_file;
        View view = LayoutInflater.from(parent.getContext()).inflate(layout, parent, false);
        return new FileViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull FileViewHolder holder, int position) {
        FileItem item = items.get(position);
        Context ctx = holder.itemView.getContext();

        holder.tvName.setText(item.getName());
        if (item.isDirectory()) {
            holder.tvMeta.setText("Folder • " + dateFmt.format(new Date(item.getLastModified())));
        } else {
            String ext = item.getExtension().isEmpty() ? "FILE" : item.getExtension().toUpperCase(Locale.ROOT);
            holder.tvMeta.setText(ext + " • " + fileManager.formatSize(item.getSizeBytes()) + " • " + dateFmt.format(new Date(item.getLastModified())));
        }
        holder.tvLocation.setText(item.getSourceLabel());

        // Icon / Thumbnail
        holder.ivIcon.setColorFilter(ContextCompat.getColor(ctx, R.color.vxx_on_primary_container));
        holder.ivIcon.setPadding(18, 18, 18, 18);
        if (item.isDirectory()) {
            holder.ivIcon.setImageResource(R.drawable.ic_folder);
        } else if (item.isImage() || item.isVideo()) {
            holder.ivIcon.clearColorFilter();
            holder.ivIcon.setPadding(0, 0, 0, 0);
            holder.ivIcon.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Glide.with(ctx)
                    .load(item.getUri())
                    .placeholder(item.isVideo() ? R.drawable.ic_video : R.drawable.ic_image)
                    .error(item.isVideo() ? R.drawable.ic_video : R.drawable.ic_image)
                    .centerCrop()
                    .into(holder.ivIcon);
        } else if (item.isAudio()) {
            holder.ivIcon.setImageResource(R.drawable.ic_audio);
        } else if (item.isApk()) {
            holder.ivIcon.setImageResource(R.drawable.ic_apk);
        } else if (item.isXml()) {
            holder.ivIcon.setImageResource(R.drawable.ic_xml);
        } else {
            holder.ivIcon.setImageResource(R.drawable.ic_file_generic);
        }

        boolean selected = selectedIds.contains(item.getId());
        holder.checkBox.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
        holder.checkBox.setChecked(selected);
        if (holder.btnMore != null) {
            holder.btnMore.setVisibility(selectionMode ? View.GONE : View.VISIBLE);
            holder.btnMore.setOnClickListener(v -> listener.onFileMoreClick(item));
        }

        holder.card.setStrokeColor(ContextCompat.getColor(ctx, selected ? R.color.vxx_primary : R.color.vxx_outline));
        holder.card.setStrokeWidth(selected ? 4 : 2);

        holder.card.setOnClickListener(v -> {
            if (selectionMode) {
                toggleSelection(item);
            } else {
                listener.onFileClick(item);
            }
        });

        holder.card.setOnLongClickListener(v -> {
            if (!selectionMode) {
                selectionMode = true;
            }
            toggleSelection(item);
            listener.onFileLongClick(item);
            return true;
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class FileViewHolder extends RecyclerView.ViewHolder {
        final MaterialCardView card;
        final ImageView ivIcon;
        final TextView tvName;
        final TextView tvMeta;
        final TextView tvLocation;
        final MaterialCheckBox checkBox;
        final ImageButton btnMore;

        FileViewHolder(@NonNull View itemView) {
            super(itemView);
            card = itemView.findViewById(R.id.card_file_item);
            ivIcon = itemView.findViewById(R.id.iv_file_icon);
            tvName = itemView.findViewById(R.id.tv_file_name);
            tvMeta = itemView.findViewById(R.id.tv_file_meta);
            tvLocation = itemView.findViewById(R.id.tv_file_location);
            checkBox = itemView.findViewById(R.id.cb_file_select);
            btnMore = itemView.findViewById(R.id.btn_file_more);
        }
    }
}

package com.example.ui;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.example.MainActivity;
import com.example.R;
import com.example.adapter.FileAdapter;
import com.example.manager.FileManager;
import com.example.manager.PermissionManager;
import com.example.model.FileItem;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.CircularProgressIndicator;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Stack;

public class HomeFragment extends Fragment implements FileAdapter.FileClickListener {

    private FileManager fileManager;
    private PermissionManager permissionManager;
    private FileAdapter adapter;
    private RecyclerView rvFiles;
    private SwipeRefreshLayout swipeRefresh;
    private View layoutEmpty;
    private CircularProgressIndicator progressLoading;
    private TextView tvStorageSummary;
    private LinearProgressIndicator progressStorage;
    private TextInputLayout tilSearch;
    private TextInputEditText etSearch;
    private View layoutBreadcrumb;
    private TextView tvCurrentPath;
    private View cardSelectionBar;
    private View cardSafWarning;
    private TextView tvSelectedCount;
    private TextView tvSafWarning;
    private ImageButton btnToggleView;

    private FileItem.Category currentCategory = FileItem.Category.ALL;
    private FileManager.SortOrder currentSort = FileManager.SortOrder.DATE_DESC;
    private String currentQuery = "";
    private final Stack<Uri> folderStack = new Stack<>();
    private List<FileItem> loadedRawFiles = new ArrayList<>();
    private OnBackPressedCallback backCallback;

    private ActivityResultLauncher<Uri> safFolderLauncher;
    private ActivityResultLauncher<PickVisualMediaRequest> mediaPickerLauncher;
    private ActivityResultLauncher<String[]> openAnyFileLauncher;
    private List<FileItem> pendingSafTransferItems;
    private boolean pendingSafMove = false;
    private ActivityResultLauncher<Uri> safCopyMoveTargetLauncher;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        fileManager = new FileManager(requireContext());
        permissionManager = new PermissionManager(requireContext());

        safFolderLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), uri -> {
            if (uri != null) {
                try {
                    int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                    requireContext().getContentResolver().takePersistableUriPermission(uri, flags);
                } catch (SecurityException e) {
                    try {
                        requireContext().getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (Exception ignored) {}
                }
                Toast.makeText(requireContext(), "Folder access granted.", Toast.LENGTH_SHORT).show();
                reloadFiles();
            }
        });

        mediaPickerLauncher = registerForActivityResult(new ActivityResultContracts.PickMultipleVisualMedia(20), uris -> {
            if (uris != null && !uris.isEmpty()) {
                for (Uri uri : uris) {
                    fileManager.addImportedUri(uri);
                }
                Toast.makeText(requireContext(), "Added " + uris.size() + " media item(s).", Toast.LENGTH_SHORT).show();
                reloadFiles();
            }
        });

        openAnyFileLauncher = registerForActivityResult(new ActivityResultContracts.OpenMultipleDocuments(), uris -> {
            if (uris != null && !uris.isEmpty()) {
                for (Uri uri : uris) {
                    try {
                        requireContext().getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (Exception ignored) {}
                    fileManager.addImportedUri(uri);
                }
                Toast.makeText(requireContext(), "Added " + uris.size() + " file(s).", Toast.LENGTH_SHORT).show();
                reloadFiles();
            }
        });

        safCopyMoveTargetLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), targetTree -> {
            if (targetTree != null && pendingSafTransferItems != null) {
                List<FileItem> batch = new ArrayList<>(pendingSafTransferItems);
                boolean move = pendingSafMove;
                pendingSafTransferItems = null;
                new Thread(() -> {
                    int ok = 0;
                    for (FileItem item : batch) {
                        if (fileManager.copyOrMoveToSafTree(item, targetTree, move)) ok++;
                    }
                    int finalOk = ok;
                    android.app.Activity activity = getActivity();
                    if (activity != null) {
                        activity.runOnUiThread(() -> {
                            if (!isAdded() || getView() == null) return;
                            Toast.makeText(activity, (move ? "Moved " : "Copied ") + finalOk + " file(s).", Toast.LENGTH_SHORT).show();
                            if (adapter != null) adapter.setSelectionMode(false);
                            reloadFiles();
                        });
                    }
                }).start();
            }
        });
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_home, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        rvFiles = view.findViewById(R.id.rv_files);
        swipeRefresh = view.findViewById(R.id.swipe_refresh);
        layoutEmpty = view.findViewById(R.id.layout_empty_files);
        progressLoading = view.findViewById(R.id.progress_loading_files);
        tvStorageSummary = view.findViewById(R.id.tv_storage_summary);
        progressStorage = view.findViewById(R.id.progress_storage);
        tilSearch = view.findViewById(R.id.til_search);
        etSearch = view.findViewById(R.id.et_search);
        layoutBreadcrumb = view.findViewById(R.id.layout_breadcrumb);
        tvCurrentPath = view.findViewById(R.id.tv_current_path);
        cardSelectionBar = view.findViewById(R.id.card_selection_bar);
        cardSafWarning = view.findViewById(R.id.card_saf_warning);
        tvSelectedCount = view.findViewById(R.id.tv_selected_count);
        tvSafWarning = view.findViewById(R.id.tv_saf_warning);
        btnToggleView = view.findViewById(R.id.btn_toggle_view);

        adapter = new FileAdapter(fileManager, this);
        rvFiles.setLayoutManager(new LinearLayoutManager(requireContext()));
        rvFiles.setAdapter(adapter);

        swipeRefresh.setOnRefreshListener(this::reloadFiles);

        view.findViewById(R.id.btn_grant_folder).setOnClickListener(v -> promptStorageAccess());
        view.findViewById(R.id.btn_regrant_saf).setOnClickListener(v -> promptStorageAccess());
        view.findViewById(R.id.btn_pick_media).setOnClickListener(v ->
                mediaPickerLauncher.launch(new PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageAndVideo.INSTANCE)
                        .build()));
        view.findViewById(R.id.btn_pick_any_file).setOnClickListener(v -> openAnyFileLauncher.launch(new String[]{"*/*"}));

        view.findViewById(R.id.btn_toggle_search).setOnClickListener(v -> {
            if (tilSearch.getVisibility() == View.VISIBLE) {
                tilSearch.setVisibility(View.GONE);
                etSearch.setText("");
                currentQuery = "";
                applyFilterAndSort();
            } else {
                tilSearch.setVisibility(View.VISIBLE);
                etSearch.requestFocus();
            }
        });

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                currentQuery = s != null ? s.toString() : "";
                applyFilterAndSort();
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        view.findViewById(R.id.btn_sort).setOnClickListener(this::showSortMenu);

        btnToggleView.setOnClickListener(v -> {
            boolean grid = !adapter.isGridMode();
            adapter.setGridMode(grid);
            rvFiles.setLayoutManager(grid ? new GridLayoutManager(requireContext(), 2) : new LinearLayoutManager(requireContext()));
            btnToggleView.setImageResource(grid ? R.drawable.ic_list : R.drawable.ic_grid);
        });

        ChipGroup chipGroup = view.findViewById(R.id.chip_group_categories);
        chipGroup.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (checkedIds.isEmpty()) return;
            int id = checkedIds.get(0);
            folderStack.clear();
            if (id == R.id.chip_all) currentCategory = FileItem.Category.ALL;
            else if (id == R.id.chip_internal) currentCategory = FileItem.Category.INTERNAL;
            else if (id == R.id.chip_downloads) currentCategory = FileItem.Category.DOWNLOADS;
            else if (id == R.id.chip_documents) currentCategory = FileItem.Category.DOCUMENTS;
            else if (id == R.id.chip_images) currentCategory = FileItem.Category.IMAGES;
            else if (id == R.id.chip_videos) currentCategory = FileItem.Category.VIDEOS;
            else if (id == R.id.chip_audio) currentCategory = FileItem.Category.AUDIO;
            else if (id == R.id.chip_apk) currentCategory = FileItem.Category.APK;
            else if (id == R.id.chip_xml) currentCategory = FileItem.Category.XML;
            else if (id == R.id.chip_folders) currentCategory = FileItem.Category.FOLDERS;
            else if (id == R.id.chip_recent) currentCategory = FileItem.Category.RECENT;
            reloadFiles();
        });

        view.findViewById(R.id.btn_folder_up).setOnClickListener(v -> navigateFolderUp());

        // Selection bar actions
        view.findViewById(R.id.btn_sel_send).setOnClickListener(v -> {
            List<FileItem> selected = adapter.getSelectedItems();
            adapter.setSelectionMode(false);
            if (getActivity() instanceof MainActivity) {
                ((MainActivity) getActivity()).openTransferWithFiles(selected);
            }
        });
        view.findViewById(R.id.btn_sel_share).setOnClickListener(v -> shareItems(adapter.getSelectedItems()));
        view.findViewById(R.id.btn_sel_copy).setOnClickListener(v -> showCopyMoveDialog(adapter.getSelectedItems(), false));
        view.findViewById(R.id.btn_sel_move).setOnClickListener(v -> showCopyMoveDialog(adapter.getSelectedItems(), true));
        view.findViewById(R.id.btn_sel_delete).setOnClickListener(v -> confirmDeleteItems(adapter.getSelectedItems()));
        view.findViewById(R.id.btn_sel_close).setOnClickListener(v -> adapter.setSelectionMode(false));

        backCallback = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                if (adapter.isSelectionMode()) {
                    adapter.setSelectionMode(false);
                } else if (!folderStack.isEmpty()) {
                    navigateFolderUp();
                }
                updateBackCallbackState();
            }
        };
        requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(), backCallback);

        updateStorageStats();
        reloadFiles();
    }

    private void updateBackCallbackState() {
        if (backCallback != null) {
            boolean active = !isHidden() && ((adapter != null && adapter.isSelectionMode()) || !folderStack.isEmpty());
            backCallback.setEnabled(active);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (isAdded() && getView() != null && fileManager != null) {
            updateStorageStats();
            reloadFiles();
        }
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        updateBackCallbackState();
        if (!hidden && isAdded() && getView() != null && fileManager != null) {
            updateStorageStats();
            reloadFiles();
        }
    }

    private void promptStorageAccess() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R
                && !permissionManager.isAllFilesManagerGranted()
                && PermissionManager.isAllFilesSettingsSupported(requireContext())) {
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle("Shared Storage Access")
                    .setMessage("Allow All Files Access in Android Settings to browse shared storage (/storage/emulated/0/), or pick a folder via SAF fallback.")
                    .setPositiveButton("Allow All Files", (d, w) ->
                            startActivity(PermissionManager.createAllFilesAccessSettingsIntent(requireContext())))
                    .setNeutralButton("Use SAF Folder", (d, w) -> safFolderLauncher.launch(null))
                    .setNegativeButton("Cancel", null)
                    .show();
        } else {
            safFolderLauncher.launch(null);
        }
    }

    private void updateStorageStats() {
        if (fileManager == null || tvStorageSummary == null || progressStorage == null) return;
        FileManager.StorageStats stats = fileManager.getStorageStats();
        tvStorageSummary.setText(fileManager.formatSize(stats.usedBytes) + " used • " + fileManager.formatSize(stats.availableBytes) + " free");
        progressStorage.setProgress(stats.getUsedPercent());
    }

    private void reloadFiles() {
        if (!isAdded() || getView() == null || fileManager == null || progressLoading == null) return;
        progressLoading.setVisibility(View.VISIBLE);
        Uri activeFolder = folderStack.isEmpty() ? null : folderStack.peek();
        if (activeFolder != null) {
            layoutBreadcrumb.setVisibility(View.VISIBLE);
            tvCurrentPath.setText(activeFolder.getLastPathSegment() != null ? activeFolder.getLastPathSegment() : activeFolder.toString());
        } else {
            layoutBreadcrumb.setVisibility(View.GONE);
        }

        new Thread(() -> {
            List<FileItem> loaded = fileManager.loadFiles(currentCategory, activeFolder);
            android.app.Activity activity = getActivity();
            if (!isAdded() || activity == null) return;
            activity.runOnUiThread(() -> {
                if (!isAdded() || getView() == null) return;
                loadedRawFiles = loaded;
                if (progressLoading != null) progressLoading.setVisibility(View.GONE);
                if (swipeRefresh != null) swipeRefresh.setRefreshing(false);
                if (cardSafWarning != null && fileManager != null) {
                    List<String> stale = fileManager.getInaccessibleSafGrants();
                    boolean sharedDenied = fileManager.wasLastSharedStorageDenied();
                    if (!stale.isEmpty()) {
                        cardSafWarning.setVisibility(View.VISIBLE);
                        if (tvSafWarning != null) {
                            tvSafWarning.setText(stale.size() + " granted folder(s) became inaccessible. Re-grant folder access.");
                        }
                    } else if (sharedDenied && permissionManager.getPersistedSafFolderCount() == 0) {
                        cardSafWarning.setVisibility(View.VISIBLE);
                        if (tvSafWarning != null) {
                            tvSafWarning.setText("All Files Access is not enabled for shared storage (/storage/emulated/0/). Tap Re-grant to enable or pick a SAF folder.");
                        }
                    } else {
                        cardSafWarning.setVisibility(View.GONE);
                    }
                }
                applyFilterAndSort();
            });
        }).start();
    }

    private void applyFilterAndSort() {
        if (fileManager == null || adapter == null || layoutEmpty == null) return;
        List<FileItem> result = fileManager.filterAndSort(loadedRawFiles, currentQuery, currentSort);
        adapter.setItems(result);
        layoutEmpty.setVisibility(result.isEmpty() ? View.VISIBLE : View.GONE);
        updateBackCallbackState();
    }

    private void navigateFolderUp() {
        if (!folderStack.isEmpty()) {
            folderStack.pop();
            reloadFiles();
            updateBackCallbackState();
        }
    }

    private void showSortMenu(View anchor) {
        PopupMenu menu = new PopupMenu(requireContext(), anchor);
        menu.getMenu().add(0, 1, 0, R.string.sort_name_asc);
        menu.getMenu().add(0, 2, 1, R.string.sort_name_desc);
        menu.getMenu().add(0, 3, 2, R.string.sort_size_desc);
        menu.getMenu().add(0, 4, 3, R.string.sort_size_asc);
        menu.getMenu().add(0, 5, 4, R.string.sort_date_desc);
        menu.getMenu().add(0, 6, 5, R.string.sort_date_asc);
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: currentSort = FileManager.SortOrder.NAME_ASC; break;
                case 2: currentSort = FileManager.SortOrder.NAME_DESC; break;
                case 3: currentSort = FileManager.SortOrder.SIZE_DESC; break;
                case 4: currentSort = FileManager.SortOrder.SIZE_ASC; break;
                case 5: currentSort = FileManager.SortOrder.DATE_DESC; break;
                case 6: currentSort = FileManager.SortOrder.DATE_ASC; break;
            }
            applyFilterAndSort();
            return true;
        });
        menu.show();
    }

    @Override
    public void onFileClick(FileItem item) {
        if (item.isDirectory()) {
            folderStack.push(item.getUri());
            reloadFiles();
        } else {
            showFileDetailsDialog(item);
        }
    }

    @Override
    public void onFileLongClick(FileItem item) {
        // Handled by adapter selection mode
    }

    @Override
    public void onFileMoreClick(FileItem item) {
        showFileDetailsDialog(item);
    }

    @Override
    public void onSelectionChanged(int count) {
        cardSelectionBar.setVisibility(count > 0 ? View.VISIBLE : View.GONE);
        tvSelectedCount.setText(count + " selected");
        updateBackCallbackState();
    }

    private void showFileDetailsDialog(FileItem item) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault());
        String details = "Name: " + item.getName()
                + "\nType: " + (item.isDirectory() ? "Folder" : (item.getExtension().isEmpty() ? item.getMimeType() : item.getExtension().toUpperCase(Locale.ROOT)))
                + "\nSize: " + fileManager.formatSize(item.getSizeBytes())
                + "\nLocation: " + item.getPathOrUri()
                + "\nModified: " + fmt.format(new Date(item.getLastModified()));

        String[] actions = item.isDirectory()
                ? new String[]{"Open Folder", "Rename", "Delete"}
                : new String[]{"Open", "Send via Vxx Share", "Share", "Copy", "Move", "Rename", "Delete"};

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(item.getName())
                .setMessage(details)
                .setItems(actions, (d, which) -> {
                    String action = actions[which];
                    switch (action) {
                        case "Open Folder":
                            folderStack.push(item.getUri());
                            reloadFiles();
                            break;
                        case "Open":
                            openFileSafely(item);
                            break;
                        case "Send via Vxx Share":
                            if (getActivity() instanceof MainActivity) {
                                ((MainActivity) getActivity()).openTransferWithFiles(Collections.singletonList(item));
                            }
                            break;
                        case "Share":
                            shareItems(Collections.singletonList(item));
                            break;
                        case "Copy":
                            showCopyMoveDialog(Collections.singletonList(item), false);
                            break;
                        case "Move":
                            showCopyMoveDialog(Collections.singletonList(item), true);
                            break;
                        case "Rename":
                            showRenameDialog(item);
                            break;
                        case "Delete":
                            confirmDeleteItems(Collections.singletonList(item));
                            break;
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void openFileSafely(FileItem item) {
        if (item.isApk()) {
            Toast.makeText(requireContext(), "For security, Vxx Share never auto-executes APK files.", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            startActivity(fileManager.buildOpenIntent(item));
        } catch (Exception e) {
            Toast.makeText(requireContext(), "No installed app can open this file type.", Toast.LENGTH_SHORT).show();
        }
    }

    private void shareItems(List<FileItem> items) {
        if (items == null || items.isEmpty()) return;
        try {
            startActivity(fileManager.buildShareIntent(items));
        } catch (Exception e) {
            Toast.makeText(requireContext(), "Unable to share: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void showRenameDialog(FileItem item) {
        EditText input = new EditText(requireContext());
        input.setText(item.getName());
        input.setPadding(48, 32, 48, 32);
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Rename File")
                .setView(input)
                .setPositiveButton("Rename", (d, w) -> {
                    String newName = input.getText() != null ? input.getText().toString().trim() : "";
                    if (newName.isEmpty()) return;
                    if (fileManager.renameFile(item, newName)) {
                        Toast.makeText(requireContext(), "Renamed successfully.", Toast.LENGTH_SHORT).show();
                        reloadFiles();
                    } else {
                        Toast.makeText(requireContext(), "Rename failed or unsupported on this URI.", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showCopyMoveDialog(List<FileItem> items, boolean move) {
        if (items == null || items.isEmpty()) return;
        String[] destinations = {"VxxShare/Downloads", "VxxShare/Documents", "VxxShare/Received", "Choose SAF Folder…"};
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(move ? "Move to Folder" : "Copy to Folder")
                .setItems(destinations, (d, which) -> {
                    if (which == 3) {
                        pendingSafTransferItems = new ArrayList<>(items);
                        pendingSafMove = move;
                        safCopyMoveTargetLauncher.launch(null);
                    } else {
                        String sub = which == 0 ? "Downloads" : (which == 1 ? "Documents" : "Received");
                        new Thread(() -> {
                            int ok = 0;
                            for (FileItem item : items) {
                                if (fileManager.copyOrMoveToAppFolder(item, sub, move)) ok++;
                            }
                            int finalOk = ok;
                            android.app.Activity activity = getActivity();
                            if (activity != null) {
                                activity.runOnUiThread(() -> {
                                    if (!isAdded() || getView() == null) return;
                                    Toast.makeText(activity, (move ? "Moved " : "Copied ") + finalOk + " file(s).", Toast.LENGTH_SHORT).show();
                                    if (adapter != null) adapter.setSelectionMode(false);
                                    reloadFiles();
                                });
                            }
                        }).start();
                    }
                })
                .show();
    }

    private void confirmDeleteItems(List<FileItem> items) {
        if (items == null || items.isEmpty()) return;
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Delete " + items.size() + " item(s)?")
                .setMessage("This action permanently deletes the selected item(s).")
                .setPositiveButton("Delete", (d, w) -> new Thread(() -> {
                    int ok = 0;
                    for (FileItem item : items) {
                        if (fileManager.deleteFile(item)) ok++;
                    }
                    int finalOk = ok;
                    android.app.Activity activity = getActivity();
                    if (activity != null) {
                        activity.runOnUiThread(() -> {
                            if (!isAdded() || getView() == null) return;
                            Toast.makeText(activity, "Deleted " + finalOk + " item(s).", Toast.LENGTH_SHORT).show();
                            if (adapter != null) adapter.setSelectionMode(false);
                            reloadFiles();
                        });
                    }
                }).start())
                .setNegativeButton("Cancel", null)
                .show();
    }
}

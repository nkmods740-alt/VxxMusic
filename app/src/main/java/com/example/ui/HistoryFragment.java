package com.example.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.R;
import com.example.adapter.TransferAdapter;
import com.example.manager.FileManager;
import com.example.manager.TransferHistoryManager;
import com.example.model.TransferRecord;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.List;

public class HistoryFragment extends Fragment {

    private FileManager fileManager;
    private TransferHistoryManager historyManager;
    private TransferAdapter historyAdapter;
    private View cardEmpty;
    private RecyclerView rvHistory;
    private TextView tvCountSubtitle;
    private MaterialButton btnClear;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        fileManager = new FileManager(requireContext());
        historyManager = new TransferHistoryManager(requireContext());
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_history, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        cardEmpty = view.findViewById(R.id.card_history_empty);
        rvHistory = view.findViewById(R.id.rv_transfer_history);
        tvCountSubtitle = view.findViewById(R.id.tv_history_count_subtitle);
        btnClear = view.findViewById(R.id.btn_clear_history);

        historyAdapter = new TransferAdapter(fileManager);
        rvHistory.setLayoutManager(new LinearLayoutManager(requireContext()));
        rvHistory.setAdapter(historyAdapter);

        btnClear.setOnClickListener(v -> new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Clear Transfer History?")
                .setMessage("Remove all locally saved send and receive records from this device?")
                .setPositiveButton("Clear", (d, w) -> {
                    historyManager.clearHistory();
                    refreshHistory();
                })
                .setNegativeButton("Cancel", null)
                .show());

        refreshHistory();
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshHistory();
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (!hidden && isAdded()) {
            refreshHistory();
        }
    }

    public void refreshHistory() {
        if (!isAdded() || historyAdapter == null) return;
        List<TransferRecord> records = historyManager.getHistory();
        historyAdapter.setRecords(records);

        boolean empty = records.isEmpty();
        if (cardEmpty != null) cardEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (rvHistory != null) rvHistory.setVisibility(empty ? View.GONE : View.VISIBLE);
        if (btnClear != null) btnClear.setEnabled(!empty);
        if (tvCountSubtitle != null) {
            int count = records.size();
            tvCountSubtitle.setText(count + " recorded transfer" + (count == 1 ? "" : "s"));
        }
    }
}

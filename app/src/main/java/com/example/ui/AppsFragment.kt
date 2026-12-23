package com.example.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.data.AppManagerHelper
import com.example.data.LockSessionManager
import com.example.data.SecurityLogStore
import com.example.data.VxxPrefs
import com.example.security.SecurityManager
import com.example.service.AppLockMonitorService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppsFragment : Fragment() {

    private enum class FilterMode { ALL, LOCKED, UNLOCKED }

    private lateinit var prefs: VxxPrefs
    private lateinit var adapter: AppsAdapter
    private lateinit var tvStats: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var progress: ProgressBar
    private lateinit var permBanner: LinearLayout
    private lateinit var batchBar: LinearLayout
    private lateinit var tvSelectedCount: TextView
    private lateinit var etSearch: EditText

    private lateinit var chipAll: TextView
    private lateinit var chipLocked: TextView
    private lateinit var chipUnlocked: TextView

    private var allApps: List<AppManagerHelper.AppItem> = emptyList()
    private var filterMode = FilterMode.ALL

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_apps, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = VxxPrefs(requireContext())

        tvStats = view.findViewById(R.id.apps_stats_text)
        tvEmpty = view.findViewById(R.id.apps_empty_text)
        progress = view.findViewById(R.id.apps_loading)
        permBanner = view.findViewById(R.id.apps_perm_banner)
        batchBar = view.findViewById(R.id.apps_batch_bar)
        tvSelectedCount = view.findViewById(R.id.apps_selected_count)
        etSearch = view.findViewById(R.id.apps_search_input)

        chipAll = view.findViewById(R.id.chip_filter_all)
        chipLocked = view.findViewById(R.id.chip_filter_locked)
        chipUnlocked = view.findViewById(R.id.chip_filter_unlocked)
        val chipSelectAll = view.findViewById<TextView>(R.id.chip_select_all)

        val recycler = view.findViewById<RecyclerView>(R.id.apps_recycler)
        recycler.layoutManager = LinearLayoutManager(requireContext())
        adapter = AppsAdapter(
            onToggleLock = { item -> requestToggleSingleApp(item) },
            onSelectionChanged = { updateBatchBar() }
        )
        recycler.adapter = adapter

        view.findViewById<TextView>(R.id.btn_apps_refresh).setOnClickListener { loadInstalledApps() }
        view.findViewById<TextView>(R.id.btn_grant_usage).setOnClickListener {
            openSafeSettings(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        view.findViewById<TextView>(R.id.btn_grant_overlay).setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${requireContext().packageName}")
            )
            openSafeSettings(intent)
        }

        chipAll.setOnClickListener { setFilter(FilterMode.ALL) }
        chipLocked.setOnClickListener { setFilter(FilterMode.LOCKED) }
        chipUnlocked.setOnClickListener { setFilter(FilterMode.UNLOCKED) }

        chipSelectAll.setOnClickListener {
            val visible = adapter.getCurrentItems()
            val allSelected = visible.isNotEmpty() && visible.all { it.isSelected }
            visible.forEach { it.isSelected = !allSelected }
            adapter.notifyDataSetChanged()
            updateBatchBar()
        }

        view.findViewById<TextView>(R.id.btn_batch_clear).setOnClickListener {
            allApps.forEach { it.isSelected = false }
            adapter.notifyDataSetChanged()
            updateBatchBar()
        }

        view.findViewById<TextView>(R.id.btn_batch_lock).setOnClickListener {
            requestBatchChange(lock = true)
        }

        view.findViewById<TextView>(R.id.btn_batch_unlock).setOnClickListener {
            requestBatchChange(lock = false)
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                applyFilterAndSearch()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        loadInstalledApps()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionBanner()
    }

    private fun refreshPermissionBanner() {
        val ctx = context ?: return
        val hasUsage = AppManagerHelper.hasUsageAccessPermission(ctx)
        val hasOverlay = AppManagerHelper.hasOverlayPermission(ctx)
        permBanner.visibility = if (hasUsage && hasOverlay) View.GONE else View.VISIBLE
        if (hasUsage && com.example.security.SecurityManager(ctx).isPinSet && prefs.lockedPackages.isNotEmpty() && !AppLockMonitorService.isServiceRunning) {
            prefs.setMonitorEnabled(true)
            AppLockMonitorService.startIfPermitted(ctx)
        }
    }

    private fun loadInstalledApps() {
        val ctx = context ?: return
        progress.visibility = View.VISIBLE
        tvEmpty.visibility = View.GONE
        tvStats.text = getString(R.string.apps_loading)

        viewLifecycleOwner.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                AppManagerHelper.pruneSystemAppsFromLocked(ctx, prefs)
                AppManagerHelper.loadLaunchableApps(
                    ctx,
                    prefs.lockedPackages,
                    true
                )
            }
            if (!isAdded) return@launch
            allApps = loaded
            progress.visibility = View.GONE
            applyFilterAndSearch()
        }
    }

    private fun setFilter(mode: FilterMode) {
        filterMode = mode
        updateChipStyles()
        applyFilterAndSearch()
    }

    private fun updateChipStyles() {
        val ctx = requireContext()
        val accentOn = ContextCompat.getColor(ctx, R.color.vxx_accent_on)
        val accentInk = ContextCompat.getColor(ctx, R.color.vxx_accent_ink)

        fun styleChip(tv: TextView, active: Boolean) {
            tv.setBackgroundResource(if (active) R.drawable.bg_neon_button else R.drawable.bg_outlined_neon)
            tv.setTextColor(if (active) accentOn else accentInk)
        }
        styleChip(chipAll, filterMode == FilterMode.ALL)
        styleChip(chipLocked, filterMode == FilterMode.LOCKED)
        styleChip(chipUnlocked, filterMode == FilterMode.UNLOCKED)
    }

    private fun applyFilterAndSearch() {
        val query = etSearch.text?.toString().orEmpty().trim().lowercase()
        val filtered = allApps.filter { app ->
            val matchesMode = when (filterMode) {
                FilterMode.ALL -> true
                FilterMode.LOCKED -> app.isLocked
                FilterMode.UNLOCKED -> !app.isLocked
            }
            val matchesQuery = query.isEmpty() ||
                app.appName.lowercase().contains(query) ||
                app.packageName.lowercase().contains(query)
            matchesMode && matchesQuery
        }

        val lockedCount = allApps.count { it.isLocked }
        tvStats.text = "${allApps.size} APPS · $lockedCount LOCKED"
        adapter.submitList(filtered)
        tvEmpty.visibility = if (filtered.isEmpty() && progress.visibility == View.GONE) View.VISIBLE else View.GONE
        updateBatchBar()
    }

    private fun updateBatchBar() {
        val selectedCount = allApps.count { it.isSelected }
        batchBar.visibility = if (selectedCount > 0) View.VISIBLE else View.GONE
        tvSelectedCount.text = "$selectedCount SELECTED"
    }

    private fun requestToggleSingleApp(item: AppManagerHelper.AppItem) {
        val ctx = context ?: return
        val nextLocked = !item.isLocked
        if (nextLocked && AppManagerHelper.isSystemApp(ctx, item.packageName)) {
            Toast.makeText(ctx, "System apps cannot be locked.", Toast.LENGTH_SHORT).show()
            return
        }
        val actionLabel = if (nextLocked) "LOCK APP" else "UNLOCK APP"
        PinAuthHelper.requirePin(
            context = ctx,
            title = actionLabel,
            subtitle = "Authenticate to ${if (nextLocked) "protect" else "remove lock on"} ${item.appName}."
        ) {
            if (!isAdded) return@requirePin
            val safeCtx = context ?: return@requirePin
            item.isLocked = nextLocked
            prefs.setPackageLocked(item.packageName, nextLocked)
            if (!nextLocked) {
                LockSessionManager.removeSession(item.packageName)
            }
            SecurityLogStore(safeCtx).addLog(
                SecurityLogStore.LEVEL_INFO,
                "${if (nextLocked) "Locked" else "Unlocked"} ${item.appName}"
            )
            onLockSetChanged()
            applyFilterAndSearch()
            Toast.makeText(
                safeCtx,
                "${item.appName} ${if (nextLocked) "LOCKED" else "UNLOCKED"}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun requestBatchChange(lock: Boolean) {
        val ctx = context ?: return
        val selected = allApps.filter { it.isSelected && !(lock && AppManagerHelper.isSystemApp(ctx, it.packageName)) }
        if (selected.isEmpty()) return
        PinAuthHelper.requirePin(
            context = ctx,
            title = if (lock) "LOCK ${selected.size} APPS" else "UNLOCK ${selected.size} APPS",
            subtitle = "Owner PIN required for batch protection change."
        ) {
            if (!isAdded) return@requirePin
            val safeCtx = context ?: return@requirePin
            val current = prefs.lockedPackages
            selected.forEach { app ->
                app.isLocked = lock
                app.isSelected = false
                if (lock) {
                    current.add(app.packageName)
                } else {
                    current.remove(app.packageName)
                    LockSessionManager.removeSession(app.packageName)
                }
            }
            prefs.setLockedPackages(current)
            SecurityLogStore(safeCtx).addLog(
                SecurityLogStore.LEVEL_INFO,
                "Batch ${if (lock) "locked" else "unlocked"} ${selected.size} apps"
            )
            onLockSetChanged()
            applyFilterAndSearch()
            Toast.makeText(
                safeCtx,
                "${selected.size} apps ${if (lock) "locked" else "unlocked"}.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun onLockSetChanged() {
        val ctx = context ?: return
        if (prefs.lockedPackages.isNotEmpty() &&
            SecurityManager(ctx).isPinSet &&
            AppManagerHelper.hasUsageAccessPermission(ctx)
        ) {
            prefs.setMonitorEnabled(true)
            AppLockMonitorService.startIfPermitted(ctx)
        }
        AppLockMonitorService.updateNotificationIfRunning(ctx)
    }

    private fun openSafeSettings(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(requireContext(), "Unable to open system settings screen.", Toast.LENGTH_SHORT).show()
        }
    }
}

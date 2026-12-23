package com.example.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.data.AppManagerHelper

class AppsAdapter(
    private val onToggleLock: (AppManagerHelper.AppItem) -> Unit,
    private val onSelectionChanged: () -> Unit
) : RecyclerView.Adapter<AppsAdapter.AppVH>() {

    private var items: List<AppManagerHelper.AppItem> = emptyList()

    fun submitList(newItems: List<AppManagerHelper.AppItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    fun getCurrentItems(): List<AppManagerHelper.AppItem> = items

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppVH {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_app_row, parent, false)
        return AppVH(view)
    }

    override fun onBindViewHolder(holder: AppVH, position: Int) {
        val item = items[position]
        val ctx = holder.itemView.context

        holder.tvName.text = item.appName
        holder.tvPkg.text = item.packageName
        if (item.icon != null) {
            holder.ivIcon.setImageDrawable(item.icon)
        } else {
            holder.ivIcon.setImageResource(R.drawable.ic_apps_fallback)
        }

        holder.cbSelect.setOnCheckedChangeListener(null)
        holder.cbSelect.isChecked = item.isSelected
        holder.cbSelect.setOnCheckedChangeListener { _, isChecked ->
            item.isSelected = isChecked
            onSelectionChanged()
        }

        if (item.isLocked) {
            holder.tvBadge.text = "● LOCKED"
            holder.tvBadge.setTextColor(ContextCompat.getColor(ctx, R.color.vxx_accent_ink))
            holder.btnLock.setImageResource(R.drawable.ic_lock_closed)
            holder.btnLock.contentDescription = "Unlock ${item.appName}"
        } else {
            holder.tvBadge.text = "○ OPEN"
            holder.tvBadge.setTextColor(ContextCompat.getColor(ctx, R.color.vxx_text_secondary))
            holder.btnLock.setImageResource(R.drawable.ic_lock_open)
            holder.btnLock.contentDescription = "Lock ${item.appName}"
        }

        holder.btnLock.setOnClickListener { onToggleLock(item) }
        holder.itemView.setOnClickListener {
            item.isSelected = !item.isSelected
            holder.cbSelect.isChecked = item.isSelected
            onSelectionChanged()
        }
    }

    override fun getItemCount(): Int = items.size

    class AppVH(view: View) : RecyclerView.ViewHolder(view) {
        val cbSelect: CheckBox = view.findViewById(R.id.app_checkbox)
        val ivIcon: ImageView = view.findViewById(R.id.app_icon)
        val tvName: TextView = view.findViewById(R.id.app_name)
        val tvPkg: TextView = view.findViewById(R.id.app_pkg)
        val tvBadge: TextView = view.findViewById(R.id.app_lock_badge)
        val btnLock: ImageButton = view.findViewById(R.id.btn_app_lock_toggle)
    }
}

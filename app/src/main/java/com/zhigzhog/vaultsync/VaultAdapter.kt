package com.zhigzhog.vaultsync

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class VaultAdapter(
    private val onToggle: (VaultConfig, Boolean) -> Unit,
    private val onTap: (VaultConfig) -> Unit,
    private val onLongPress: (VaultConfig) -> Unit,
) : RecyclerView.Adapter<VaultAdapter.VH>() {

    private var items = listOf<VaultConfig>()

    fun submit(l: List<VaultConfig>) { items = l; notifyDataSetChanged() }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val name: TextView = v.findViewById(R.id.vaultName)
        val path: TextView = v.findViewById(R.id.vaultPath)
        val status: TextView = v.findViewById(R.id.vaultStatus)
        val enabled: CheckBox = v.findViewById(R.id.vaultEnabled)
    }

    override fun onCreateViewHolder(p: ViewGroup, t: Int) = VH(
        LayoutInflater.from(p.context).inflate(R.layout.item_vault, p, false)
    )

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, i: Int) {
        val v = items[i]
        h.name.text = v.name
        h.path.text = "${v.path}\n${v.remote} (${v.branch}, every ${v.intervalMin}m)"
        h.status.text = v.lastStatus
        h.enabled.setOnCheckedChangeListener(null)
        h.enabled.isChecked = v.enabled
        h.enabled.setOnCheckedChangeListener { _, b -> onToggle(v, b) }
        h.itemView.setOnClickListener { onTap(v) }
        h.itemView.setOnLongClickListener { onLongPress(v); true }
    }
}

package io.nekohasekai.sagernet.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.ActivityNodeSelectDialogBinding
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.widget.OwnBoxWidgetProvider

class NodeSelectDialogActivity : AppCompatActivity() {

    private lateinit var binding: ActivityNodeSelectDialogBinding
    private var displayedNodes = emptyList<ProxyEntity>()
    private lateinit var adapter: NodeAdapter
    private var loadJob: Job? = null
    private var selectedId = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityNodeSelectDialogBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.dialogBackdrop.setOnClickListener { finishWithFade() }
        binding.dialogCard.setOnClickListener { /* prevent dismissal on clicking card */ }
        binding.btnCloseDialog.setOnClickListener { finishWithFade() }

        adapter = NodeAdapter { selectedProxy ->
            selectNode(selectedProxy)
        }
        binding.nodeRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.nodeRecyclerView.adapter = adapter

        loadNodes(-1L, initial = true)
    }

    private fun loadNodes(groupId: Long, initial: Boolean = false) {
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            val groups = if (initial) withContext(Dispatchers.IO) {
                SagerDatabase.groupDao.allGroups().filter { it.ungrouped || !DataStore.isGroupDisabled(it.id) }
            } else null
            val (nodes, selected) = withContext(Dispatchers.IO) {
                val list = when {
                    groupId == -1L -> ProfileManager.getEnabledProfiles()
                    DataStore.isGroupDisabled(groupId) -> emptyList()
                    else -> SagerDatabase.proxyDao.getByGroup(groupId)
                }
                list to DataStore.selectedProxy
            }
            if (groups != null) setupTabs(groups)
            selectedId = selected
            displayedNodes = nodes
            adapter.notifyDataSetChanged()
            binding.emptyHint.visibility = if (nodes.isEmpty()) View.VISIBLE else View.GONE
            binding.nodeRecyclerView.visibility = if (nodes.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun setupTabs(groups: List<ProxyGroup>) = with(binding.groupTabLayout) {
        addTab(newTab().setText(R.string.group_all))
        for (group in groups) addTab(newTab().setText(group.displayName()))
        addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                loadNodes(groups.getOrNull(tab.position - 1)?.id ?: -1L)
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
    }

    private fun selectNode(proxy: ProxyEntity) {
        runOnDefaultDispatcher {
            if (DataStore.selectedProxy != proxy.id) {
                DataStore.selectedProxy = proxy.id
                // Only the running service receives this broadcast and commits currentProfile.
                SagerNet.switchProfileService(proxy.id)
            }
            OwnBoxWidgetProvider.updateWidgets(this@NodeSelectDialogActivity)

            onMainDispatcher {
                finishWithFade()
            }
        }
    }

    private fun finishWithFade() {
        finish()
        overridePendingTransition(0, android.R.anim.fade_out)
    }

    inner class NodeAdapter(
        private val onClick: (ProxyEntity) -> Unit
    ) : RecyclerView.Adapter<NodeAdapter.VH>() {

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val root: View = view.findViewById(R.id.node_item_root)
            val name: TextView = view.findViewById(R.id.node_name)
            val type: TextView = view.findViewById(R.id.node_type)
            val ping: TextView = view.findViewById(R.id.node_ping)
            val checkIcon: ImageView = view.findViewById(R.id.node_check_icon)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_dialog_node, parent, false)
            return VH(view)
        }

        @SuppressLint("SetTextI18n")
        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = displayedNodes[position]
            val isSelected = item.id == selectedId

            holder.name.text = item.displayName()
            holder.type.text = item.typeLabel(holder.type.context)

            if (item.ping > 0) {
                val color = when {
                    item.ping < 150 -> "#10B981"
                    item.ping < 350 -> "#F59E0B"
                    else -> "#EF4444"
                }
                holder.ping.text = "${item.ping}ms 🟢"
                holder.ping.setTextColor(Color.parseColor(color))
            } else {
                holder.ping.text = "— ⚪"
                holder.ping.setTextColor(Color.parseColor("#94A3B8"))
            }

            if (isSelected) {
                holder.root.setBackgroundResource(R.drawable.bg_item_node_selected)
                holder.checkIcon.visibility = View.VISIBLE
            } else {
                holder.root.setBackgroundResource(R.drawable.bg_item_node_normal)
                holder.checkIcon.visibility = View.GONE
            }

            holder.root.setOnClickListener {
                onClick(item)
            }
        }

        override fun getItemCount() = displayedNodes.size
    }
}

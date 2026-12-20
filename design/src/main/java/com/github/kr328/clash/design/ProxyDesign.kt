package com.github.kr328.clash.design

import android.content.Context
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import com.github.kr328.clash.design.component.ProxyViewState
import android.content.res.ColorStateList
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.design.adapter.ProxyAdapter
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.databinding.DesignProxyBinding
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.util.applyFrom
import com.github.kr328.clash.design.util.invalidateChildren
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.design.util.root
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ProxyDesign(
    context: Context,
    private val groupNames: List<String>,
    private val uiStore: UiStore,
    private val simplified: Boolean,
) : Design<ProxyDesign.Request>(context) {
    sealed class Request {
        object ReloadAll : Request()
        object ReLaunch : Request()
        data class PatchMode(val mode: TunnelState.Mode?) : Request()
        data class Reload(val index: Int) : Request()
        data class Select(val index: Int, val name: String) : Request()
        data class UrlTest(val index: Int) : Request()
    }

    private val binding = DesignProxyBinding
        .inflate(context.layoutInflater, context.root, false)

    private var config = ProxyViewConfig(context, uiStore.proxyLine)

    private data class GroupSection(
        val header: TextView,
        val recyclerView: RecyclerView,
        val adapter: ProxyAdapter,
        var expanded: Boolean,
        var allNodes: List<ProxyViewState> = emptyList(),
        var urlTesting: Boolean = false,
    )

    private val sections = mutableListOf<GroupSection>()
    private var activeGroupIndex = 0

    override val root: View = binding.root

    suspend fun updateGroup(
        position: Int,
        proxies: List<Proxy>,
        selectable: Boolean,
        parent: ProxyState,
        links: Map<String, ProxyState>
    ) {
        val states = withContext(Dispatchers.Default) {
            proxies.map {
                val link = if (it.type.group) links[it.name] else null

                com.github.kr328.clash.design.component.ProxyViewState(config, it, parent, link)
            }
        }

        withContext(Dispatchers.Main) {
            sections[position].apply {
                adapter.selectable = selectable
                allNodes = states
                present(this)
                urlTesting = false
                recyclerView.invalidateChildren()
            }
            updateUrlTestButtonStatus()
        }
    }

    suspend fun requestRedrawVisible() {
        withContext(Dispatchers.Main) {
            sections.forEach {
                if (it.expanded) {
                    it.recyclerView.invalidateChildren()
                }
            }
        }
    }

    private val prefs = context.getSharedPreferences("node-display", Context.MODE_PRIVATE)
    private var single = prefs.getBoolean("single", context.resources.configuration.screenWidthDp < 360)
    private var sort = prefs.getInt("order", 0).coerceIn(0, 3)
    private val stars = prefs.getStringSet("stars", emptySet()).orEmpty().toMutableSet()
    private var search = ""
    private val orders = listOf("原始顺序", "按延迟", "只看收藏", "最近使用")

    private fun present(section: GroupSection) {
        val recent = prefs.getString("recent", "").orEmpty().split('\u0000')
        val matches = section.allNodes.filter { it.proxy.name.contains(search, true) }
        section.adapter.starred = stars
        section.adapter.states = when (sort) {
            1 -> matches.sortedBy { it.proxy.delay.takeIf { ms -> ms in 1..65534 } ?: Int.MAX_VALUE }
            2 -> matches.filter { it.proxy.name in stars }
            3 -> matches.filter { it.proxy.name in recent }.sortedBy { recent.indexOf(it.proxy.name) }
            else -> matches
        }
        section.adapter.notifyDataSetChanged()
    }

    fun remember(name: String) {
        val recent = prefs.getString("recent", "").orEmpty().split('\u0000')
        prefs.edit().putString("recent", (listOf(name) + recent).distinct().take(8).joinToString("\u0000")).apply()
        if (sort == 3) sections.forEach(::present)
    }

    private fun installTools() {
        val container = binding.groupsContainer
        val tools = LinearLayout(context)
        val input = EditText(context).apply {
            hint = "搜索节点或地区 · 长按节点收藏"
            textSize = 14f
            setSingleLine()
            doAfterTextChanged {
                search = it.toString().trim()
                sections.forEach(::present)
            }
        }
        fun action(label: String, click: Button.() -> Unit) {
            tools.addView(Button(context).apply {
                text = label
                textSize = 13f
                setOnClickListener { click() }
            })
        }
        action(if (single) "切双列" else "切单列") {
            single = !single
            prefs.edit().putBoolean("single", single).apply()
            text = if (single) "切双列" else "切单列"
            val scroll = binding.groupsScrollView
            val before = scroll.scrollY
            sections.forEach { (it.recyclerView.layoutManager as GridLayoutManager).spanCount = if (single) 1 else 2 }
            scroll.post { scroll.scrollTo(0, before) }
        }
        action(orders[sort]) {
            sort = (sort + 1) % orders.size
            text = orders[sort]
            prefs.edit().putInt("order", sort).apply()
            sections.forEach(::present)
            if (sections.all { it.adapter.states.isEmpty() }) {
                Toast.makeText(context, "暂无匹配节点，再点一次切换排序", Toast.LENGTH_SHORT).show()
            }
        }
        action("当前节点") {
            input.setText("")
            sort = 0
            prefs.edit().putInt("order", 0).apply()
            (tools.getChildAt(1) as Button).text = orders[0]
            sections.forEach(::present)
            val section = sections.getOrNull(activeGroupIndex) ?: return@action
            val index = section.allNodes.indexOfFirst { it.update(true); it.selected }
            if (index < 0) return@action
            section.expanded = true
            section.recyclerView.visibility = View.VISIBLE
            refreshGroupHeaders()
            section.recyclerView.post {
                val row = section.recyclerView.layoutManager?.findViewByPosition(index)
                binding.groupsScrollView.smoothScrollTo(0, section.recyclerView.top + (row?.top ?: 0))
            }
        }
        container.addView(input)
        container.addView(HorizontalScrollView(context).apply { addView(tools) })
    }

    init {
        binding.self = this

        binding.activityBarLayout.applyFrom(context)

        if (groupNames.isEmpty()) {
            binding.emptyView.visibility = View.VISIBLE

            binding.urlTestView.visibility = View.GONE
            binding.urlTestFloatView.visibility = View.GONE
            binding.groupsScrollView.visibility = View.GONE
        } else {
            binding.urlTestFloatView.supportImageTintList = ColorStateList.valueOf(
                context.resolveThemedColor(com.google.android.material.R.attr.colorOnPrimary)
            )

            installTools()
            val initialPosition = if (simplified) {
                0
            } else {
                groupNames.indexOf(uiStore.proxyLastGroup)
                    .takeIf { it >= 0 }
                    ?: 0
            }

            groupNames.forEachIndexed { index, name ->
                addGroupSection(index, name, simplified || index == initialPosition)
            }

            activeGroupIndex = initialPosition
            updateUrlTestButtonStatus()
        }
    }

    fun requestUrlTesting() {
        sections.getOrNull(activeGroupIndex)?.urlTesting = true

        requests.trySend(Request.UrlTest(activeGroupIndex))

        updateUrlTestButtonStatus()
    }

    private fun addGroupSection(index: Int, name: String, expanded: Boolean) {
        val header = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                52.dp
            ).apply {
                topMargin = 8.dp
                bottomMargin = 4.dp
            }
            background = ContextCompat.getDrawable(context, R.drawable.bg_sxy_action)
            setPadding(18.dp, 0, 18.dp, 0)
            gravity = android.view.Gravity.CENTER_VERTICAL
            textSize = 16f
            setTextColor(ContextCompat.getColor(context, R.color.sxy_text_soft))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }

        val adapter = ProxyAdapter(config) { proxyName ->
            activeGroupIndex = index
            requests.trySend(Request.Select(index, proxyName))
        }

        adapter.favorite = { node ->
            val added = stars.add(node)
            if (!added) stars.remove(node)
            prefs.edit().putStringSet("stars", stars.toSet()).apply()
            sections.forEach(::present)
            Toast.makeText(context, if (added) "已收藏 $node" else "已取消收藏 $node", Toast.LENGTH_SHORT).show()
        }
        val recyclerView = RecyclerView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 8.dp
            }
            layoutManager = GridLayoutManager(context, if (single) 1 else 2)
            isNestedScrollingEnabled = false
            clipToPadding = false
            this.adapter = adapter
            visibility = if (expanded) View.VISIBLE else View.GONE
        }

        val section = GroupSection(header, recyclerView, adapter, expanded)
        sections += section

        if (!simplified) {
            header.setOnClickListener {
                activeGroupIndex = index
                section.expanded = !section.expanded
                recyclerView.visibility = if (section.expanded) View.VISIBLE else View.GONE
                uiStore.proxyLastGroup = name
                refreshGroupHeaders()
                updateUrlTestButtonStatus()
            }
        }

        binding.groupsContainer.addView(header)
        binding.groupsContainer.addView(recyclerView)
        refreshGroupHeaders()
    }

    private fun refreshGroupHeaders() {
        sections.forEachIndexed { index, section ->
            section.header.text = if (simplified) {
                context.getString(R.string.managed_nodes_title)
            } else {
                val marker = if (section.expanded) "v" else ">"
                "$marker  ${groupNames[index]}"
            }
        }
    }

    private fun updateUrlTestButtonStatus() {
        val testing = sections.getOrNull(activeGroupIndex)?.urlTesting == true

        if (testing) {
            binding.urlTestFloatView.hide()
        } else {
            binding.urlTestFloatView.show()
        }

        if (testing) {
            binding.urlTestView.visibility = View.GONE
            binding.urlTestProgressView.visibility = View.VISIBLE
        } else {
            binding.urlTestView.visibility = View.VISIBLE
            binding.urlTestProgressView.visibility = View.GONE
        }
    }

    private val Int.dp: Int
        get() = (this * context.resources.displayMetrics.density).toInt()
}

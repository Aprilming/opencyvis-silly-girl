package ai.sillygirl.ui

import android.os.Bundle
import android.view.View
import ai.sillygirl.BaseActivity
import androidx.fragment.app.Fragment
import ai.sillygirl.R
import com.google.android.material.tabs.TabLayout

/**
 * Unified "Agent" ("智能体") hub combining Memory, Skills, and MCP into three tabs.
 */
class AgentHubActivity : BaseActivity() {

    companion object {
        private const val TAG_MEMORY = "tab_memory"
        private const val TAG_SKILLS = "tab_skills"
        private const val TAG_MCP = "tab_mcp"
        const val EXTRA_INITIAL_TAB = "initial_tab"
        const val TAB_MEMORY = 0
        const val TAB_SKILLS = 1
        const val TAB_MCP = 2
    }

    private lateinit var memoryFragment: MemoryFragment
    private lateinit var skillsFragment: SkillsFragment
    private lateinit var mcpFragment: McpFragment
    private var activeTab = TAB_MEMORY

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_agent_hub)

        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        findViewById<View>(R.id.btn_add).setOnClickListener {
            when (activeTab) {
                TAB_MEMORY -> memoryFragment.triggerAdd()
                TAB_SKILLS -> skillsFragment.triggerAdd()
                TAB_MCP -> mcpFragment.triggerAdd()
            }
        }

        val fm = supportFragmentManager
        if (savedInstanceState == null) {
            memoryFragment = MemoryFragment.newInstance(embedded = true)
            skillsFragment = SkillsFragment.newInstance(embedded = true)
            mcpFragment = McpFragment.newInstance(embedded = true)
            fm.beginTransaction()
                .add(R.id.agent_tab_container, memoryFragment, TAG_MEMORY)
                .add(R.id.agent_tab_container, skillsFragment, TAG_SKILLS)
                .add(R.id.agent_tab_container, mcpFragment, TAG_MCP)
                .hide(skillsFragment)
                .hide(mcpFragment)
                .commit()
        } else {
            memoryFragment = (fm.findFragmentByTag(TAG_MEMORY) as? MemoryFragment)
                ?: MemoryFragment.newInstance(embedded = true)
            skillsFragment = (fm.findFragmentByTag(TAG_SKILLS) as? SkillsFragment)
                ?: SkillsFragment.newInstance(embedded = true)
            mcpFragment = (fm.findFragmentByTag(TAG_MCP) as? McpFragment)
                ?: McpFragment.newInstance(embedded = true)
        }

        val initialTab = intent.getIntExtra(EXTRA_INITIAL_TAB, TAB_MEMORY)
            .coerceIn(TAB_MEMORY, TAB_MCP)

        val tabLayout = findViewById<TabLayout>(R.id.tab_agent_hub)
        tabLayout.addTab(tabLayout.newTab().setText(R.string.memory_title))
        tabLayout.addTab(tabLayout.newTab().setText(R.string.skills_title))
        tabLayout.addTab(tabLayout.newTab().setText(R.string.mcp_title))
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                switchToTab(tab.position)
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })

        if (initialTab != TAB_MEMORY) {
            tabLayout.getTabAt(initialTab)?.select()
        } else {
            switchToTab(TAB_MEMORY)
        }
    }

    private fun switchToTab(position: Int) {
        activeTab = position
        val all: List<Fragment> = listOf(memoryFragment, skillsFragment, mcpFragment)
        val target = all.getOrElse(position) { memoryFragment }
        val tx = supportFragmentManager.beginTransaction()
        for (frag in all) {
            if (frag === target) tx.show(frag) else tx.hide(frag)
        }
        tx.commit()
    }
}

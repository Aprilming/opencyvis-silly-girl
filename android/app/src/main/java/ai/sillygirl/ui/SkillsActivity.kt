package ai.sillygirl.ui

import android.os.Bundle
import ai.sillygirl.BaseActivity

class SkillsActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, SkillsFragment.newInstance(embedded = false))
                .commit()
        }
    }
}

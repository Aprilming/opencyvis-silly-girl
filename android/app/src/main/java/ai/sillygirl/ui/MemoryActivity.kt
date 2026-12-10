package ai.sillygirl.ui

import android.os.Bundle
import ai.sillygirl.BaseActivity
import ai.sillygirl.R

class MemoryActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, MemoryFragment.newInstance(embedded = false))
                .commit()
        }
    }
}

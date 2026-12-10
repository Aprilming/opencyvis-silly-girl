package ai.sillygirl.ui

import android.os.Bundle
import ai.sillygirl.BaseActivity

class McpActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, McpFragment.newInstance(embedded = false))
                .commit()
        }
    }
}

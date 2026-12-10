package ai.sillygirl

import android.content.Context
import androidx.appcompat.app.AppCompatActivity
import ai.sillygirl.config.ConfigRepository

/**
 * Base activity that applies the user-configured font scale and recreates
 * resumed activities if the font size preference changed while they were paused.
 */
open class BaseActivity : AppCompatActivity() {

    private var appliedFontSizeMode: String? = null
    private var appliedDisplayScaleMode: String? = null

    override fun attachBaseContext(newBase: Context) {
        val fontMode = ConfigRepository.readFontSize(newBase)
        val scaleMode = ConfigRepository.readDisplayScale(newBase)
        appliedFontSizeMode = fontMode
        appliedDisplayScaleMode = scaleMode
        super.attachBaseContext(
            ConfigRepository.wrapContextWithUiScale(newBase, fontMode, scaleMode)
        )
    }

    override fun onResume() {
        super.onResume()
        val currentFont = ConfigRepository.readFontSize(this)
        val currentScale = ConfigRepository.readDisplayScale(this)
        if ((appliedFontSizeMode != null && currentFont != appliedFontSizeMode) ||
            (appliedDisplayScaleMode != null && currentScale != appliedDisplayScaleMode)
        ) {
            recreate()
        }
    }
}

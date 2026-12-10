package ai.sillygirl.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import ai.sillygirl.BaseActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import ai.sillygirl.R
import ai.sillygirl.soul.SoulBodyLimitCheck
import ai.sillygirl.soul.SoulFile
import ai.sillygirl.soul.SoulIcon
import ai.sillygirl.soul.SoulMDParser
import ai.sillygirl.soul.SoulMetadata
import ai.sillygirl.soul.SoulPreset
import ai.sillygirl.soul.SoulPresets
import ai.sillygirl.soul.SoulStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SoulSettingsActivity : BaseActivity() {

    private lateinit var btnSave: TextView
    private lateinit var btnRestoreDefault: View
    private lateinit var btnIconPicker: View
    private lateinit var textPreviewEmoji: TextView
    private lateinit var imagePreviewIcon: ImageView
    private lateinit var textPreviewName: TextView
    private lateinit var textPreviewStyle: TextView
    private lateinit var editName: EditText
    private lateinit var editStyle: EditText
    private lateinit var pillLangAuto: TextView
    private lateinit var pillLangZh: TextView
    private lateinit var pillLangEn: TextView
    private lateinit var langPills: List<Pair<String, TextView>>
    private lateinit var textBodyCounter: TextView
    private lateinit var editBody: EditText
    private lateinit var textBodyError: TextView
    private lateinit var containerSoulPresets: LinearLayout
    private val presetPills = mutableListOf<Pair<SoulPreset, TextView>>()

    private var preservedEmoji: String = ""
    private var currentIcon: String = ""
    private var currentLang: String = "auto"
    private var baseline: SoulFile? = null
    private var loaded = false
    private var suppressWatchers = false

    private val imagePicker = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val bmp = runCatching {
                    contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                }.getOrNull()
                if (bmp == null) {
                    SoulIcon.EncodeResult.Failure(SoulIcon.Rejection.UNREADABLE)
                } else {
                    SoulIcon.encode(bmp)
                }
            }
            when (result) {
                is SoulIcon.EncodeResult.Success -> {
                    currentIcon = result.dataUri
                    renderIcon()
                    updateDirtyAndValidation()
                }
                is SoulIcon.EncodeResult.Failure -> {
                    val msg = when (result.reason) {
                        SoulIcon.Rejection.TOO_LARGE -> getString(R.string.soul_icon_error_too_large)
                        SoulIcon.Rejection.UNREADABLE -> getString(R.string.soul_icon_error_unreadable)
                    }
                    AlertDialog.Builder(this@SoulSettingsActivity)
                        .setTitle(R.string.soul_save_error_title)
                        .setMessage(msg)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_soul_settings)

        btnSave = findViewById(R.id.btn_save)
        btnRestoreDefault = findViewById(R.id.btn_restore_default)
        btnIconPicker = findViewById(R.id.btn_icon_picker)
        textPreviewEmoji = findViewById(R.id.text_preview_emoji)
        imagePreviewIcon = findViewById(R.id.image_preview_icon)
        textPreviewName = findViewById(R.id.text_preview_name)
        textPreviewStyle = findViewById(R.id.text_preview_style)
        editName = findViewById(R.id.edit_name)
        editStyle = findViewById(R.id.edit_style)
        pillLangAuto = findViewById(R.id.pill_lang_auto)
        pillLangZh = findViewById(R.id.pill_lang_zh)
        pillLangEn = findViewById(R.id.pill_lang_en)
        langPills = listOf(
            "auto" to pillLangAuto,
            "zh" to pillLangZh,
            "en" to pillLangEn,
        )
        textBodyCounter = findViewById(R.id.text_body_counter)
        editBody = findViewById(R.id.edit_body)
        textBodyError = findViewById(R.id.text_body_error)
        containerSoulPresets = findViewById(R.id.container_soul_presets)
        setupPresetPills()

        findViewById<View>(R.id.btn_back).setOnClickListener { attemptBack() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                attemptBack()
            }
        })

        btnSave.setOnClickListener { save() }
        btnRestoreDefault.setOnClickListener { confirmRestoreDefault() }
        btnIconPicker.setOnClickListener { showIconMenu() }

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (suppressWatchers) return
                renderPreviewText()
                renderPresetPills()
                updateDirtyAndValidation()
            }
            override fun afterTextChanged(s: Editable?) {}
        }
        editName.addTextChangedListener(watcher)
        editStyle.addTextChangedListener(watcher)
        editBody.addTextChangedListener(watcher)

        langPills.forEach { (lang, view) ->
            view.setOnClickListener {
                if (suppressWatchers || currentLang.equals(lang, ignoreCase = true)) return@setOnClickListener
                currentLang = lang
                renderLangPills()
                updateDirtyAndValidation()
            }
        }

        loadSoul()
    }

    private fun loadSoul() {
        lifecycleScope.launch {
            val parsed = withContext(Dispatchers.IO) {
                SoulStore.ensureExists(this@SoulSettingsActivity)
                SoulStore.load(this@SoulSettingsActivity)
                    ?: SoulMDParser.parse(SoulStore.defaultContent())
            }
            applyFileToUi(parsed, asBaseline = true)
            loaded = true
            updateDirtyAndValidation()
        }
    }

    private fun applyFileToUi(file: SoulFile, asBaseline: Boolean) {
        suppressWatchers = true
        val meta = file.metadata
        val normalizedName = meta.name.ifBlank { SoulMetadata.defaultName() }
        val normalizedLang = meta.lang.ifBlank { "auto" }

        preservedEmoji = meta.emoji
        currentIcon = meta.icon
        currentLang = normalizedLang

        editName.setText(normalizedName)
        editStyle.setText(meta.style)
        editBody.setText(file.body)

        renderLangPills()

        if (asBaseline) {
            baseline = SoulFile(
                metadata = SoulMetadata(
                    name = normalizedName,
                    emoji = meta.emoji,
                    icon = meta.icon,
                    style = meta.style,
                    lang = normalizedLang,
                ),
                body = file.body,
            )
        }
        suppressWatchers = false

        renderIcon()
        renderPreviewText()
        renderPresetPills()
        updateDirtyAndValidation()
    }

    private fun currentSoulFile(): SoulFile {
        val name = editName.text.toString().trim().ifBlank { SoulMetadata.defaultName() }
        val style = editStyle.text.toString().trim()
        val body = editBody.text.toString()
        return SoulFile(
            metadata = SoulMetadata(
                name = name,
                emoji = preservedEmoji,
                icon = currentIcon,
                style = style,
                lang = currentLang.ifBlank { "auto" },
            ),
            body = body,
        )
    }

    private fun isDirty(): Boolean =
        loaded && baseline != null && currentSoulFile() != baseline

    private fun renderLangPills() {
        val activeLang = when (currentLang.lowercase()) {
            "zh" -> "zh"
            "en" -> "en"
            else -> "auto"
        }
        val activeColor = ContextCompat.getColor(this, R.color.settings_accent)
        val normalColor = ContextCompat.getColor(this, R.color.settings_summary)
        langPills.forEach { (lang, view) ->
            val selected = lang == activeLang
            view.setBackgroundResource(
                if (selected) R.drawable.bg_ai_pill_selected else R.drawable.bg_ai_pill_unselected
            )
            view.setTextColor(if (selected) activeColor else normalColor)
        }
    }

    private fun setupPresetPills() {
        containerSoulPresets.removeAllViews()
        presetPills.clear()
        val density = resources.displayMetrics.density
        val heightPx = (36 * density).toInt()
        val padH = (14 * density).toInt()
        val marginEnd = (8 * density).toInt()
        val presets = SoulPresets.all()
        presets.forEachIndexed { index, preset ->
            val pill = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    heightPx,
                ).apply {
                    if (index < presets.lastIndex) this.marginEnd = marginEnd
                }
                setPadding(padH, 0, padH, 0)
                gravity = android.view.Gravity.CENTER
                textSize = 13f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                isClickable = true
                isFocusable = true
                val emoji = preset.file.metadata.icon.ifEmpty { SoulMetadata.DISPLAY_EMOJI }
                text = "$emoji ${preset.label}"
                setOnClickListener {
                    applyFileToUi(preset.file, asBaseline = false)
                }
            }
            containerSoulPresets.addView(pill)
            presetPills.add(preset to pill)
        }
        renderPresetPills()
    }

    private fun renderPresetPills() {
        val cur = currentSoulFile()
        val activeColor = ContextCompat.getColor(this, R.color.settings_accent)
        val normalColor = ContextCompat.getColor(this, R.color.settings_summary)
        presetPills.forEach { (preset, view) ->
            val target = preset.file
            val selected = cur.metadata.name == target.metadata.name &&
                cur.metadata.style == target.metadata.style &&
                cur.body.trim() == target.body.trim()
            view.setBackgroundResource(
                if (selected) R.drawable.bg_ai_pill_selected else R.drawable.bg_ai_pill_unselected
            )
            view.setTextColor(if (selected) activeColor else normalColor)
        }
    }

    private fun renderPreviewText() {
        val name = editName.text.toString().trim().ifBlank { SoulMetadata.defaultName() }
        val style = editStyle.text.toString().trim()
        textPreviewName.text = name
        if (style.isNotEmpty()) {
            textPreviewStyle.text = style
            textPreviewStyle.visibility = View.VISIBLE
        } else {
            textPreviewStyle.visibility = View.GONE
        }
    }

    private fun renderIcon() {
        val icon = currentIcon.trim()
        val bitmap = SoulIcon.decode(icon)
        if (bitmap != null) {
            imagePreviewIcon.setImageBitmap(roundCorners(bitmap))
            imagePreviewIcon.visibility = View.VISIBLE
            textPreviewEmoji.visibility = View.GONE
        } else {
            imagePreviewIcon.visibility = View.GONE
            textPreviewEmoji.visibility = View.VISIBLE
            textPreviewEmoji.text = icon.ifEmpty { SoulMetadata.DISPLAY_EMOJI }
        }
    }

    private fun roundCorners(src: Bitmap): Bitmap {
        val size = minOf(src.width, src.height)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        val radius = size * 0.22f
        canvas.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), radius, radius, paint)
        return out
    }

    private fun updateDirtyAndValidation() {
        val body = editBody.text.toString()
        val check = SoulStore.isOverLimit(body)
        val trimmed = body.trim()
        val mutedColor = ContextCompat.getColor(this, R.color.settings_summary)
        val errorColor = ContextCompat.getColor(this, R.color.color_danger)
        if (trimmed.isEmpty()) {
            textBodyCounter.text = getString(R.string.soul_count_zero)
            textBodyCounter.setTextColor(mutedColor)
            textBodyError.visibility = View.GONE
        } else {
            when (check) {
                is SoulBodyLimitCheck.Ok -> {
                    val cjk = countCjk(trimmed)
                    val total = trimmed.codePointCount(0, trimmed.length)
                    val ratio = if (total > 0) cjk.toDouble() / total else 0.0
                    textBodyCounter.text = if (ratio > SoulStore.CJK_RATIO_THRESHOLD) {
                        getString(R.string.soul_count_chars, total, SoulStore.CHINESE_CHAR_LIMIT)
                    } else {
                        val words = trimmed.split(Regex("\\s+")).count { it.isNotEmpty() }
                        getString(R.string.soul_count_words, words, SoulStore.ENGLISH_WORD_LIMIT)
                    }
                    textBodyCounter.setTextColor(mutedColor)
                    textBodyError.visibility = View.GONE
                }
                is SoulBodyLimitCheck.OverLimitChinese -> {
                    textBodyCounter.text = getString(R.string.soul_count_chars, check.chars, check.cap)
                    textBodyCounter.setTextColor(errorColor)
                    textBodyError.text = getString(
                        R.string.soul_over_limit_chinese,
                        check.chars,
                        check.cap,
                        SoulStore.ENGLISH_WORD_LIMIT,
                    )
                    textBodyError.visibility = View.VISIBLE
                }
                is SoulBodyLimitCheck.OverLimitEnglish -> {
                    textBodyCounter.text = getString(R.string.soul_count_words, check.words, check.cap)
                    textBodyCounter.setTextColor(errorColor)
                    textBodyError.text = getString(
                        R.string.soul_over_limit_english,
                        check.words,
                        check.cap,
                        SoulStore.CHINESE_CHAR_LIMIT,
                    )
                    textBodyError.visibility = View.VISIBLE
                }
            }
        }
        val canSave = loaded && isDirty() && !check.isOverLimit
        btnSave.isEnabled = canSave
        btnSave.alpha = if (canSave) 1.0f else 0.35f
    }

    private fun countCjk(s: String): Int {
        var cjk = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF ||
                cp in 0x3040..0x30FF || cp in 0xAC00..0xD7AF
            ) {
                cjk += 1
            }
            i += Character.charCount(cp)
        }
        return cjk
    }

    private fun showIconMenu() {
        val popup = PopupMenu(this, btnIconPicker)
        popup.menu.add(0, 1, 0, R.string.soul_icon_choose_emoji)
        popup.menu.add(0, 2, 1, R.string.soul_icon_choose_image)
        if (currentIcon.isNotEmpty()) {
            popup.menu.add(0, 3, 2, R.string.soul_icon_use_default)
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showEmojiDialog()
                2 -> imagePicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
                3 -> {
                    currentIcon = ""
                    renderIcon()
                    updateDirtyAndValidation()
                }
            }
            true
        }
        popup.show()
    }

    private fun showEmojiDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.soul_icon_emoji_field)
            if (!SoulIcon.isDataUri(currentIcon)) {
                setText(currentIcon)
            }
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.soul_icon_emoji_title)
            .setView(input)
            .setPositiveButton(R.string.soul_icon_set) { _, _ ->
                currentIcon = input.text.toString().trim().take(8)
                renderIcon()
                updateDirtyAndValidation()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmRestoreDefault() {
        AlertDialog.Builder(this)
            .setTitle(R.string.soul_restore_confirm_title)
            .setMessage(R.string.soul_restore_confirm_body)
            .setPositiveButton(R.string.soul_restore_default) { _, _ ->
                val defaultFile = SoulMDParser.parse(SoulStore.defaultContent())
                applyFileToUi(defaultFile, asBaseline = false)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun save() {
        val file = currentSoulFile()
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    SoulStore.save(this@SoulSettingsActivity, file)
                }
                baseline = file
                Toast.makeText(this@SoulSettingsActivity, R.string.soul_saved, Toast.LENGTH_SHORT).show()
                finish()
            } catch (t: Throwable) {
                AlertDialog.Builder(this@SoulSettingsActivity)
                    .setTitle(R.string.soul_save_error_title)
                    .setMessage(t.message ?: "Save failed")
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
    }

    private fun attemptBack() {
        if (!isDirty()) {
            finish()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.soul_discard_confirm_title)
            .setMessage(R.string.soul_discard_confirm_body)
            .setPositiveButton(R.string.soul_discard_confirm) { _, _ -> finish() }
            .setNegativeButton(R.string.soul_discard_cancel, null)
            .show()
    }
}

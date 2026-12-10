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
import ai.sillygirl.soul.SoulEntry
import ai.sillygirl.soul.SoulFile
import ai.sillygirl.soul.SoulIcon
import ai.sillygirl.soul.SoulMDParser
import ai.sillygirl.soul.SoulMetadata
import ai.sillygirl.soul.SoulStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SoulSettingsActivity : BaseActivity() {

    private lateinit var btnSave: TextView
    private lateinit var btnAddSoul: View
    private lateinit var btnDeleteSoul: View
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
    private val soulPills = mutableListOf<Pair<SoulEntry, TextView>>()

    private var souls: List<SoulEntry> = emptyList()
    private var selectedSoulId: String? = null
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
        btnAddSoul = findViewById(R.id.btn_add_soul)
        btnDeleteSoul = findViewById(R.id.btn_delete_soul)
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

        findViewById<View>(R.id.btn_back).setOnClickListener { attemptBack() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                attemptBack()
            }
        })

        btnSave.setOnClickListener { save() }
        btnAddSoul.setOnClickListener { startNewSoul() }
        btnDeleteSoul.setOnClickListener { confirmDeleteCurrent() }
        btnRestoreDefault.setOnClickListener { confirmRestoreBuiltIns() }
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
            val (list, activeId) = withContext(Dispatchers.IO) {
                SoulStore.ensureExists(this@SoulSettingsActivity)
                SoulStore.listSouls(this@SoulSettingsActivity) to
                    SoulStore.activeSoulId(this@SoulSettingsActivity)
            }
            souls = list
            val active = list.firstOrNull { it.id == activeId } ?: list.firstOrNull()
            selectedSoulId = active?.id
            rebuildSoulPills()
            val fileToShow = active?.file ?: SoulMDParser.parse(SoulStore.defaultContent())
            applyFileToUi(fileToShow, asBaseline = true)
            loaded = true
            updateDeleteVisibility()
            updateDirtyAndValidation()
        }
    }

    private fun startNewSoul() {
        confirmIfDirty {
            selectedSoulId = null
            suppressWatchers = true
            preservedEmoji = ""
            currentIcon = ""
            currentLang = "auto"
            editName.setText("")
            editStyle.setText("")
            editBody.setText("")
            baseline = null
            renderLangPills()
            suppressWatchers = false
            renderIcon()
            renderPreviewText()
            renderPresetPills()
            updateDeleteVisibility()
            updateDirtyAndValidation()
            editName.requestFocus()
        }
    }

    private fun switchToSoul(entry: SoulEntry) {
        if (entry.id == selectedSoulId) return
        confirmIfDirty {
            lifecycleScope.launch {
                val selected = withContext(Dispatchers.IO) {
                    SoulStore.selectSoul(this@SoulSettingsActivity, entry.id) ?: entry
                }
                selectedSoulId = selected.id
                applyFileToUi(selected.file, asBaseline = true)
                updateDeleteVisibility()
                updateDirtyAndValidation()
            }
        }
    }

    private fun updateDeleteVisibility() {
        btnDeleteSoul.visibility = if (selectedSoulId != null && souls.size > 1) {
            View.VISIBLE
        } else {
            View.GONE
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

    private fun isDirty(): Boolean {
        if (!loaded) return false
        if (selectedSoulId == null) {
            return editName.text.toString().isNotBlank() ||
                editStyle.text.toString().isNotBlank() ||
                editBody.text.toString().isNotBlank() ||
                currentIcon.isNotEmpty()
        }
        return baseline != null && currentSoulFile() != baseline
    }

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

    private fun rebuildSoulPills() {
        containerSoulPresets.removeAllViews()
        soulPills.clear()
        val density = resources.displayMetrics.density
        val heightPx = (36 * density).toInt()
        val padH = (14 * density).toInt()
        val marginEnd = (8 * density).toInt()
        souls.forEachIndexed { index, entry ->
            val pill = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    heightPx,
                ).apply {
                    if (index < souls.lastIndex) this.marginEnd = marginEnd
                }
                setPadding(padH, 0, padH, 0)
                gravity = android.view.Gravity.CENTER
                textSize = 13f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                isClickable = true
                isFocusable = true
                val rawIcon = entry.file.metadata.icon
                val emoji = if (rawIcon.isEmpty() || SoulIcon.isDataUri(rawIcon)) {
                    SoulMetadata.DISPLAY_EMOJI
                } else {
                    rawIcon
                }
                val label = entry.file.metadata.name.ifBlank { entry.id }
                text = "$emoji $label"
                setOnClickListener { switchToSoul(entry) }
            }
            containerSoulPresets.addView(pill)
            soulPills.add(entry to pill)
        }
        renderPresetPills()
    }

    private fun renderPresetPills() {
        val activeColor = ContextCompat.getColor(this, R.color.settings_accent)
        val normalColor = ContextCompat.getColor(this, R.color.settings_summary)
        soulPills.forEach { (entry, view) ->
            val selected = entry.id == selectedSoulId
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
        val canSave = loaded && !check.isOverLimit && if (selectedSoulId == null) {
            editName.text.toString().trim().isNotEmpty()
        } else {
            isDirty()
        }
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

    private fun confirmDeleteCurrent() {
        val id = selectedSoulId ?: return
        val name = editName.text.toString().trim().ifBlank { id }
        AlertDialog.Builder(this)
            .setTitle(R.string.soul_delete_confirm_title)
            .setMessage(getString(R.string.soul_delete_confirm_body, name))
            .setPositiveButton(R.string.soul_delete) { _, _ ->
                lifecycleScope.launch {
                    val (deleted, list, activeId) = withContext(Dispatchers.IO) {
                        val ok = SoulStore.deleteSoul(this@SoulSettingsActivity, id)
                        Triple(
                            ok,
                            SoulStore.listSouls(this@SoulSettingsActivity),
                            SoulStore.activeSoulId(this@SoulSettingsActivity),
                        )
                    }
                    if (deleted) {
                        souls = list
                        val active = list.firstOrNull { it.id == activeId } ?: list.firstOrNull()
                        selectedSoulId = active?.id
                        rebuildSoulPills()
                        if (active != null) {
                            applyFileToUi(active.file, asBaseline = true)
                        }
                        updateDeleteVisibility()
                        updateDirtyAndValidation()
                        Toast.makeText(this@SoulSettingsActivity, R.string.soul_deleted, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmRestoreBuiltIns() {
        AlertDialog.Builder(this)
            .setTitle(R.string.soul_restore_builtins_title)
            .setMessage(R.string.soul_restore_builtins_body)
            .setPositiveButton(R.string.soul_restore_builtins) { _, _ ->
                lifecycleScope.launch {
                    val (list, activeId) = withContext(Dispatchers.IO) {
                        val restored = SoulStore.restoreBuiltInSouls(this@SoulSettingsActivity)
                        restored to SoulStore.activeSoulId(this@SoulSettingsActivity)
                    }
                    souls = list
                    val active = list.firstOrNull { it.id == activeId } ?: list.firstOrNull()
                    selectedSoulId = active?.id
                    rebuildSoulPills()
                    if (active != null) {
                        applyFileToUi(active.file, asBaseline = true)
                    }
                    updateDeleteVisibility()
                    updateDirtyAndValidation()
                    Toast.makeText(
                        this@SoulSettingsActivity,
                        R.string.soul_restored_builtins,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun save() {
        val file = currentSoulFile()
        lifecycleScope.launch {
            try {
                val (saved, list) = withContext(Dispatchers.IO) {
                    val entry = SoulStore.saveSoul(
                        this@SoulSettingsActivity,
                        selectedSoulId,
                        file,
                        activate = true,
                    )
                    entry to SoulStore.listSouls(this@SoulSettingsActivity)
                }
                souls = list
                selectedSoulId = saved.id
                baseline = saved.file
                rebuildSoulPills()
                updateDeleteVisibility()
                updateDirtyAndValidation()
                Toast.makeText(this@SoulSettingsActivity, R.string.soul_saved, Toast.LENGTH_SHORT).show()
            } catch (t: Throwable) {
                AlertDialog.Builder(this@SoulSettingsActivity)
                    .setTitle(R.string.soul_save_error_title)
                    .setMessage(t.message ?: "Save failed")
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
    }

    private fun confirmIfDirty(onProceed: () -> Unit) {
        if (!isDirty()) {
            onProceed()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.soul_discard_confirm_title)
            .setMessage(R.string.soul_discard_confirm_body)
            .setPositiveButton(R.string.soul_discard_confirm) { _, _ -> onProceed() }
            .setNegativeButton(R.string.soul_discard_cancel, null)
            .show()
    }

    private fun attemptBack() {
        confirmIfDirty { finish() }
    }
}

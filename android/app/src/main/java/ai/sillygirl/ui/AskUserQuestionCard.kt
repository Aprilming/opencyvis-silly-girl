package ai.sillygirl.ui

import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import ai.sillygirl.R
import ai.sillygirl.action.AskUserQuestion

/**
 * Interactive card for a structured `ask_user` turn.
 *
 * Mirrors the tabbed multi-question flow used by desktop agent UIs:
 * one tab per question, radio (or checkbox) options with a description,
 * an automatic "其他" free-text choice, and skip / previous / next / submit
 * controls. The card is stateless across rebinds only while the same question
 * set is supplied; the host row decides when to hide it after submission.
 */
class AskUserQuestionCard @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    private data class AnswerState(
        val selected: MutableSet<Int> = mutableSetOf(),
        var customText: String = ""
    )

    private var questions: List<AskUserQuestion> = emptyList()
    private val answers = mutableListOf<AnswerState>()
    private var currentIndex = 0
    private var submitted = false
    private var onSubmit: ((String) -> Unit)? = null
    private var customWatcher: TextWatcher? = null

    /** Lets the host transcript keep the card's footer in view as it grows. */
    var onRequestScroll: (() -> Unit)? = null

    private lateinit var tabsRow: LinearLayout
    private lateinit var questionView: TextView
    private lateinit var optionsView: LinearLayout
    private lateinit var customInput: EditText
    private lateinit var skipButton: TextView
    private lateinit var prevButton: TextView
    private lateinit var pageView: TextView
    private lateinit var nextButton: TextView
    private lateinit var submitButton: TextView

    init {
        orientation = VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(12))
        background = drawable(R.drawable.bg_ask_card)
        buildViews()
    }

    fun bind(questionList: List<AskUserQuestion>, onSubmit: (String) -> Unit) {
        val cleaned = questionList
            .filter { it.question.isNotBlank() }
            .take(AskUserQuestion.MAX_QUESTIONS)
        val sameQuestions = cleaned == questions
        questions = cleaned
        this.onSubmit = onSubmit
        if (!sameQuestions) {
            answers.clear()
            repeat(cleaned.size) { answers.add(AnswerState()) }
            currentIndex = 0
            submitted = false
        }
        if (cleaned.isEmpty()) {
            visibility = GONE
            return
        }
        visibility = VISIBLE
        renderTabs()
        renderCurrent()
    }

    private fun buildViews() {
        tabsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        addView(
            HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                clipToPadding = false
                addView(tabsRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )

        questionView = TextView(context).apply {
            setTextColor(color(R.color.home_on_surface))
            textSize = 16f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setLineSpacing(dp(3).toFloat(), 1f)
        }
        addView(questionView, marginTop(12))

        optionsView = LinearLayout(context).apply { orientation = VERTICAL }
        addView(optionsView, marginTop(4))

        customInput = EditText(context).apply {
            hint = context.getString(R.string.ask_user_other_hint)
            textSize = 14f
            setTextColor(color(R.color.home_on_surface))
            setHintTextColor(color(R.color.home_on_surface_muted))
            background = drawable(R.drawable.bg_ask_input)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_DONE
            maxLines = 1
            visibility = GONE
        }
        addView(customInput, marginTop(6))

        val footer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        skipButton = actionText(getString(R.string.ask_user_skip), bordered = false)
        skipButton.setOnClickListener { submit(skipBlank = true) }
        footer.addView(skipButton)
        footer.addView(
            View(context),
            LayoutParams(0, 1, 1f)
        )
        prevButton = actionText(getString(R.string.ask_user_previous))
        prevButton.setOnClickListener { moveTo(currentIndex - 1) }
        footer.addView(prevButton, marginStart(6))
        pageView = TextView(context).apply {
            setTextColor(color(R.color.home_on_surface_variant))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(8), 0)
        }
        footer.addView(pageView)
        nextButton = actionText(getString(R.string.ask_user_next))
        nextButton.setOnClickListener { moveTo(currentIndex + 1) }
        footer.addView(nextButton)
        submitButton = actionText(getString(R.string.ask_user_submit))
        submitButton.setOnClickListener { submit(skipBlank = false) }
        footer.addView(submitButton, marginStart(6))
        addView(footer, marginTop(10))
    }

    private fun renderTabs() {
        tabsRow.removeAllViews()
        questions.forEachIndexed { index, question ->
            val selected = index == currentIndex
            val tab = TextView(context).apply {
                text = if (isAnswered(index)) "${question.header}  ✓" else question.header
                textSize = 14f
                typeface = Typeface.create(
                    if (selected) "sans-serif-medium" else "sans-serif",
                    Typeface.NORMAL
                )
                setTextColor(color(if (selected) R.color.home_primary else R.color.home_on_surface_variant))
                setPadding(dp(12), dp(6), dp(12), dp(6))
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                background = if (selected) drawable(R.drawable.bg_ask_tab_selected) else null
                setOnClickListener { moveTo(index) }
            }
            tabsRow.addView(tab, marginEnd(8))
        }
    }

    private fun renderCurrent() {
        val question = questions.getOrNull(currentIndex) ?: return
        ChatMarkdown.render(questionView, question.question)

        optionsView.removeAllViews()
        customInput.visibility = GONE
        val state = answers[currentIndex]

        if (question.options.isEmpty()) {
            customInput.visibility = VISIBLE
            bindCustomInput(question, state)
        } else {
            question.options.forEachIndexed { index, option ->
                optionsView.addView(
                    optionRow(
                        question = question,
                        index = index,
                        label = option.label,
                        description = option.description
                    ),
                    marginBottom(2)
                )
            }
            if (!hasOtherOption(question)) {
                optionsView.addView(
                    optionRow(
                        question = question,
                        index = question.options.size,
                        label = getString(R.string.ask_user_other),
                        description = getString(R.string.ask_user_other_description)
                    ),
                    marginBottom(2)
                )
            }
            updateCustomInput(question, state)
        }
        renderFooter()
        renderTabs()
    }

    private fun optionRow(
        question: AskUserQuestion,
        index: Int,
        label: String,
        description: String
    ): View {
        val state = answers[currentIndex]
        val checked = index in state.selected
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = drawable(
                if (checked) R.drawable.bg_ask_option_selected else R.drawable.bg_ask_option
            )
            isClickable = true
            isFocusable = true
            setOnClickListener { toggleOption(question, index) }
        }

        val indicator = TextView(context).apply {
            text = indicatorText(question.multiSelect, checked)
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(color(if (checked) R.color.home_primary else R.color.home_on_surface_muted))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        row.addView(indicator, LayoutParams(dp(28), LayoutParams.WRAP_CONTENT))

        val texts = LinearLayout(context).apply { orientation = VERTICAL }
        texts.addView(
            TextView(context).apply {
                text = label
                textSize = 15f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(color(R.color.home_on_surface))
            },
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        )
        if (description.isNotBlank()) {
            texts.addView(
                TextView(context).apply {
                    text = description
                    textSize = 13f
                    setTextColor(color(R.color.home_on_surface_variant))
                    setPadding(0, dp(1), 0, 0)
                },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            )
        }
        row.addView(texts, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(4)
        })

        row.addView(
            TextView(context).apply {
                text = "${index + 1}"
                textSize = 13f
                setTextColor(color(R.color.home_on_surface_muted))
                gravity = Gravity.CENTER
            },
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            }
        )
        return row
    }

    private fun toggleOption(question: AskUserQuestion, index: Int) {
        if (submitted) return
        val state = answers[currentIndex]
        if (question.multiSelect) {
            if (!state.selected.add(index)) state.selected.remove(index)
        } else {
            if (state.selected.size == 1 && state.selected.contains(index)) {
                state.selected.clear()
            } else {
                state.selected.clear()
                state.selected.add(index)
            }
        }
        renderCurrent()
        if (index == otherIndex(question) && index in state.selected) {
            focusCustomInput()
            requestScroll()
        }
    }

    private fun updateCustomInput(question: AskUserQuestion, state: AnswerState) {
        val other = otherIndex(question)
        if (other < 0 || other !in state.selected) return
        customInput.visibility = VISIBLE
        bindCustomInput(question, state)
    }

    private fun focusCustomInput() {
        customInput.post {
            customInput.requestFocus()
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(customInput, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun requestScroll() {
        post { onRequestScroll?.invoke() }
    }

    private fun bindCustomInput(question: AskUserQuestion, state: AnswerState) {
        customWatcher?.let { customInput.removeTextChangedListener(it) }
        customInput.setText(state.customText)
        customInput.setSelection(customInput.text.length)
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (currentIndex in answers.indices) {
                    answers[currentIndex].customText = s?.toString().orEmpty()
                    renderFooter()
                }
            }
        }
        customWatcher = watcher
        customInput.addTextChangedListener(watcher)
        customInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submit(skipBlank = false)
                true
            } else {
                false
            }
        }
    }

    private fun renderFooter() {
        val interactive = !submitted
        val answeredAll = questions.indices.all { isAnswered(it) }
        skipButton.isEnabled = interactive
        skipButton.alpha = if (interactive) 1f else 0.4f
        prevButton.isEnabled = interactive && currentIndex > 0
        prevButton.alpha = if (prevButton.isEnabled) 1f else 0.35f
        nextButton.isEnabled = interactive && currentIndex < questions.lastIndex
        nextButton.alpha = if (nextButton.isEnabled) 1f else 0.35f
        submitButton.isEnabled = interactive && answeredAll
        submitButton.alpha = if (submitButton.isEnabled) 1f else 0.35f
        submitButton.setTextColor(
            color(if (submitButton.isEnabled) R.color.home_primary else R.color.home_on_surface_muted)
        )
        pageView.text = getString(
            R.string.ask_user_page,
            (currentIndex + 1).coerceAtMost(questions.size),
            questions.size
        )
    }

    private fun moveTo(index: Int) {
        if (submitted || index !in questions.indices || index == currentIndex) return
        currentIndex = index
        renderCurrent()
    }

    private fun submit(skipBlank: Boolean) {
        if (submitted) return
        if (!skipBlank && !questions.indices.all { isAnswered(it) }) return
        val lines = questions.mapIndexed { index, question ->
            val answer = answerText(index).ifBlank {
                if (skipBlank) getString(R.string.ask_user_skipped) else getString(R.string.ask_user_unanswered)
            }
            "${question.header}：$answer"
        }
        submitted = true
        renderTabs()
        renderFooter()
        onSubmit?.invoke(lines.joinToString("\n"))
    }

    private fun answerText(index: Int): String {
        val question = questions.getOrNull(index) ?: return ""
        val state = answers.getOrNull(index) ?: return ""
        if (question.options.isEmpty()) return state.customText.trim()
        val labels = state.selected
            .sorted()
            .mapNotNull { selectedIndex ->
                if (selectedIndex == otherIndex(question)) {
                    state.customText.trim().ifBlank { getString(R.string.ask_user_other) }
                } else {
                    question.options.getOrNull(selectedIndex)?.label
                }
            }
        return labels.joinToString("、")
    }

    private fun isAnswered(index: Int): Boolean {
        val question = questions.getOrNull(index) ?: return false
        val state = answers.getOrNull(index) ?: return false
        if (question.options.isEmpty()) return state.customText.trim().isNotEmpty()
        if (state.selected.isEmpty()) return false
        val other = otherIndex(question)
        return other < 0 || other !in state.selected || state.customText.trim().isNotEmpty()
    }

    private fun otherIndex(question: AskUserQuestion): Int =
        if (question.options.isEmpty() || hasOtherOption(question)) -1 else question.options.size

    private fun hasOtherOption(question: AskUserQuestion): Boolean =
        question.options.any {
            val label = it.label.trim().lowercase()
            label == "其他" || label == "其它" || label == "other" || label == "custom"
        }

    private fun indicatorText(multiSelect: Boolean, checked: Boolean): String = when {
        multiSelect && checked -> "☑"
        multiSelect -> "☐"
        checked -> "◉"
        else -> "○"
    }

    private fun actionText(label: String, bordered: Boolean = true): TextView =
        TextView(context).apply {
            text = label
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(color(R.color.home_on_surface))
            setPadding(dp(if (bordered) 14 else 8), dp(7), dp(if (bordered) 14 else 8), dp(7))
            if (bordered) background = drawable(R.drawable.bg_ask_button)
            isClickable = true
            isFocusable = true
            minHeight = dp(34)
        }

    private fun marginTop(value: Int): LayoutParams =
        LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(value)
        }

    private fun marginStart(value: Int): LayoutParams =
        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(value)
        }

    private fun marginEnd(value: Int): LayoutParams =
        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(value)
        }

    private fun marginBottom(value: Int): LayoutParams =
        LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(value)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun color(resId: Int): Int = ContextCompat.getColor(context, resId)

    private fun drawable(@DrawableRes resId: Int) = ContextCompat.getDrawable(context, resId)

    private fun getString(resId: Int, vararg args: Any): String =
        context.getString(resId, *args)
}

package ai.sillygirl.engine

/**
 * A step frame forwarded to chat consumers (IM bridge, in-app transcript).
 *
 * [step] is the engine loop iteration that captured the frame. Since the frame
 * is captured *before* that iteration's action, it shows the result of the
 * previous step, i.e. `step - 1`.
 */
class StepScreenshot(
    val step: Int,
    val bytes: ByteArray,
)

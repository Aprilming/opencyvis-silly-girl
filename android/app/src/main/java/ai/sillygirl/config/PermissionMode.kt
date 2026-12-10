package ai.sillygirl.config

/**
 * How much autonomy the agent has over the device.
 *
 * - [VIEW_ONLY]: observe the screen and answer, but never tap/type/open apps,
 *   drive the browser, run shell commands, delegate, or save routines.
 * - [ASK]: every action that changes device or app state must be approved by
 *   the user first.
 * - [AUTONOMOUS]: actions run without an approval prompt.
 *
 * The global default lives in [ConfigRepository.permissionMode]; the home
 * composer can temporarily override it for the current conversation.
 */
enum class PermissionMode(val storageValue: String) {
    VIEW_ONLY("view_only"),
    ASK("ask"),
    AUTONOMOUS("autonomous");

    companion object {
        /** Ask-first is the safe default for a phone-control agent. */
        val DEFAULT = ASK

        fun fromStorage(value: String?): PermissionMode =
            entries.firstOrNull { it.storageValue == value } ?: DEFAULT
    }
}

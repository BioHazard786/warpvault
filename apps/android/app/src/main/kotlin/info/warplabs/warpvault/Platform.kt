package info.warplabs.warpvault

/** What only the host OS can do. Results come back through [AppController]. */
interface Platform {
    fun pickFile()
    fun scanCode()

    /** Copies as sensitive: Android 13+ hides it from the clipboard preview. */
    fun copy(text: String)
    fun paste(): String?
    fun share(text: String)

    /** Asks where to save the open session's decrypted secret. */
    fun save(suggestedName: String)
}

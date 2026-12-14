package build.amphora.plugin

/**
 * A failure described by a [PluginError]; inside an install it belongs in `InstallState.error`.
 *
 * Thrown from a [GameSourcePluginService] handler, it crosses Binder as one of the exception types
 * Binder carries (`UnsupportedOperationException` for [PluginError.CODE_UNSUPPORTED],
 * `IllegalStateException` otherwise) whose message encodes the code, `retryable` and
 * [PluginError.userMessage]; the host rebuilds it with [fromRemote]. `debugMessage` stays in the plugin.
 */
public open class PluginException(
    /** The structured error. */
    public val error: PluginError,
    cause: Throwable? = null,
) : RuntimeException(error.debugMessage ?: error.userMessage, cause) {
    /** The exception a Binder stub throws to deliver this error to the host. */
    public fun toBinderException(): RuntimeException {
        val message = "[$TAG:${error.code}:${if (error.retryable) 1 else 0}] ${error.userMessage.orEmpty()}"
        return if (error.code == PluginError.CODE_UNSUPPORTED) {
            UnsupportedOperationException(message)
        } else {
            IllegalStateException(message)
        }
    }

    /** Host-side decoding. */
    public companion object {
        private const val TAG = "plugin-error"
        private val ENCODED = Regex("""^\[$TAG:(\d+):([01])] (.*)$""", RegexOption.DOT_MATCHES_ALL)

        /**
         * Rebuilds the [PluginException] a plugin call threw across Binder. Exceptions not produced by
         * [toBinderException] map to [PluginError.CODE_UNKNOWN] with their message.
         */
        @JvmStatic
        public fun fromRemote(e: RuntimeException): PluginException {
            val match = e.message?.let(ENCODED::matchEntire)
            val error =
                if (match == null) {
                    pluginError(PluginError.CODE_UNKNOWN, e.message.orEmpty())
                } else {
                    val (code, retryable, message) = match.destructured
                    val parsedCode = code.toIntOrNull() ?: PluginError.CODE_UNKNOWN
                    pluginError(parsedCode, message, retryable = retryable == "1")
                }
            return PluginException(error, e)
        }
    }
}

/** The plugin did not declare the [Capability] a call needs. */
public class UnsupportedCapabilityException(message: String) :
    PluginException(pluginError(PluginError.CODE_UNSUPPORTED, message))

/** Builds a [PluginError]. */
public fun pluginError(
    code: Int,
    userMessage: String,
    debugMessage: String? = null,
    retryable: Boolean = false,
): PluginError = PluginError().apply {
    this.code = code
    this.userMessage = userMessage
    this.debugMessage = debugMessage
    this.retryable = retryable
}

/** Throws [UnsupportedCapabilityException]; the default body of optional handlers. */
public fun unsupported(message: String = "Not supported by this plugin"): Nothing =
    throw UnsupportedCapabilityException(message)

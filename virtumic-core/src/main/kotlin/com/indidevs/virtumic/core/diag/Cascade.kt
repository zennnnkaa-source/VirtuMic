package com.indidevs.virtumic.core.diag

/**
 * Calls a no-arg getter by name. Tries the public method first, then the declared one
 * with accessibility forced on. Throws if neither can be reached.
 */
fun reflectCall(target: Any, method: String): Any? =
    try {
        target.javaClass.getMethod(method).invoke(target)
    } catch (_: NoSuchMethodException) {
        target.javaClass.getDeclaredMethod(method).apply { isAccessible = true }.invoke(target)
    }

/**
 * Tries each attempt in order and returns the first non-null value.
 * Every attempt, its result and any exception are written to [DiagLog].
 */
fun <T : Any> cascade(label: String, vararg attempts: Pair<String, () -> T?>): T? {
    for ((name, attempt) in attempts) {
        val value = try {
            attempt()
        } catch (e: Exception) {
            val cause = e.cause ?: e
            DiagLog.log("[$label] $name -> EXCEPTION ${cause.javaClass.simpleName}: ${cause.message}")
            null
        }
        if (value != null) {
            DiagLog.log("[$label] $name -> OK $value")
            return value
        }
        DiagLog.log("[$label] $name -> null")
    }
    DiagLog.log("[$label] all fallbacks exhausted -> null")
    return null
}

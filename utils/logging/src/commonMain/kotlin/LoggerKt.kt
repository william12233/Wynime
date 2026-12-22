@file:JvmName("LoggerKt")
@file:Suppress("EXTENSION_SHADOWED_BY_MEMBER", "KotlinRedundantDiagnosticSuppress")

package com.wynime.utils.logging

import kotlin.contracts.InvocationKind
import kotlin.contracts.contract
import kotlin.jvm.JvmName

expect interface Logger {
    fun isTraceEnabled(): Boolean
    fun trace(message: String?, throwable: Throwable?)

    fun isDebugEnabled(): Boolean
    fun debug(message: String?, throwable: Throwable?)

    fun isInfoEnabled(): Boolean
    fun info(message: String?, throwable: Throwable?)

    fun isWarnEnabled(): Boolean
    fun warn(message: String?, throwable: Throwable?)

    fun isErrorEnabled(): Boolean
    fun error(message: String?, throwable: Throwable?)
}

enum class LogLevel {
    TRACE,
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

fun Logger.trace(message: String?) = trace(sanitizeLogMessage(message), null)
fun Logger.trace(throwable: Throwable?) = trace(null, throwable)

fun Logger.debug(message: String?) = debug(sanitizeLogMessage(message), null)
fun Logger.debug(throwable: Throwable?) = debug(null, throwable)

fun Logger.info(message: String?) = info(sanitizeLogMessage(message), null)
fun Logger.info(throwable: Throwable?) = info(null, throwable)

fun Logger.warn(message: String?) = warn(sanitizeLogMessage(message), null)
fun Logger.warn(throwable: Throwable?) = warn(null, throwable)

fun Logger.error(message: String?) = error(sanitizeLogMessage(message), null)
fun Logger.error(throwable: Throwable?) = error(null, throwable)

expect fun logger(name: String): Logger

expect fun Any.thisLogger(): Logger

expect inline fun <@Suppress("unused") reified T : Any> logger(): Logger

expect val SilentLogger: Logger

inline fun Logger.trace(message: () -> String) {
    if (isTraceEnabled()) {
        trace(sanitizeLogMessage(message()))
    }
}

inline fun Logger.debug(message: () -> String) {
    if (isDebugEnabled()) {
        debug(sanitizeLogMessage(message()))
    }
}

inline fun Logger.info(message: () -> String) {
    if (isInfoEnabled()) {
        info(sanitizeLogMessage(message()))
    }
}

@OverloadResolutionByLambdaReturnType
inline fun Logger.warn(message: () -> String) {
    if (isWarnEnabled()) {
        warn(sanitizeLogMessage(message()))
    }
}

@JvmName("warnThrowable")
@OverloadResolutionByLambdaReturnType
inline fun Logger.warn(e: () -> Throwable) {
    contract { callsInPlace(e, InvocationKind.AT_MOST_ONCE) }
    if (isErrorEnabled()) {
        val exception = e()
        warn(sanitizeLogMessage(exception.message), exception)
    }
}

@OverloadResolutionByLambdaReturnType
inline fun Logger.error(message: () -> String) {
    error(sanitizeLogMessage(message()))
}

@JvmName("errorThrowable")
@OverloadResolutionByLambdaReturnType
inline fun Logger.error(e: () -> Throwable) {
    contract { callsInPlace(e, InvocationKind.AT_MOST_ONCE) }
    if (isErrorEnabled()) {
        val exception = e()
        error(sanitizeLogMessage(exception.message), exception)
    }
}

inline fun Logger.trace(exception: Throwable? = null, message: () -> String) {
    if (isTraceEnabled()) {
        trace(sanitizeLogMessage(message()), exception)
    }
}

inline fun Logger.debug(exception: Throwable? = null, message: () -> String) {
    if (isDebugEnabled()) {
        debug(sanitizeLogMessage(message()), exception)
    }
}

inline fun Logger.info(exception: Throwable? = null, message: () -> String) {
    if (isInfoEnabled()) {
        info(sanitizeLogMessage(message()), exception)
    }
}

inline fun Logger.warn(exception: Throwable? = null, message: () -> String) {
    if (isWarnEnabled()) {
        warn(sanitizeLogMessage(message()), exception)
    }
}

inline fun Logger.error(exception: Throwable? = null, message: () -> String) {
    if (isErrorEnabled()) {
        error(sanitizeLogMessage(message()), exception)
    }
}

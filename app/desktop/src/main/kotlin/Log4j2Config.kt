package com.wynime.app.desktop

import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LoggerContext
import org.apache.logging.log4j.core.config.Configuration
import org.apache.logging.log4j.core.config.builder.api.AppenderComponentBuilder
import org.apache.logging.log4j.core.config.builder.api.ConfigurationBuilder
import org.apache.logging.log4j.core.config.builder.api.ConfigurationBuilderFactory
import org.apache.logging.log4j.core.config.builder.api.LayoutComponentBuilder
import org.apache.logging.log4j.core.config.builder.impl.BuiltConfiguration
import java.io.File

object Log4j2Config {
    /**
     * Wraps a PatternLayout converter in nested `%replace` converters that
     * mask URL query strings, Authorization/Cookie values, bearer tokens,
     * and token-like `key=value` pairs, mirroring
     * `com.wynime.utils.logging.sanitizeLogMessage` for loggers that bypass
     * the app logging extensions (including throwable text).
     */
    private fun sanitized(converter: String): String {
        val replacements = listOf(
            """(?i)\b(authorization|proxy-authorization|cookie|set-cookie)(\s*[:=]\s*)[^\r\n]+"""
                to "\$1\$2***",
            """(?i)\bbearer\s+[A-Za-z0-9._~+/=-]+""" to "Bearer ***",
            """(?i)\b(access_token|refresh_token|id_token|session_token|token|ticket|password|passwd|secret|api[_-]?key|client_secret)("?\s*[:=]\s*"?)[^\s&,;"']+"""
                to "\$1\$2***",
            """(?i)\b([a-z][a-z0-9+.-]*://[^\s?#"'<>]+)\?[^\s"'<>]*""" to "\$1?***",
        )
        return replacements.fold(converter) { current, (regex, replacement) ->
            "%replace{$current}{$regex}{$replacement}"
        }
    }

    fun configureLogging(
        logsFolder: File,
        isDebug: Boolean = false,
    ) {
        val builder: ConfigurationBuilder<BuiltConfiguration> = ConfigurationBuilderFactory.newConfigurationBuilder()

        val charset = "UTF-8"
        val consoleLayoutBuilder: LayoutComponentBuilder = builder.newLayout("PatternLayout")
            .addAttribute(
                "pattern",
                "%highlight{%d [%-5level] %c{1}: ${sanitized("%msg")}%n${sanitized("%throwable")}}" +
                    "{FATAL=red bold, ERROR=red, WARN=yellow, INFO=transparent, DEBUG=bright_blue, TRACE=bright_green}",
            )
            .addAttribute("charset", charset)
        val consoleAppenderBuilder: AppenderComponentBuilder = builder.newAppender("STDOUT", "Console")
            .add(consoleLayoutBuilder)
        builder.add(consoleAppenderBuilder)

        val fileLayoutBuilder: LayoutComponentBuilder = builder.newLayout("PatternLayout")
            .addAttribute("pattern", "%d [%-5level] %c: ${sanitized("%msg")}%n${sanitized("%throwable")}")
            .addAttribute("charset", charset)
        val fileAppenderBuilder: AppenderComponentBuilder = builder.newAppender("FILE", "RollingFile")
            .addAttribute("fileName", "${logsFolder.absolutePath}/app.log")
            .addAttribute("filePattern", "${logsFolder.absolutePath}/app-%d{yyyy-MM-dd}.log")
            .add(fileLayoutBuilder)

        fileAppenderBuilder.addComponent(
            builder.newComponent("Policies")
                .addComponent(
                    builder.newComponent("TimeBasedTriggeringPolicy")
                        .addAttribute("interval", "1")
                        .addAttribute("modulate", true),
                ),
        )
        fileAppenderBuilder.addComponent(
            builder.newComponent("DefaultRolloverStrategy")
                .addAttribute("max", "7"),
        )
        builder.add(fileAppenderBuilder)

        // Release builds log at INFO; TRACE/DEBUG stay debug-build only.
        builder.add(
            builder.newRootLogger(if (isDebug) Level.ALL else Level.INFO)
                .add(
                    builder.newAppenderRef("STDOUT")
                        .addAttribute("level", if (isDebug) Level.DEBUG else Level.INFO),
                )
                .add(builder.newAppenderRef("FILE")),
        )
        builder.add(
            builder.newLogger("io.ktor.client.plugins", if (isDebug) Level.DEBUG else Level.INFO)
                .addAttribute("additivity", false),
        )
        builder.add(
            builder.newLogger("org.openani.mediamp.mpv.MPVHandle", if (isDebug) Level.ALL else Level.INFO)
                .add(
                    builder.newAppenderRef("STDOUT")
                        .addAttribute("level", if (isDebug) Level.TRACE else Level.INFO),
                )
                .add(builder.newAppenderRef("FILE"))
                .addAttribute("additivity", false),
        )
        builder.add(
            builder.newLogger("org.apache.hc.client5.http.wire", Level.OFF)
                .addAttribute("additivity", false),
        )
        builder.add(
            builder.newLogger("org.openqa.selenium", Level.OFF)
                .addAttribute("additivity", false),
        )

        val ctx: LoggerContext = LogManager.getContext(false) as LoggerContext
        val config: Configuration = builder.build()
        ctx.start(config)

    }
}

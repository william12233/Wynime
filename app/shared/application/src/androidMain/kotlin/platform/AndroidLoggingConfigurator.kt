package com.wynime.app.platform

import android.util.Log
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.joran.JoranConfigurator
import ch.qos.logback.classic.pattern.MessageConverter
import ch.qos.logback.classic.pattern.ThrowableProxyConverter
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.util.StatusPrinter
import com.wynime.utils.logging.sanitizeLogMessage
import org.intellij.lang.annotations.Language
import org.slf4j.LoggerFactory
import java.io.ByteArrayInputStream

/** Logback `%smsg` converter: message text with secrets masked. */
class SanitizingMessageConverter : MessageConverter() {
    override fun convert(event: ILoggingEvent): String = sanitizeLogMessage(super.convert(event))
}

/** Logback `%sex` converter: throwable text with secrets masked. */
class SanitizingThrowableConverter : ThrowableProxyConverter() {
    override fun convert(event: ILoggingEvent): String = sanitizeLogMessage(super.convert(event))
}

object AndroidLoggingConfigurator {
    @Language("xml")
    private fun getXML(logsDir: String, rootLevel: String, logcatDebugLevel: String) = """
<configuration>
    <conversionRule conversionWord="smsg"
        converterClass="com.wynime.app.platform.SanitizingMessageConverter" />
    <conversionRule conversionWord="sex"
        converterClass="com.wynime.app.platform.SanitizingThrowableConverter" />

    <!-- Add `debug='true'` to the appender to enable logback debug logs -->
    <appender name="ROLLING" class="ch.qos.logback.core.rolling.RollingFileAppender" debug='true'>
        <file>$logsDir/app.log</file>
        <rollingPolicy class="ch.qos.logback.core.rolling.TimeBasedRollingPolicy">
            <fileNamePattern>$logsDir/app.%d{yyyy-MM-dd}.log</fileNamePattern>
            <maxHistory>3</maxHistory>
        </rollingPolicy>

        <encoder>
            <pattern>%date{yyyy-MM-dd HH:mm:ss} %-5level %logger{10} [%file:%line] %smsg%n%sex
            </pattern>
        </encoder>
    </appender>

    <appender name="LOGCAT" class="ch.qos.logback.classic.android.LogcatAppender">
        <encoder>
            <pattern>%smsg%n%sex%n</pattern>
        </encoder>
    </appender>

    <logger name="io.ktor.client.plugins" level="OFF" />

    <root level="$rootLevel">
        <appender-ref ref="ROLLING" />
        <appender-ref ref="LOGCAT" />
    </root>

    <logger name="logcatDebug" level="$logcatDebugLevel">
        <appender-ref ref="LOGCAT" />
    </logger>
</configuration>
"""

    fun configure(logsDir: String, isDebug: Boolean = false) {
        Log.i("AndroidLoggingConfigurator", "Configuring logback, logsDir=$logsDir")
        // Release builds log at INFO; TRACE/DEBUG stay debug-build only.
        val rootLevel = if (isDebug) "TRACE" else "INFO"
        LoggerFactory.getILoggerFactory().also { factory ->
            factory as LoggerContext
            factory.stop()
            kotlin.runCatching {
                JoranConfigurator().apply {
                    context = factory
                    doConfigure(ByteArrayInputStream(getXML(logsDir, rootLevel, if (isDebug) "DEBUG" else "INFO").encodeToByteArray()))
                }
            }.onFailure {
                Log.e("AndroidLoggingConfigurator", "Failed to configure logback", it)
            }
            StatusPrinter.print(factory)
        }
    }
}

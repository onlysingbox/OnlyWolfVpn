// Surface the real build failure as an Actions annotation.
val capturedLog = StringBuilder()
allprojects {
    tasks.configureEach {
        logging.captureStandardOutput(org.gradle.api.logging.LogLevel.ERROR)
        logging.captureStandardError(org.gradle.api.logging.LogLevel.ERROR)
    }
}
logging.addStandardOutputListener { capturedLog.append(it) }
logging.addStandardErrorListener { capturedLog.append(it) }
gradle.buildFinished {
    failure?.let { f ->
        var cause: Throwable? = f
        val sb = StringBuilder()
        while (cause != null) {
            sb.append(cause.javaClass.simpleName).append(": ")
                .append(cause.message).append(" | ")
            cause = cause.cause
        }
        println("::error::BUILD_FAILURE " + sb.toString().replace("\n", " ").take(1800))
        val tail = capturedLog.toString().lines()
            .filter { it.contains("error:") || it.contains("Exception") ||
                it.contains("Caused by") || it.contains("Internal compiler") ||
                it.contains(".kt:") }
            .takeLast(25).joinToString(" || ")
        println("::error::LOG_TAIL len=" + capturedLog.length + " " + tail.replace("\n", " ").take(3500))
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

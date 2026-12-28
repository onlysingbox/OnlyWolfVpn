// Surface the real build failure as an Actions annotation.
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
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

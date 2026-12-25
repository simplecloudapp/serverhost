package app.simplecloud.serverhost.runtime.launcher

object AppVersion {

    val CURRENT = resolveAppVersion()

    private fun resolveAppVersion(): String? {
        return AppVersion::class.java.`package`?.implementationVersion
            ?: System.getProperty("app.version")
            ?: System.getenv("APP_VERSION")
    }
}

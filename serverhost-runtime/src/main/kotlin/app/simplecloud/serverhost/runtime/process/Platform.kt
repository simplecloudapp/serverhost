package app.simplecloud.serverhost.runtime.process

/**
 * An operating system and CPU architecture, named the way Go names them (`linux`, `darwin`, `windows`; `amd64`,
 * `arm64`, `386`). Systems without such a name keep the lower-case name Java reports.
 */
data class Platform(
    val os: String,
    val architecture: String,
) {

    companion object {

        /**
         * Detects the platform this serverhost runs on.
         */
        fun detectCurrent(): Platform = Platform(detectOperatingSystem(), detectArchitecture())

        fun detectArchitecture(): String {
            val arch = System.getProperty("os.arch").lowercase()
            return when {
                "amd64" in arch || "x86_64" in arch -> "amd64"
                arch in listOf("x86", "i386", "i486", "i586", "i686") -> "386"
                "aarch64" in arch || "arm64" in arch -> "arm64"
                else -> arch
            }
        }

        private fun detectOperatingSystem(): String {
            val osName = System.getProperty("os.name").lowercase()
            return when {
                "win" in osName -> "windows"
                "mac" in osName || "darwin" in osName -> "darwin"
                "nux" in osName || "nix" in osName || "aix" in osName -> "linux"
                else -> osName
            }
        }
    }
}

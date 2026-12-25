package app.simplecloud.serverhost.runtime.launcher

import com.github.ajalt.clikt.command.main

suspend fun main(args: Array<String>) {
    ServerHostStartCommand().withPropertiesFile().main(args)
}

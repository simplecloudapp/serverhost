package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.server.deployment.wrapper.ServerStartWrapper

/**
 * What a server's launch uses to turn its start request into a launch spec and the files that spec runs. They are
 * kept together because only [ServerDeployment]'s launch uses them, each for one of its steps.
 */
class ServerLaunchTools(
    val fileDownloader: ServerFileDownloader,
    val startWrapper: ServerStartWrapper,
    val launchSpecBuilder: ServerLaunchSpecBuilder,
)

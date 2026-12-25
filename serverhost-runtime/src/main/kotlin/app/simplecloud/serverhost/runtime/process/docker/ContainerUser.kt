package app.simplecloud.serverhost.runtime.process.docker

import com.sun.security.auth.module.UnixSystem

/**
 * The user and group IDs a container runs as (`docker run --user <uid>:<gid>`).
 */
internal data class ContainerUser(val uid: Long, val gid: Long) {

    /**
     * The value of `docker run --user`: `<uid>:<gid>`.
     */
    fun formatForDocker(): String = "$uid:$gid"

    companion object {

        /**
         * The user and primary group of this serverhost process, so the files a container writes into the mounted
         * server directory belong to the serverhost, which can then delete them. The JDK's [UnixSystem] takes both from
         * the user's passwd entry, and the process's own IDs (`getuid`, `getgid`) if the user has none, as in a
         * container started with a numeric `--user`.
         */
        fun ofThisProcess(): ContainerUser {
            val system = UnixSystem()
            return ContainerUser(system.uid, system.gid)
        }
    }
}

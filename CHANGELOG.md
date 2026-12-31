# Changelog

## 0.0.1-beta.107

### Fixed
- The memory and CPU usage of a server include all processes below the one that was started, except those that open a session of their own (`setsid`). Before, only the started process itself was measured, so a server that starts through a small watcher process, such as Tephra, showed about 6 MB of memory. The change applies to a server from its next start.

## 0.0.1-beta.106

### Changed
- Servers become available faster after they start. A starting server was pinged only every 5 seconds, so one that starts in under a second, such as Calcite, still took 5 seconds to become available. It is now pinged continuously, with pauses of 100 milliseconds, until its first answer, which is reported at once. After that, servers are pinged every 5 seconds as before. The change applies to a server from its next start.

## 0.0.1-beta.105

### Fixed
- NeoForge servers can start. NeoForge is a `.zip` download, which the serverhost ran as a jar, so every start failed with "Invalid or corrupt jarfile". It now unpacks the archive's `libraries` folder into its cache once and starts the server from the argument file in it (`java @libraries/…/unix_args.txt`). The libraries are placed in the server directory for the start and removed after the server stops, without touching other files in `libraries`. This applies to every Java server software whose URL ends in `.zip`. One without exactly one `unix_args.txt` in `libraries` doesn't start. NeoForge also needs an `eula.txt` with `eula=true` in the server's template, because it ignores the `-Dcom.mojang.eula.agree=true` option.

## 0.0.1-beta.104

### Added
- File placeholders can ask for a type: `{{ env.REDIS_PORT | int }}`, `{{ env.FEATURE | bool }}` and `{{ env.MULTIPLIER | float }}`, also for `{{ secrets.* }}`. YAML, JSON and TOML then hold the value unquoted, so `port: '{{ env.REDIS_PORT | int }}'` becomes `port: 6380` and plugins read an integer. A typed placeholder must be the whole value. A value that doesn't fit the type stops the server start with an error that names the placeholder but not the value. Properties and text files only check the type. Placeholders without a type stay text.
- A binary server software can be a `.tar.gz` download, as Calcite's builds are. The serverhost unpacks the archive's executable file and its shared libraries (`.so` and `.dylib` files, such as Calcite's `libwasmtime.so`) into its cache, from the top of the archive or one folder deep, and leaves out everything else, such as license files. The executable runs as `server-binary`, and the libraries are copied beside it and removed after the server stops, as `server-binary` is. An archive is unpacked once for each content, so a local archive that changed is unpacked again. A server whose archive has no executable file besides its libraries, or more than one, doesn't start.

### Fixed
- When the serverhost has to rewrite a YAML or JSON file to fill in a placeholder, for example to escape a secret value, it keeps `null` settings, and JSON files keep their indentation.

## 0.0.1-beta.103

### Fixed
- A configurator that sets values in a list entry of a YAML or JSON file no longer replaces the whole list. The entry's other settings stay, and so do the file's entries past the last one the configurator sets. For example, `proxy_protocol: true` in a BungeeCord listener now survives a restart. This applies to lists of mappings, like BungeeCord's `listeners`; a list of plain values that a configurator sets, such as `priorities`, still replaces the file's list.

## 0.0.1-beta.102

### Added
- Servers get the environment variable `SIMPLECLOUD_SERVER_NAME`, the same value as the placeholders plugin's `%simplecloud_server_name%`: `<group>-<numerical ID>`, such as `Lobby-1`, or just the name of a persistent server, such as `CityBuild`.
- Server files and start and manual workflows can read the server's own values as `{{ env.KEY }}`, with the same names as its environment variables, for example `{{ env.SIMPLECLOUD_SERVER_NAME }}`, `{{ env.SIMPLECLOUD_GROUP }}`, `{{ env.SIMPLECLOUD_PORT }}` and a property `motd` as `{{ env.SIMPLECLOUD_motd }}`. Simple values like these no longer need a configurator. `SIMPLECLOUD_GROUP` is the group's name, or the persistent server's name. `{{ env.SIMPLECLOUD_NETWORK_ID }}` works in every workflow, stop workflows included. The NATS and controller URLs and the network secret are not included; they stay only in the server's environment. The forwarding secret stays `{{ secrets.VELOCITY_SECRET }}`. Stop workflows don't get these values.

### Changed
- A network environment variable with the same name as one of the server's values, such as `SIMPLECLOUD_GROUP`, now resolves to the server's value in its files and workflows.

## 0.0.1-beta.101

### Added
- Servers get the environment variables `SIMPLECLOUD_NETWORK_DISPLAY_NAME` (the network's display name) and `SIMPLECLOUD_NETWORK_SLUG`. Each one is only set when the controller sends it, and the display name is left out when the network has none.

## 0.0.1-beta.100

Internal changes only.

## 0.0.1-beta.99

### Breaking changes
- The serverhost no longer registers a new network or serverhost on its own. At startup it only checks the stored network credentials and serverhost ID with the controller. If they are missing, unreadable or rejected, it stops with exit code 1 and an error telling you to run `sc setup`. If your serverhost doesn't start after this update, run `sc setup`. When the controller gives no clear answer, the serverhost keeps retrying, waiting 1 s at first and up to 30 s between tries.
- Windows is no longer supported, and the serverhost refuses to start there. Run it on Linux or macOS, or in WSL.
- The default update and restart commands now call `simplecloud` instead of `sc`, because on Linux `sc` can be a different program. The new defaults are `simplecloud restart --update --no-stop-servers` and `simplecloud restart serverhost --no-update --no-stop-servers`. Make sure `simplecloud` is on the serverhost's `PATH`. A custom `UPDATER_COMMAND` or `RESTART_COMMAND` runs exactly the program it names.
- Hangar plugins are installed only from files hosted on Hangar. If a plugin's Hangar versions only link to a download elsewhere, it now fails with "only available outside Hangar". Install such plugins from their URL instead.

### Added
- Workflows can read `runtime.start-failed`, which stays `true` until the server's process has started. Stop workflows now also run after a failed start, so cleanup steps can check this value.
- The file browser can now compress a single file, not only a directory.

### Changed
- Docker containers now run as the serverhost's user instead of root, so the serverhost can delete the files they write. Under rootless Docker they run as the image's root, which Docker maps to your user.
- If a `docker run` fails, the container it created is removed. If Docker can't be reached, its running containers are no longer treated as stopped.
- Errors about invalid values in `serverhost.properties`, flags or environment variables now name the option, for example `PORT_RANGE=a-2`.
- An invalid `CONTROLLER_URL` stops startup. If `UPDATER_MAX_DURATION` is `0` or a port is above 65535, the serverhost logs a warning and uses the default instead of refusing to start.
- If a remote configurator can't be refreshed, the copy on disk is used instead of failing the server start.
- Configurator operation paths and local configurator names must stay inside their folder; `..` is rejected. Configurator errors now name the operation that failed.
- A secret that fails to decrypt no longer hides all other secrets. When a refresh of secrets or environment variables fails, the last known values are kept.
- The shared private key file is written with mode `0600`. The key file and its archives are made readable only by their owner.
- The network secret is passed to the start wrapper only through `SIMPLECLOUD_NETWORK_SECRET`. It is no longer on the wrapper's command line, where tools like `ps` could show it.
- Download errors, upload steps and remote configurator messages no longer show the URL's query string or user info, which can contain tokens.
- File browser uploads, compress output and extracted files are written to a hidden staging file first and moved into place when done. Chunked uploads are staged in the cache directory.
- Before extracting, the file browser checks every entry, and it detects the archive format from the file's content.
- The file browser now returns 401 when your login token is rejected, and 503 when the controller can't check it.
- The gateway tunnel reconnects 5 s after the gateway closes it. A file browser request that hasn't started to answer after 130 s is ended.
- If one plugin fails to install, only that plugin fails; it is logged once.
- Different server files now download at the same time. A Java blueprint's version is checked before its jar is downloaded.
- With `replace: false`, the `copy`, `compress` and `decompress` workflow steps keep files that already exist. `decompress` detects the archive format from the file's content.

### Fixed
- With screen, a stop request now reaches the start wrapper, so the server shuts down gracefully. This also works for servers started by older serverhosts.
- Process lookups for screen, tmux and Docker no longer hang past their timeouts.
- With tmux, the serverhost now finds an update session again after starting it, because session names no longer contain dots. A session that fails to start is killed.
- Nested `for-each` steps now work.
- An async step that crashes no longer cancels the other async steps.
- Templated boolean parameters such as `replace: "{{ ... }}"` are applied instead of falling back to their default.
- tar archives with long paths can be written.
- Workflow files are reloaded reliably when folders are moved.
- `copy` with `replace: true` no longer fails when an empty directory sits where a scanned text file such as `server.properties` should go.
- A file that starts like a gzip or bzip2 archive but isn't one, such as a text file starting with `BZh`, now reports "Unsupported archive format".
- The file browser now hides and removes the `.archive-<n>.tmp` files that releases beta.69 to beta.84 left behind when they stopped while compressing.
- If the key folder isn't writable and the network has no shared key yet, the serverhost no longer generates a new RSA key pair every 15 s. It keeps the one it generated and tries to save it again.
- Blueprint server URLs like `file:paper.jar` now resolve to `<cache>/servers/paper.jar`.
- If an old deployment entry can't be deleted, the other servers are still recovered.

## 0.0.1-beta.98

### Added
- The controller can now restart a serverhost without updating it. Running Minecraft servers keep running, and the restarted serverhost takes them over.
  - The serverhost runs `RESTART_COMMAND` (also `--restart-command`, or set in `serverhost.properties`) in a detached session named `sc-restart-<time>`. The default is `sc restart serverhost --no-update --no-stop-servers`.
  - `UPDATER_STARTUP_GRACE_PERIOD` and `UPDATER_MAX_DURATION` also apply to the restart command.
  - Updates and restarts share one guard with a 30-second cooldown, so a request that arrives while one is running, or a duplicate request, is ignored.

### Changed
- The default update and restart commands now pass the `--context` of the CLI context whose installation directory is this serverhost's, read from `~/.config/simplecloud/config.json`. On a machine with several installations, this means the right serverhost is updated or restarted. If no matching context is found, the serverhost logs why and the command runs in the CLI's active context. Custom commands are unchanged.

### Fixed
- An update or restart command that is still running after `UPDATER_MAX_DURATION` (default 5 minutes) is now killed, along with the processes it started, before the next attempt is allowed. Before, the stuck CLI kept running. Servers and the serverhost run in their own sessions, so they are not affected.
- Several restart requests arriving at the same time could skip the 30-second cooldown.

## 0.0.1-beta.97

### Fixed
- NATS replies to the serverhost and the start wrapper now use inbox subjects under the network (`<networkId>._INBOX`). Request/reply now works when NATS limits a network to its own subjects. For the start wrapper, this applies to servers started after the update.

## 0.0.1-beta.96

### Breaking changes
- Blueprint server URLs, URL plugins, remote configurators and `simplecloud/upload` workflow steps now only work over HTTPS to public addresses. Loopback, LAN and cloud metadata addresses are refused, at most 5 redirects are followed, and downloads are capped at 1 GiB (4 MiB for configurators). If you download from an internal mirror over plain HTTP or a private address, add its host to `TRUSTED_HTTP_HOSTS` (comma-separated). You can set it as an environment variable, in `serverhost.properties` or with `--trusted-http-hosts`. Local paths and `file:` URLs work as before.

### Changed
- Downloaded server jars are now cached as `cache/servers/<NAME>_<hash>.<ext>`, where the hash comes from the full URL. Before, two blueprints whose URLs ended in the same file name shared one cached jar. Every server file is downloaded once more after the update. You can delete the old files in `cache/servers`.
- On screen/tmux, the server jar (hard-linked, or copied if linking fails) and `start-wrapper` are now put into the server directory while the server runs, and removed after it stops. Any other file with the same name there is replaced, with a warning in the log.
- On screen/tmux, the server process now gets `JAVA_HOME` set to the selected JDK, and that JDK's `bin` comes first on `PATH`.
- Java installations are now found once at startup and refreshed with each keep-alive. Before, every server start ran a full JDK scan, and so did each keep-alive (every 10 seconds). If a cached `java` disappears (for example after a Homebrew upgrade), the serverhost looks for JDKs again instead of failing starts.
- The serverhost now also finds JDKs in more places:
  - `/usr/bin`, `/bin` and `/usr/local/bin`, even when the service runs with a short `PATH`
  - the JDK the serverhost itself runs on, and a custom `SDKMAN_DIR`
  - Homebrew's `libexec` bundles and `/usr/local/opt`
  - `~/Library/Java/JavaVirtualMachines`
  - the Microsoft, BellSoft and Zulu directories on Windows

  Links to the same JDK are counted once.
- The response body that `simplecloud/upload` stores in `upload.response.body` is now cut off at 64 KiB.

### Fixed
- If two cached deployments claimed the same port, the serverhost crashed on startup. Now every server is recovered, running ones keep their ports, and cleaning up a stopped server can no longer free a port a running one uses.
- On screen/tmux, a server named like `Lobby-1` could be mixed up with `Lobby-12` when looking up, stopping or rolling back sessions. Sessions are now matched by their exact name.
- If a screen/tmux session with the server's exact name already exists, the start now fails and leaves that session alone. A start that fails or times out now kills the session it created, so no server keeps running untracked.
- A tmux start right after the last tmux session ended no longer fails with `FAILED_TO_START`. It is retried.
- A stop request sent while a screen/tmux server is still starting now waits until the process exists. Before, the server could be left running untracked.
- If a server started but the serverhost couldn't record it, the server kept running untracked. It is now stopped, and stop workflows and port release wait until it has exited.
- If a start workflow or applying secrets threw an error, the server was left half-started. The start now fails with `PREPARE_FAILED` and is cleaned up.
- Runtime arguments longer than about 1,600 characters (a long classpath, a JSON `-D` value) no longer fail the start with a `StackOverflowError`.
- On a Pumpkin server behind Velocity, the forwarding secret is now written into `pumpkin.toml`. Before, the start failed with "Configured secret binding path does not exist" and the placeholder stayed in the file.
- Applying a secret in a YAML file below a key with a trailing comment or spaces (like `proxies: # forwarding`) no longer drops the file's comments and layout. Asking for such a key's value no longer throws.
- `simplecloud/decompress` with a relative target like `to: ./out` no longer rejects every entry as path traversal. An entry that really points outside the target now fails the step with a clear message instead of an uncaught error.
- `simplecloud/copy` no longer fails with "Is a directory" when the source contains a symbolic link to a directory.
- A workflow file that can't be read (for example one with an unknown enum value) is now logged and skipped. Before, it stopped the remaining workflows from loading at startup, and when edited it stopped hot reload.
- The auto updater on Windows now finds `sc` through the user's `Path`, and no longer adds a second `PATH` variable to the updater's environment.
- File browser compress and decompress:
  - Empty directories are now kept when compressing, for zip, tar and 7z.
  - Empty files in 7z archives are extracted as files, not as directories.
  - Compressing paths longer than 100 bytes to tar formats no longer fails.
  - 7z archives now open correctly in libarchive-based tools such as macOS tar and desktop "extract here".
- File browser error messages:
  - An archive entry that collides with an existing file now gives a 409 "Archive entry conflicts with a file", at any depth.
  - An encrypted 7z now reports "Archive is encrypted".
  - Other errors show paths relative to the file browser root instead of absolute paths on the server.
- File browser chunked uploads no longer fail with a conflict, or lose their temp file, when the upload cleanup runs while a chunk is being written.

## 0.0.1-beta.95

### Added
- The file browser accepts `{{ cache-dir }}` as a root. It points to the serverhost's cache directory (`CACHE_PATH`), even when that is set to a custom path, for example to upload custom server jars to `servers/`. The cache directory must be inside one of `FILE_BROWSER_ROOTS`. Ignored paths, `.simplecloud` and symlinks that lead outside the roots stay blocked.

## 0.0.1-beta.94

### Fixed
- In the file browser, you can now edit and save a value that contains a secret placeholder, such as a repository URL with `{{ secrets.GITHUB_PAT }}` in it. The secret stays linked through later saves and is filled in again when it is rotated. A save that removes, renames or moves the placeholder is still rejected with a 409 error.

## 0.0.1-beta.93

### Changed
- tmux now requires version 3.2 or newer. With an older tmux, the serverhost logs a warning and uses screen instead.

### Fixed
- Servers started in tmux now get their environment variables, for example `SIMPLECLOUD_PORT`, `SIMPLECLOUD_GROUP`, the network credentials and the server properties as `SIMPLECLOUD_<KEY>`. Values with spaces, quotes or a trailing `;` are passed exactly as they are.

## 0.0.1-beta.92

### Added
- Network environment variables from the controller can be used as `{{ env.KEY }}` in workflows, configurators and server files, in the same way as `{{ secrets.KEY }}`. The values are written into the files when the server is prepared, and the file browser shows the placeholder. If a referenced variable is missing, the server fails to start with "Missing environment variable 'env.KEY'".

### Changed
- All caches now live under `CACHE_PATH` (default `cache`). Workflows get the absolute path as `{{ runtime.cache-dir }}`.
  - This now includes the files kept between starts of a group, now in `groups/<group>/` (before: `<templates>/cache/<group>/`).
  - It also includes archived server logs, now in `logs/<group>/` (before: `<templates>/cache/logs/`).
  - The paths in the built-in `internal/setup.yml` and `internal/cleanup.yml` are updated automatically when they are loaded.
  - Old files under `<templates>/cache/` are not moved, so you can delete them. The group caches are rebuilt on the next starts.

## 0.0.1-beta.91

### Added
- The `simplecloud/configurate` workflow step can now load a configurator from an HTTP(S) URL in `configurator`, or take an inline definition under `config`. Give exactly one of the two. Remote configurators are cached on disk for 10 minutes.

## 0.0.1-beta.90

### Added
- A configurator operation can set `defaults` with a `jar-entry` (a file inside the server jar) and/or a `url`. If the target file doesn't exist yet, it is first created from that default, with the software's full default config and comments, and then the configurator's values are applied.

### Changed
- TOML files written by configurators now keep their comments and any values the configurator doesn't set.
- The `%velocity-config-version%` placeholder is retired.
  - Velocity configurators that still set `config-version` to it no longer change `config-version`, so Velocity manages it itself.
  - A missing `velocity.toml` is created from `default-velocity.toml` in the Velocity jar, or downloaded from Velocity's GitHub.
- New installations no longer get the bundled configurators `bungeecord`, `luckperms`, `paper_velocity`, `spigot`, `spigot_standalone`, `velocity` and `waterfall` in `options/configurators/`. Existing files are kept.

## 0.0.1 to 0.0.1-beta.89

A summary of the releases from December 2025 to August 2026.

### Running servers
- The serverhost starts the group and persistent servers the controller asks for, gives each a free port from `PORT_RANGE` (default `50000-60000`) and cleans up when a server stops. Persistent servers keep their files. For other servers the directory is deleted and the logs are archived under `templates/cache/logs/`.
- Every server runs detached inside the start wrapper, in a screen or tmux session. Set `MULTIPLEXER` to `screen` or `tmux`, otherwise the first one installed is used. Running servers keep running when the serverhost restarts or updates, and the new serverhost takes them over.
- With `DEPLOYMENT_TYPE=DOCKER`, each server runs in an Eclipse Temurin container that matches its Java version.
- Each server is started with an installed Java that matches the version its blueprint asks for. Java is found through `JAVA_HOME`, `PATH`, common install folders, the usual macOS locations and jabba. Native server binaries such as Pumpkin can run as well.
- A blueprint can ask for extra named ports, for example for a voice chat plugin. It uses them as `{{ runtime.dynamic-ports.<name> }}` in configurators and start arguments, and Docker deployments map them too.
- Stopping a server first sends its stop command to the console and only falls back to SIGINT if that doesn't work. Processes that won't exit are shut down in stages.
- After a reconnect, the serverhost stops servers the controller no longer knows about, so no orphaned servers keep running.

### Templates and workflows
- The setup workflow copies these templates into the server, in this order: the server's cache, `_every/every`, `_every/every_<type>`, `_every/every_<software>`, `_tagged/<tag>` for each of the server's tags, and finally the template named after the server.
- `workflows/` and `options/` are filled with the default files only when the folder doesn't exist yet, so your changes survive restarts and updates.
- `options/platform-mappings.yml` treats Paper forks such as Purpur, Pufferfish, Leaf and ASPaper as Paper, for templates and for plugin downloads. It is reloaded when you save it.
- Workflow actions available: `copy` (with excludes), `delete` (with `min-age`), `foreach`, `compress`/`decompress` for zip and tar archives, `upload` to a URL, `run-workflow`, `configurate`, `load-plugins` and `apply-secrets`. Any step can be made conditional with `if:`.
- Placeholders can read the server's deployment properties as `{{ runtime.properties.<key> }}` and fall back to a default with `{{ value || default }}`. Setting the property `backup-into-cache` to `false` stops a server's libraries and versions from being cached for its next start.
- The controller can run a workflow on request, not only when a server starts or stops.

### Configurators
- Configurators are included for Paper and Spigot (standalone, behind Velocity or behind BungeeCord), Velocity, BungeeCord, Waterfall and LuckPerms. They can write YAML, TOML, JSON, `.properties` and plain text files.
- Velocity's `config-version` is detected automatically, so newer Velocity releases work without editing the configurator. Missing parent folders for configured files are created.

### Plugins
- Plugins assigned in the controller are downloaded from Modrinth, Spigot and Hangar. Downloads are cached per Minecraft version, and the cache is used when a source can't be reached.
- A plugin can be pinned to a version and marked as required. If an optional plugin fails to download, the server starts without it. Downloaded plugins are removed from persistent servers when they stop, so each start gets the current assignment.

### Secrets
- Network secrets are stored encrypted at the controller and decrypted only on serverhosts, using the network's shared private key. Workflows can use them as `{{ secrets.KEY }}`. When a network has more than one serverhost, the key is passed between them encrypted.
- Secrets also work in configured files and other server files. The file browser shows the placeholder there, never the real value.
- The Velocity forwarding secret is created automatically, once per network, and used for both Velocity and Paper.

### File browser
- A server's files can be browsed and edited through the serverhost's outbound gateway tunnel, so no port has to be opened. Supported: listing, reading, editing, moving, creating and deleting files, chunked uploads, and compressing and decompressing archives.
- Access is checked per user, the view refreshes when files change on disk, and downloads are streamed and can be resumed. Paths listed in a `.filebrowserignore` file are hidden.
- The local API listens on `127.0.0.1:18080`. `FILE_BROWSER_PORT=0` turns it off, and `FILE_BROWSER_ROOTS` sets which folders it exposes.

### Setup, updates and connection
- On first start, the serverhost writes a `serverhost.properties` file with all its settings and their defaults. Environment variables and command-line flags still work.
- When the controller reports a newer release, the serverhost updates itself with `sc restart --update --no-stop-servers` (change it with `UPDATER_COMMAND`), and running servers keep running.
- The serverhost only connects outward. It reaches NATS over WebSocket on port 443 by default. It retries indefinitely, forces a fresh connection after `NATS_FAILOVER_RECONNECT_AFTER` (default 30s) and stays up while it reconnects.
- Server consoles are streamed through the start wrapper. That stream is rate-limited, but stack traces still arrive complete. The serverhost reports CPU and memory use, its installed Java versions and the machine's memory, disk and OS.

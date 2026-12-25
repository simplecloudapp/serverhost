![SimpleCloud Serverhost][banner]

<div align="center">

[![License][badge-license]][license]
<br>

[![Discord][badge-discord]][social-discord]
[![Follow @simplecloudapp][badge-x]][social-x]
[![Follow @simplecloud.app][badge-bluesky]][social-bluesky]
[![YouTube][badge-youtube]][social-youtube]
<br>

</div>

The serverhost is the part of [SimpleCloud](https://simplecloud.app) that runs on your machines. SimpleCloud is a free tool to manage Minecraft networks. The [controller](https://github.com/simplecloudapp/controller) decides which Minecraft servers should be running and where, and the serverhost starts them.

## Features

- [x] **Start servers**: Start and stop Minecraft servers when the controller asks for them
- [x] **Every server software**: Run any Minecraft server software, set up from blueprints
- [x] **Templates**: Copy prepared files into a server before it starts
- [x] **Configurators**: Set ports, proxy forwarding and other config files automatically
- [x] **Workflows**: Run your own steps when a server starts, stops or on request
- [x] **Plugins**: Download plugins from Modrinth, Hangar and Spigot
- [x] **Log streaming**: Stream server logs, resource usage and status, and send commands to servers
- [x] **Screen and tmux**: Run servers in GNU Screen or tmux sessions
- [x] **Survives restarts**: Running servers stay online while the serverhost restarts or updates itself

You can read more about how it works in our [documentation][docs-serverhost].

## Self-hosting

You can use our hosted version or run all of SimpleCloud on your own machines, including the dashboard. Both are free. The [self-hosting guide][docs-self-hosting] shows how to set it up with Docker Compose.

## License

This repository is licensed under the [GNU Affero General Public License v3.0][license].

[banner]: https://raw.githubusercontent.com/simplecloudapp/branding/refs/heads/main/readme/banner/serverhost.png
[license]: LICENSE
[docs-serverhost]: https://simplecloud.app/docs/en/manual/introduction/architecture/serverhost
[docs-self-hosting]: https://simplecloud.app/docs/en/manual/setup/self-hosting
[social-discord]: https://discord.simplecloud.app
[social-x]: https://x.com/simplecloudapp
[social-bluesky]: https://bsky.app/profile/simplecloud.app
[social-youtube]: https://www.youtube.com/@simplecloudapp
[badge-license]: https://img.shields.io/badge/agpl%203.0-blue.svg?style=flat-square&label=license&labelColor=18181b&color=e11d48
[badge-discord]: https://img.shields.io/badge/Community_Discord-d95652.svg?style=flat-square&logo=discord&color=27272a
[badge-x]: https://img.shields.io/badge/Follow_@simplecloudapp-d95652.svg?style=flat-square&logo=x&color=27272a
[badge-bluesky]: https://img.shields.io/badge/Follow_@simplecloud.app-d95652.svg?style=flat-square&logo=bluesky&color=27272a
[badge-youtube]: https://img.shields.io/badge/youtube-d95652.svg?style=flat-square&logo=youtube&color=27272a

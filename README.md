# Serverhost

![Banner][banner]

<div align="center">

[![License][badge-license]][license]
<br>

[![Discord][badge-discord]][social-discord]
[![Follow @simplecloudapp][badge-x]][social-x]
[![Follow @simplecloudapp][badge-bluesky]][social-bluesky]
[![Follow @simplecloudapp][badge-youtube]][social-youtube]
<br>

[Report a Bug][issue-bug-report]
·
[Request a Feature][issue-feature-request]
<br>

🌟 Give us a star — your support means the world to us!
</div>
<br>

> All information about this project can be found in our detailed [documentation][docs-thisproject].

The serverhost runs the Minecraft servers of your SimpleCloud network on your own machines. SimpleCloud hosts the
controller, which decides which servers run where; you install a serverhost on each machine whose CPU and memory
SimpleCloud may use.

## Features

- [x] **Start servers**: Start and stop Minecraft servers when the controller asks for them.
- [x] **Every server software**: Run any Minecraft server software, set up from blueprints.
- [x] **Templates**: Copy prepared files into a server before it starts.
- [x] **Configurators**: Set ports, proxy forwarding and other config files automatically.
- [x] **Workflows**: Run your own steps when a server starts, stops or on request.
- [x] **Plugins**: Download plugins from Modrinth, Hangar and Spigot.
- [x] **Log streaming**: Stream server logs, resource usage and status, and send commands to servers.
- [x] **Screen and tmux**: Run servers in [GNU Screen][gnu-screen] or [tmux][tmux] sessions.
- [x] **Survives restarts**: Running servers stay online while the serverhost restarts or updates itself.

## Contributing

Contributions to SimpleCloud are welcome and highly appreciated. However, before you jump right into it, we would like
you to read our [Contribution Guide][docs-contribute].

## License

This repository is licensed under the [GNU Affero General Public License v3.0][license]. If you run a modified
version, including as a hosted service, you must publish its source under the same license.


<!-- LINK GROUP -->

<!-- ✅ PLEASE EDIT -->
[banner]: https://raw.githubusercontent.com/simplecloudapp/branding/refs/heads/main/readme/banner/serverhost.png
[issue-bug-report]: https://github.com/simplecloudapp/platform-serverhost/issues/new?labels=bug&title=%5BBUG%5D+%3Ctitle%3E
[issue-feature-request]: https://github.com/simplecloudapp/platform-serverhost/issues/new?labels=enhancement
[docs-thisproject]: https://simplecloud.app/docs/en/manual/introduction/architecture/serverhost
[docs-contribute]: https://simplecloud.app/docs/contribute

[gnu-screen]: https://www.gnu.org/software/screen/
[tmux]: https://github.com/tmux/tmux

<!-- ⛔ DON'T TOUCH -->
[license]: LICENSE

[social-x]: https://x.com/simplecloudapp
[social-bluesky]: https://bsky.app/profile/simplecloud.app
[social-youtube]: https://www.youtube.com/@thesimplecloud9075
[social-discord]: https://discord.simplecloud.app

[badge-license]: https://img.shields.io/badge/agpl%203.0-blue.svg?style=flat-square&label=license&labelColor=18181b&style=flat-square&color=e11d48
[badge-discord]: https://img.shields.io/badge/Community_Discord-d95652.svg?style=flat-square&logo=discord&color=27272a
[badge-x]: https://img.shields.io/badge/Follow_@simplecloudapp-d95652.svg?style=flat-square&logo=x&color=27272a
[badge-bluesky]: https://img.shields.io/badge/Follow_@simplecloud.app-d95652.svg?style=flat-square&logo=bluesky&color=27272a
[badge-youtube]: https://img.shields.io/badge/youtube-d95652.svg?style=flat-square&logo=youtube&color=27272a

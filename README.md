# InvCaptive

Kotlin-based shared captive inventory plugin for Paper 26.3.

This project is a modified Kotlin port/fork of [monun/inv-captive](https://github.com/monun/inv-captive), which is licensed under GPL-3.0. Original authorship and license notices are preserved in `LICENSE.md`. Changes for this fork are marked in the project history and target Paper 26.3.

- One shared inventory across players
- One slot unlock per discovered block Material
- Locked slots use tooltip-hidden barriers
- Unlock item remains a vanilla golden apple
- Persistent state in `plugins/InvCaptive/inventory.yml`

Build with `gradlew.bat build`.

# InvCaptive

Kotlin-based shared captive inventory plugin for **Paper 26.3 / Java 25**.

This project is a modified Kotlin port/fork of [monun/inv-captive](https://github.com/monun/inv-captive), licensed under GPL-3.0. Original authorship and license notices are preserved in `LICENSE.md`. This fork targets Paper 26.3.

## 설치 / 업데이트

1. 서버를 완전히 종료하고 기존 플러그인 JAR와 `plugins/InvCaptive` 폴더를 백업합니다.
2. 기존 InvCaptive JAR를 서버의 `plugins` 폴더 밖으로 옮기고 `InvCaptive-1.1.5-kotlin.jar`를 넣습니다. 두 버전을 동시에 두지 마세요.
3. 기존 `config.yml`, `inventory.yml`은 유지합니다. Paper 26.3 / Java 25로 서버를 시작합니다. `/reload` 대신 완전 재시작을 사용하세요.
4. 아래 체크리스트를 테스트 월드에서 두 명으로 확인한 뒤 운영 서버에 적용합니다.

**주의:** OP 명령 `/invcaptive`는 슬롯 잠금과 공유 아이템, 커서/개인 제작 재료를 초기화하는 기존 리셋 명령입니다. 업데이트를 위해 실행하는 명령이 아닙니다.

## Build and automated tests

Windows: `gradlew.bat clean build --no-daemon`

Linux/macOS: `./gradlew clean build --no-daemon`

Output: `build/libs/InvCaptive-1.1.5-kotlin.jar`

Tests use MockBukkit 4.134.1 with the same Paper 26.3 API as production. They cover the reconciliation engine and plugin event/lifecycle behavior. Event tests explicitly simulate vanilla mutations after callbacks (or before callbacks for drops/bows); they do **not** run the Minecraft server or networked clients. See `build/reports/tests/test/index.html` after building.

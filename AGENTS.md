# xlpvp · NeoForge 1.21.1

Если правила ещё не загружены, открой `F:\dev\xlmine\AGENTS.md`. До правки и перед сборкой или выкладкой сверяй обе стороны по `F:\dev\xlmine\docs\release.md`.

Клиент и сервер используют один JAR из `main`. До поставки влей и запушь проверенные изменения в `main`. При совместимом обновлении одной стороны включи все накопленные правки в следующий выпуск другой стороны.

В [com/xlpvp](src/main/java/com/xlpvp/) ищи атаки в `mixin/PlayerAttackMixin` и `main/ClassicPvpHandler`, удочку в `main/FishingRodKnockbackHandler`, зачарование скорости в `main/speed/`. `client/` отвечает за ввод, спринт и звук.

[Запись дуэли](README.md) — `trace/` и `logs/duel-traces/`. Не включай журналы с IP и UUID в Git. Матчами и командами управляет `xl-minigames`, ботами — `xlmine-core`. Проверка — `.\gradlew.bat build`, отдельно `duelTraceFilesTest`.

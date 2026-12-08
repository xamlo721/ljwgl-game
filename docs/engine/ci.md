# CI для gl46 и GPU smoke

- Статус: реализовано, Redmine #342 (E7.21).
- База: superproject `gl46` @ `441fe36`.
- Workflow: [`.gitea/workflows/build.yml`](../../.gitea/workflows/build.yml).
- Назначение: обязательный build/test для `gl46`, отдельный GPU smoke и единый
  агрегирующий gate, который можно включить в required checks.

## 1. Триггеры

Workflow запускается:

- на `push` в `main`, `gl46` и `agent/**`;
- на `pull_request` с базой `main` или `gl46`;
- вручную через `workflow_dispatch`.

Ветки `main` и `agent/**` сохраняют прежнее поведение: build/test выполняются,
а GPU job для них пропускается (см. ниже). Ветка `gl46`, её PR и ручной запуск
получают полный набор проверок.

## 2. Jobs

### 2.1. `build`

Default build+test на `ubuntu-latest`:

```bash
mvn -B -DskipTests clean install
mvn -B -pl engine-world -Dtest='IntegrationAcceptanceTest,IntegrationBenchmarkTest' test
mvn -B test
```

Дополнительно выполняется `scripts/check-docs.sh`, если он уже есть в ветке.
Скрипт добавлен задачей #344 как исполняемый файл (режим 100755). До его
появления шаг печатал сообщение и не валил сборку, поэтому #342 не зависел от
#344; после merge #344 проверка включается автоматически.

Артефакты: `*/target/surefire-reports/**` (загружаются всегда, даже при
падении тестов).

### 2.2. `gpu-smoke`

Job выполняется только для `gl46`, PR с базой `gl46` и ручного запуска. На
`main`/`agent/**` он пропускается, поэтому существующий workflow не ломается.

Среда: `ubuntu-latest`, Xvfb и Mesa software rendering
(`LIBGL_ALWAYS_SOFTWARE=1`). Это дешёвый воспроизводимый вариант без
специального GPU-runner'а. Если нужен реальный GPU, замените `runs-on` на
`[self-hosted, linux, gpu]` и уберите установку Xvfb/Mesa: все smoke-классы
принимают обычный X11-дисплей.

Проверки:

| Smoke | Что проверяет |
|---|---|
| `Gl46Smoke --context` | создание OpenGL 4.6 core, отсутствие fallback, компиляция базовых/мировых шейдеров, `glGetError=0` |
| `WaterSurfaceSmoke --context` | вода: озеро/река, draw в offscreen FBO, скриншот |
| `GpuMdiSmoke --context` | MDI: 1000 типов, indirect draw, atlas/array, GPU/CPU parity culling |
| `GpuCullingSmoke --context` | compute-culling и `glDrawElementsIndirect` |
| `TerrainMdiSmoke --context` | terrain MDI: компиляция `terrainMdi*`, upload VBO/IBO/control, compute-cull, `glGetError=0` |

`TerrainMdiSmoke` — небольшой CI-хелпер в
[`scripts/gpu/TerrainMdiSmoke.java`](../../scripts/gpu/TerrainMdiSmoke.java);
он компилируется против classpath `engine-graphics` и не входит в Maven-реактор.
Дополнительно headless-прогон `GpuTerrainMdiBatchTest`,
`TerrainMdiShaderSourceTest` и `TerrainMdiPlanTest` проверяет план, раскладку и
исходники шейдеров без GL.

Каждый smoke вызывается с `--context`; при недоступном 4.6 или ошибке GL
процесс возвращает код 1, и job падает. Артефакты: `gpu-*.log`,
`engine-graphics/target/*.png`, `engine-graphics/target/surefire-reports/**`.
Загружаются всегда, включая упавший job.

### 2.3. `ci-gate`

Агрегирующий job `needs: [build, gpu-smoke]`, выполняется с `if: always()`:

- падает, если `build` не `success`;
- падает, если `gpu-smoke` не `success` и не `skipped`;
- для `main`/`agent/**` принимает `skipped` как норму.

Именно `ci-gate` следует делать обязательным status check: один required check
покрывает и тесты, и GPU smoke, и не требует дублировать условия в branch
protection.

## 3. Required checks

Настройка выполняется владельцем/мержером в Gitea (у бота нет прав на branch
protection):

1. Settings → Branches → Protect branch `gl46` (и при желании `main`).
2. Включить Require status checks to pass.
3. Добавить обязательный check `ci-gate` (при необходимости также `build`).
4. Оставить `required_approvals=1`, whitelist approval только `ai-reviewer`,
   `block_on_rejected_reviews=true`, `dismiss_stale_approvals=true`.

Пока проект Protect branch не настроен, workflow всё равно выполняет те же
jobs, но merge не блокируется на уровне сервера.

## 4. Как убедиться, что gate действительно валит job

1. Сломать тест во временной копии (не коммитить):

   ```bash
   mkdir -p engine-common/src/test/java/tmp
   cat > engine-common/src/test/java/tmp/GateFailureProbeTest.java <<'EOF'
   package tmp;
   import org.junit.jupiter.api.Test;
   import static org.junit.jupiter.api.Assertions.fail;
   class GateFailureProbeTest { @Test void fails() { fail("gate probe"); } }
   EOF
   JAVA_HOME=~/.sdkman/candidates/java/temurin-19 \
     mvn -B -pl engine-common -Dtest=GateFailureProbeTest test
   echo "exit=$?"   # ожидается 1
   rm -rf engine-common/src/test/java/tmp
   ```

2. Для GPU gate достаточно запустить любой smoke без 4.6-контекста:

   ```bash
   java -cp ... com.xamlo.core.engine.graphics.Gl46Smoke --context
   echo "exit=$?"   # ожидается 1 и точный текст ошибки GLFW
   ```

Шаг `Test` и GPU-команды не имеют `continue-on-error`, поэтому ненулевой код
возврата валит job, а `ci-gate` повторяет этот провал.

## 5. Локальное воспроизведение

```bash
export JAVA_HOME=/home/satomi/.sdkman/candidates/java/temurin-19
mvn -B -DskipTests clean install
mvn -B -q -pl engine-graphics test-compile \
  dependency:build-classpath -Dmdep.outputFile=/tmp/engine-graphics-cp.txt

cd engine-graphics
CP="target/classes:target/test-classes:$(cat /tmp/engine-graphics-cp.txt)"
xvfb-run -a -s "-screen 0 1280x720x24" java -cp "$CP" \
  com.xamlo.core.engine.graphics.Gl46Smoke --context
xvfb-run -a -s "-screen 0 1280x720x24" java -cp "$CP" \
  com.xamlo.core.engine.graphics.WaterSurfaceSmoke --context
xvfb-run -a -s "-screen 0 1280x720x24" java -cp "$CP" \
  com.xamlo.core.engine.graphics.GpuMdiSmoke --context
xvfb-run -a -s "-screen 0 1280x720x24" java -cp "$CP" \
  com.xamlo.core.engine.graphics.GpuCullingSmoke --context

cd ..
javac -cp "engine-graphics/target/classes:$(cat /tmp/engine-graphics-cp.txt)" \
  -d /tmp/gpu-smoke-classes scripts/gpu/TerrainMdiSmoke.java
xvfb-run -a -s "-screen 0 1280x720x24" \
  java -cp "/tmp/gpu-smoke-classes:engine-graphics/target/classes:engine-graphics/target/test-classes:$(cat /tmp/engine-graphics-cp.txt)" \
  TerrainMdiSmoke --context
```

## 6. Ограничения

- CI использует software rendering Mesa (llvmpipe). Если версия Mesa на runner'е
  не создаёт 4.6 core, job падает с явной ошибкой GLFW; это корректный сигнал,
  а не повод отключать gate. Для стабильного 4.6 используйте self-hosted
  GPU-runner.
- Скриншоты и логи полезны для диагностики, но не сравниваются пиксельно:
  parity-проверки выполняются внутри smoke-классов.
- `gpu-smoke` намеренно пропускается вне `gl46`; после стабилизации ветки его
  можно включить для `main`, если на всех runner'ах есть 4.6.
- Проверка документации `scripts/check-docs.sh` исполняемая (100755) и
  включается автоматически после merge #344; до этого шаг в `build`
  необязателен.

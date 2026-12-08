# E7.13: transactional BUILD/CUT/ATTACH validation

- Статус: реализовано, Redmine #236 (umbrella E7 #210).
- Submodule PR: `satomi/engine-world#43`.
- База: superproject `gl46`, submodule `engine-world` `ljwgl-migration`.
- Пакет: `com.xamlo.engine.world.net` в `engine-world`.
- Дата: 2026-12-07.

## 1. Назначение

`AuthoritativeWorld` умел применять BUILD/CUT/ATTACH, но проверял только
наличие тела и положительный материал. Остальные ошибки размещения проявлялись
уже после мутации: пересечение с чужим материалом, выход за границы, превышение
бюджета, устаревшая ревизия, повторная доставка запроса. В сетевом сценарии это
означает расхождение реплик и лишние ревизии.

E7.13 добавляет явный транзакционный слой:

```
OperationRequest ──► AuthoritativeWorld.submit ──► OperationResult
OperationBatch   ──► AuthoritativeWorld.commit ──► OperationResult
```

Проверка полностью предшествует изменению состояния. Отказ возвращает код
причины и не меняет ревизию тела, номер операции `sequence` или журнал.

Слой не выполняет meshing, paging, streaming и contact resolution. Это границы
соседних задач #238, #230 и #228.

## 2. Публичный контракт

| Тип | Назначение |
|---|---|
| `OperationRequest` | один BUILD/CUT/ATTACH запрос с ожидаемой ревизией и ключом идемпотентности |
| `OperationBatch` | атомарный набор запросов с общим ключом идемпотентности |
| `OperationResult` | принятые операции либо код отказа и пояснение |
| `OperationRejection` | стабильный код причины отказа |
| `WorldValidationLimits` | серверные лимиты формы, тела, бюджета и кэша идемпотентности |

### 2.1. `OperationRequest`

```java
OperationRequest.build(bodyId, frame, shape, materialId, expectedRevision, key);
OperationRequest.cut(bodyId, frame, cut, expectedRevision, key);
OperationRequest.attach(dynamicBodyId, staticBodyId, frame, shape, materialId,
        expectedRevision, key);
```

- Для BUILD/CUT `bodyId == targetBodyId`, это статическое тело.
- Для ATTACH `bodyId` — динамическое тело-источник, `targetBodyId` — статика.
- `frame` обязан совпадать с кадром целевого тела.
- `expectedRevision` — ревизия, которую клиент видел перед запросом.
- `idempotencyKey` — непустой стабильный идентификатор попытки.

Фабрики используют `DamageCut.of(shape)` для BUILD/ATTACH, поэтому формат
операции остаётся тем же, что у E6.13 `WorldOperation`.

### 2.2. `OperationBatch`

```java
OperationBatch batch = OperationBatch.of("tick-41",
        OperationRequest.build(bodyA, frame, shapeA, 1, revA, "a"),
        OperationRequest.cut(bodyB, frame, cutB, revB, "b"));
OperationResult result = world.commit(batch);
```

Пакет либо применяется целиком, либо отвергается целиком. Повторное
использование одного статического тела или одного динамического источника
внутри пакета отвергается как `BODY_CONFLICT`. Пересекающиеся области запросов
в одном кадре отвергаются как `OVERLAP`.

### 2.3. `OperationResult`

```java
boolean accepted = result.accepted();
OperationRejection reason = result.rejection(); // null при успехе
String message = result.message();
List<WorldOperation> operations = result.operations();
boolean replayed = result.replayed();
```

`operation()` возвращает первую применённую операцию или `null` для отказа.
Успешный пакет возвращает операции в порядке запросов. Отказ никогда не
содержит операций.

## 3. Коды отказа

| Код | Когда возвращается |
|---|---|
| `INVALID_REQUEST` | противоречат идентификаторы или отсутствует обязательное поле |
| `UNSUPPORTED_KIND` | вид операции не BUILD/CUT/ATTACH |
| `UNKNOWN_TARGET` | целевое статическое тело не найдено |
| `UNKNOWN_SOURCE` | динамическое тело ATTACH не найдено |
| `INVALID_MATERIAL` | материал BUILD/ATTACH не положительный |
| `INVALID_SHAPE` | форма отсутствует, неограничена или недопустима |
| `FRAME_MISMATCH` | кадр запроса не совпадает с кадром тела |
| `OUT_OF_BOUNDS` | итоговые границы тела превышают `maxBodyExtentMeters` |
| `LIMIT_EXCEEDED` | форма или число сэмплов превышают настроенный предел |
| `MATERIAL_BUDGET_EXCEEDED` | консервативный объём формы больше бюджета |
| `OVERLAP` | объём пересекает чужой материал или другой запрос пакета |
| `REVISION_CONFLICT` | `expectedRevision` не равна текущей ревизии тела |
| `IDEMPOTENCY_CONFLICT` | ключ уже использован для другого содержимого |
| `BODY_CONFLICT` | пакет дважды претендует на одно тело или источник |

Коды стабильны и предназначены для сетевого протокола и метрик сервера.
Человекочитаемый `message` не является контрактом.

## 4. Порядок проверки

Для каждого запроса валидатор выполняет шаги в фиксированном порядке:

1. Вид операции и наличие целевого/динамического тела.
2. Совпадение кадра.
3. Материал и допустимость формы.
4. Совпадение `expectedRevision` с текущей ревизией.
5. Предел размера AABB формы (`maxShapeExtentMeters`).
6. Предел AABB тела после операции (`maxBodyExtentMeters`).
7. Консервативный бюджет объёма (`maxMaterialVolumeCubicMeters`).
8. Пересечение с занятым материалом для BUILD/ATTACH.
9. Уникальность тел и пересечения областей внутри пакета.

Для пакета сначала проверяются все запросы, и только затем применяются
операции. Поэтому ошибка во втором запросе не оставляет первый применённым.

## 5. Семантика пересечения

`SparseBrickGrid` хранит кирпичи узкой полосы поверхности, а не полный объём
тела. Проверка пересечения сканирует именно эти кирпичи, поэтому она
согласована с фактическим представлением мира и не требует полного paging.

- **BUILD.** Пересечение с уже занятым материалом того же идентификатора
  разрешено: это фундамент, ремонт или продолжение существующей постройки.
  Пересечение с другим материалом отвергается как `OVERLAP`, потому что
  замена материала должна выполняться отдельным CUT.
- **ATTACH.** Объём пристыковки обязан попадать в пустоту. Ниша после DETACH
  проходит проверку, пристыковка поверх целого материала отвергается.
- **CUT.** Пересечение с материалом — цель операции, поэтому `OVERLAP` для CUT
  не проверяется.
- **Пакет.** Области запросов сравниваются в общем кадре. Пересечение с
  положительным объёмом отвергается; касание гранью конфликтом не считается.
- **Разные кадры.** Области в разных кадрах не сравниваются напрямую: для
  этого потребовался бы полный `FrameGraph.pose`, который выходит за рамки
  локальной транзакции.

Допуск `overlapToleranceCubicMeters` компенсирует дискретизацию SDF. По
умолчанию это `1e-6 м³`, то есть единичные погрешности на границе вокселя не
ломают валидную пристыковку.

## 6. Ревизия, sequence и идемпотентность

- Принятая транзакционная операция увеличивает ревизию целевого тела **ровно
  один раз**, даже если кирпичная дельта пуста. Это делает ревизию надёжным
  маркером успешной операции, а не только изменения байтов.
- Каждая применённая операция увеличивает `sequence` ровно один раз и
  добавляет одну запись в журнал.
- Повторная отправка того же пакета с тем же `idempotencyKey` и тем же
  содержимым возвращает ранее принятые операции с `replayed() == true` и **не**
  увеличивает ревизию, `sequence` или журнал.
- Тот же ключ с другим содержимым отвергается как `IDEMPOTENCY_CONFLICT`;
  исходное состояние не меняется.
- Кэш идемпотентности ограничен `maxIdempotencyEntries`. Вытеснение не влияет
  на уже применённое состояние, но старый ключ после вытеснения может быть
  обработан как новый запрос — поэтому ключи должны быть уникальными на
  горизонте повторной доставки.

## 7. Конкурентные операции

`submit` и `commit` синхронизированы на мониторе мира. Два конкурентных
запроса с одной и той же `expectedRevision` обрабатываются по очереди: первый
увеличивает ревизию, второй получает `REVISION_CONFLICT`. Ровно один запрос
становится победителем; частичного применения и двух увеличений ревизии не
происходит.

Клиентские `apply(WorldOperation)` и legacy-мутаторы по-прежнему рассчитаны на
один симуляционный поток: реплика применяет уже проверенную последовательность
операций. Для серверного приёма запросов используется транзакционный API.

## 8. Лимиты

`WorldValidationLimits` задаются при создании мира и не входят в
`WorldSnapshot`/`contentHash`: это политика сервера, а не состояние.

| Поле | Значение по умолчанию | Смысл |
|---|---:|---|
| `maxShapeExtentMeters` | `100000` | максимальная сторона AABB формы |
| `maxBodyExtentMeters` | `100000` | максимальная сторона AABB тела после операции |
| `maxMaterialVolumeCubicMeters` | `1000000` | бюджет объёма одной операции |
| `overlapToleranceCubicMeters` | `1e-6` | допуск пересечения на границе вокселя |
| `maxOverlapSamples` | `16000000` | защита от неограниченного сканирования |
| `maxIdempotencyEntries` | `4096` | размер кэша ключей |

Пример ужесточения для теста или отдельного сервера:

```java
WorldValidationLimits limits = new WorldValidationLimits(
        512.0, 1024.0, 64.0, 1.0e-6, 1_000_000, 256);
AuthoritativeWorld world = AuthoritativeWorld.create(seed, parameters, limits);
```

Лимиты не мешают восстановлению снимка: `fromSnapshot(snapshot, limits)`
применяет политику к уже существующему состоянию.

## 9. Пример

```java
AuthoritativeWorld world = AuthoritativeWorld.create(seed, parameters);
BodyId body = world.staticBodies().keySet().iterator().next();
long revision = world.revisionOf(body);
FrameId frame = world.findStatic(body).orElseThrow().frame();

OperationRequest request = OperationRequest.build(
        body, frame,
        DamageShape.box(0.5, 4.8, 0.5, 0.4, 0.4, 0.4),
        1, revision, "build-request-7");

OperationResult result = world.submit(request);
if (!result.accepted()) {
    switch (result.rejection()) {
        case OVERLAP, REVISION_CONFLICT -> retryOrReport(result.message());
        default -> requestRejected(result.rejection());
    }
}
```

## 10. Проверки

Модуль `engine-world`, тестовый класс
`com.xamlo.engine.world.net.AuthoritativeValidationTest`:

- `overlappingBuildWithDifferentMaterialIsRejected` — пересекающийся BUILD
  отклоняется, ревизия/sequence/журнал не меняются.
- `validBuildChangesRevisionExactlyOnce` — валидная операция увеличивает
  ревизию и `sequence` ровно один раз.
- `repeatedRequestIsIdempotentAndDoesNotAdvanceRevisionOrSequence` — повтор
  идемпотентен.
- `sameIdempotencyKeyWithDifferentPayloadIsRejected` — конфликт ключа.
- `staleRevisionIsRejectedWithoutChangingState` — устаревшая ревизия.
- `wrongFrameAndUnsupportedKindAreRejected` — кадр и вид операции.
- `shapeBodyAndBudgetLimitsAreEnforced` — границы и бюджет.
- `overlappingRequestsInsideOneBatchAreRejectedAtomically` — пересечение в
  пакете.
- `invalidRequestRejectsWholeBatchBeforeApplyingValidOne` — атомарность.
- `nonOverlappingBatchAppliesEveryOperationOnce` — успешный пакет.
- `attachRequiresFreeVolumeAndExistingSource` — ATTACH в занятый объём и
  неизвестный источник.
- `concurrentRequestsWithSameRevisionProduceOneWinner` — конкурентные запросы.
- `cutAndBuildEachAdvanceRevisionExactlyOnce` — CUT и BUILD по отдельности
  увеличивают ревизию ровно один раз.
- `resultAccessorsAreConsistent` — контракт результата.

Команды:

```bash
cd /home/satomi/workspace/OpenSpaceFactory/worker/engine-src-236
JAVA_HOME=/home/satomi/.sdkman/candidates/java/temurin-19 \
    mvn -B clean install -DskipTests
JAVA_HOME=/home/satomi/.sdkman/candidates/java/temurin-19 \
    mvn -B -pl engine-world clean test
```

Итог прогона: 548 тестов в `engine-world`, 0 failures, 0 errors, 0 skipped;
новый класс — 15 тестов. Полный реактор — 1301 тест (`docs/engine/status.md`).

## 11. Ограничения и follow-up

- Пересечение проверяется по кирпичам узкой полосы, а не по полному
  иерархическому объёму. Paging и полный octree-обход — задача #238.
- Пакет не поддерживает две операции над одним и тем же телом в одной
  транзакции: клиент должен прислать два пакета с обновлённой ревизией. Это
  сознательное упрощение первого вертикального среза.
- Области в разных кадрах не сравниваются без `FrameGraph.pose`; на практике
  BUILD/CUT/ATTACH адресованы одному телу в его локальном кадре.
- Legacy-методы `build/cut/attach` сохранены для совместимости E6.13 и не
  применяют транзакционные лимиты. Новый серверный код должен использовать
  `submit`/`commit`.
- Contact resolution (#228), streaming (#230) и paging (#238) не затрагивались.

# Vendora ᴇɴ

**Vendora** is a configurable buyback shop plugin for **Paper 1.21.11**. Players sell items to the server shop and receive money through Vault-compatible economy plugins.

## Features

- **LIMITED** items have finite stock that decreases when players sell them.
- **UNLIMITED** items are accepted without a stock limit.
- Per-item price, enabled state, and maximum amount per transaction.
- Optional automatic restocking for each LIMITED item, with configurable interval and restock amount.
- GUI divided into LIMITED (left) and UNLIMITED (right) sections, decorated with purple and pink stained glass.
- Sell one item, up to a stack, the maximum allowed amount, or use the bulk-sell button.
- Admin editor GUI for item settings.
- Supports legacy `&` colors and HEX colors in the `&#RRGGBB` format.
- YAML configuration and no item categories.

## Requirements

| Requirement | Version |
|---|---|
| Minecraft server | Paper 1.21.11 |
| Java | 21 |
| Economy bridge | Vault |
| Economy provider | A plugin that registers a Vault economy service |

Vault and a compatible economy provider are required for transactions. Without them, the plugin can load, but selling items will not work.

## Installation

1. Install Paper 1.21.11 and Java 21.
2. Install Vault and a Vault-compatible economy plugin.
3. Download the Vendora JAR from the project's build artifacts or releases.
4. Put the JAR into the server's `plugins/` directory.
5. Start or restart the server.
6. Configure the generated files in `plugins/Vendora/`.

## Player usage

Use `/seller` or `/vendora` to open the shop.

| Action | Result |
|---|---|
| Left-click an item | Sell 1 item |
| Right-click an item | Sell up to a stack, respecting the item's transaction limit |
| Shift + left-click | Sell the maximum allowed amount |
| **Sell all** button | Sell eligible items from your inventory |
| Previous / next page | Switch pages |

The LIMITED section is on the left; UNLIMITED is on the right.

## Commands

The `/vendora` alias is also available.

| Command | Description | Permission |
|---|---|---|
| `/seller` or `/seller open` | Open the shop | Everyone |
| `/seller help` | Show admin command help | `vendora.admin` |
| `/seller edit` | Open the admin editor GUI | `vendora.admin` |
| `/seller list [limited\|unlimited]` | List items, optionally filtered by type | `vendora.admin` |
| `/seller add <id> <material> <price> LIMITED <stock> [max-per-sale]` | Add a LIMITED item | `vendora.admin` |
| `/seller add <id> <material> <price> UNLIMITED [max-per-sale]` | Add an UNLIMITED item | `vendora.admin` |
| `/seller remove <id>` | Remove an item from the catalog | `vendora.admin` |
| `/seller status <id>` | Show item settings and stock | `vendora.admin` |
| `/seller enable <id>` | Enable an item | `vendora.admin` |
| `/seller disable <id>` | Disable an item | `vendora.admin` |
| `/seller setprice <id> <price>` | Change an item's price | `vendora.admin` |
| `/seller setstock <id> <amount>` | Set stock for a LIMITED item | `vendora.admin` |
| `/seller restock <id> <amount>` | Set stock for a LIMITED item (alias) | `vendora.admin` |
| `/seller setmax <id> <amount>` | Set the per-transaction limit | `vendora.admin` |
| `/seller reload` | Reload configuration and item data | `vendora.admin` |
| `/seller info` | Show item counts and economy status | `vendora.admin` |

The `vendora.admin` permission defaults to server operators.

## Configuration

Vendora creates these files in `plugins/Vendora/`:

- `config.yml` — GUI title, currency symbol, optional filler material, player-facing messages, and the global automatic-restock interval in minutes. The GUI layout is fixed at 6 rows.
- `items.yml` — item definitions, prices, types, stock, restock settings, and transaction limits.
- `restock-data.yml` — saved automatic-restock schedule timestamps.

### Global restock setting in `config.yml`

```yaml
settings:
  restock:
    interval-minutes: 1440 # 24 hours
```

An individual LIMITED item can override this value with `restock.interval-minutes` in `items.yml`.

### Example `items.yml`

```yaml
items:
  stone:
    material: STONE
    name: "&fStone"
    type: UNLIMITED
    sell:
      enabled: true
      price: 0.5
    max-per-transaction: 64

  diamond:
    material: DIAMOND
    name: "&#b06dd2Diamond"
    type: LIMITED
    sell:
      enabled: true
      price: 100.0
    stock: 32
    restock:
      enabled: true
      amount: 32
    max-per-transaction: 16
```

### Item options

| Option | Description |
|---|---|
| `material` | Bukkit material name |
| `name` | Display name; supports `&` and `&#RRGGBB` colors |
| `type` | `LIMITED` or `UNLIMITED` |
| `sell.enabled` | Whether the shop accepts this item |
| `sell.price` | Money paid per item |
| `stock` | Remaining stock for LIMITED items |
| `restock.enabled` | Enable automatic restocking for a LIMITED item |
| `restock.interval-minutes` | Optional per-item override for the global interval in `config.yml`, in minutes |
| `restock.amount` | Stock value set at each automatic restock |
| `max-per-transaction` | Maximum amount accepted in one transaction |
| `gui-slot` | Optional GUI slot; `-1` or omitted uses automatic placement |

When an automatic restock interval elapses, the item's stock is set to `restock.amount`. UNLIMITED items do not use stock or automatic restocking.

## Building from source

Requirements: JDK 21 and Maven.

```bash
mvn clean package
```

The packaged JAR is created in Maven's `target/` directory.

## Permissions

| Permission | Default | Description |
|---|---|---|
| `vendora.admin` | Operators | Access to admin commands and the editor GUI |

## Links

- [Source code](https://github.com/QuantumSystemX/Vendora)
- [Issue tracker](https://github.com/QuantumSystemX/Vendora/issues)

---

# Vendora ʀᴜ

**Vendora** — настраиваемый плагин-скупщик для **Paper 1.21.11**. Игроки сдают предметы серверному магазину и получают деньги через экономику, совместимую с Vault.

## Возможности

- **LIMITED** — ограниченный запас, который уменьшается при сдаче предметов.
- **UNLIMITED** — безлимитный приём предметов.
- Отдельная цена, состояние включения и лимит за одну операцию для каждого товара.
- Настраиваемое автоматическое пополнение каждого LIMITED-товара: интервал и количество.
- GUI с секторами LIMITED (слева) и UNLIMITED (справа), оформленный фиолетовым и розовым стеклом.
- Сдача одного предмета, стака или максимально разрешённого количества; есть массовая сдача.
- GUI-редактор для администраторов.
- Поддержка legacy-цветов `&` и HEX-цветов формата `&#RRGGBB`.
- YAML-конфигурация, без категорий товаров.

## Требования

| Требование | Версия |
|---|---|
| Сервер Minecraft | Paper 1.21.11 |
| Java | 21 |
| Экономический мост | Vault |
| Экономический плагин | Плагин, регистрирующий Vault economy service |

Для проведения транзакций необходимы Vault и совместимый экономический плагин. Без подключённой экономики Vendora может загрузиться, но сдача предметов работать не будет.

## Установка

1. Установи Paper 1.21.11 и Java 21.
2. Установи Vault и совместимый с ним экономический плагин.
3. Скачай JAR Vendora из артефактов сборки или релизов проекта.
4. Помести JAR в папку сервера `plugins/`.
5. Запусти или перезапусти сервер.
6. Настрой файлы, созданные в `plugins/Vendora/`.

## Использование игроками

Введи `/seller` или `/vendora`, чтобы открыть скупщика.

| Действие | Результат |
|---|---|
| ЛКМ по товару | Сдать 1 предмет |
| ПКМ по товару | Сдать до стака с учётом лимита товара |
| Shift + ЛКМ | Сдать максимально разрешённое количество |
| Кнопка **Сдать всё** | Сдать подходящие предметы из инвентаря |
| Предыдущая / следующая страница | Переключение страниц |

Слева находится сектор LIMITED, справа — UNLIMITED.

## Команды

Также доступен алиас `/vendora`.

| Команда | Описание | Право |
|---|---|---|
| `/seller` или `/seller open` | Открыть скупщика | Все игроки |
| `/seller help` | Показать справку по админ-командам | `vendora.admin` |
| `/seller edit` | Открыть GUI-редактор | `vendora.admin` |
| `/seller list [limited\|unlimited]` | Список товаров или фильтр по типу | `vendora.admin` |
| `/seller add <id> <material> <price> LIMITED <stock> [max-per-sale]` | Добавить ограниченный товар | `vendora.admin` |
| `/seller add <id> <material> <price> UNLIMITED [max-per-sale]` | Добавить безлимитный товар | `vendora.admin` |
| `/seller remove <id>` | Удалить товар из каталога | `vendora.admin` |
| `/seller status <id>` | Показать настройки и остаток товара | `vendora.admin` |
| `/seller enable <id>` | Включить товар | `vendora.admin` |
| `/seller disable <id>` | Выключить товар | `vendora.admin` |
| `/seller setprice <id> <price>` | Изменить цену товара | `vendora.admin` |
| `/seller setstock <id> <amount>` | Установить остаток LIMITED-товара | `vendora.admin` |
| `/seller restock <id> <amount>` | Установить остаток LIMITED-товара (алиас) | `vendora.admin` |
| `/seller setmax <id> <amount>` | Установить максимум за одну операцию | `vendora.admin` |
| `/seller reload` | Перезагрузить конфигурацию и товары | `vendora.admin` |
| `/seller info` | Показать количество товаров и статус экономики | `vendora.admin` |

Право `vendora.admin` по умолчанию выдано операторам сервера.

## Конфигурация

Vendora создаёт файлы в `plugins/Vendora/`:

- `config.yml` — заголовок GUI, символ валюты, необязательный материал заполнителя, сообщения игрокам и глобальный интервал автопополнения в минутах. Размер GUI фиксирован: 6 рядов.
- `items.yml` — товары, цены, типы, остатки, пополнение и лимиты операций.
- `restock-data.yml` — сохранённое расписание автоматического пополнения.

### Глобальная настройка пополнения в `config.yml`

```yaml
settings:
  restock:
    interval-minutes: 1440 # 24 часа
```

Для отдельного товара LIMITED это значение можно переопределить параметром `restock.interval-minutes` в `items.yml`.

### Пример `items.yml`

```yaml
items:
  stone:
    material: STONE
    name: "&fКамень"
    type: UNLIMITED
    sell:
      enabled: true
      price: 0.5
    max-per-transaction: 64

  diamond:
    material: DIAMOND
    name: "&#b06dd2Алмаз"
    type: LIMITED
    sell:
      enabled: true
      price: 100.0
    stock: 32
    restock:
      enabled: true
      interval-minutes: 1440
      amount: 32
    max-per-transaction: 16
```

### Параметры товара

| Параметр | Значение |
|---|---|
| `material` | Название материала Bukkit |
| `name` | Отображаемое имя; поддерживаются цвета `&` и `&#RRGGBB` |
| `type` | `LIMITED` или `UNLIMITED` |
| `sell.enabled` | Включена ли скупка этого товара |
| `sell.price` | Сколько денег выдаётся за один предмет |
| `stock` | Остаток товара типа LIMITED |
| `restock.enabled` | Включить автопополнение товара LIMITED |
| `restock.interval-minutes` | Необязательное переопределение глобального интервала из `config.yml`, в минутах |
| `restock.amount` | Остаток, который устанавливается при пополнении |
| `max-per-transaction` | Максимальное количество предметов за одну операцию |
| `gui-slot` | Необязательный слот в GUI; `-1` или отсутствие параметра включает автоматическое размещение |

При автоматическом пополнении остаток товара устанавливается в значение `restock.amount` по истечении интервала. Для товаров UNLIMITED остаток и автопополнение не используются.

## Сборка из исходного кода

Требуются JDK 21 и Maven.

```bash
mvn clean package
```

Готовый JAR-файл плагина создаётся в папке Maven `target/`.

## Права

| Право | По умолчанию | Описание |
|---|---|---|
| `vendora.admin` | Операторы | Доступ к админ-командам и GUI-редактору |

## Ссылки

- [Исходный код](https://github.com/QuantumSystemX/Vendora)
- [Сообщить об ошибке](https://github.com/QuantumSystemX/Vendora/issues)

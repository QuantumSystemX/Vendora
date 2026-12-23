package ru.quantum.vendora;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class VendoraPlugin extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {
    private Economy economy;
    private final Map<String, ShopItem> items = new LinkedHashMap<>();
    private final Map<UUID, PendingEdit> pendingEdits = new java.util.concurrent.ConcurrentHashMap<>();
    private static final int[] EDITOR_LIST_SLOTS = {10,11,12,13,14,15,16,19,20,21,22,23,24,25,28,29,30,31,32,33,34,37,38,39,40,41,42,43};
    private String prefix;
    private File restockDataFile;
    private YamlConfiguration restockData;
    private YamlConfiguration itemsConfig;

    @Override public void onEnable() {
        saveDefaultConfig();
        saveResource("items.yml", false);
        reloadShop();
        PluginCommand sellerCommand = Objects.requireNonNull(getCommand("seller"), "seller command missing");
        sellerCommand.setExecutor(this);
        sellerCommand.setTabCompleter(this);
        Bukkit.getPluginManager().registerEvents(this, this);
        setupEconomy();
        Bukkit.getScheduler().runTaskTimer(this, this::processAutomaticRestocks, 20L * 60L, 20L * 60L);
        getLogger().info("Vendora enabled; loaded " + items.size() + " buyback items.");
    }

    private boolean setupEconomy() {
        if (Bukkit.getPluginManager().getPlugin("Vault") == null) { economy = null; return false; }
        RegisteredServiceProvider<Economy> rsp = getServer().getServicesManager().getRegistration(Economy.class);
        economy = rsp == null ? null : rsp.getProvider();
        return economy != null;
    }

    private void reloadShop() {
        reloadConfig();
        prefix = color(getConfig().getString("messages.prefix", "&8[&bVendora&8] "));
        items.clear();
        restockDataFile = new File(getDataFolder(), "restock-data.yml");
        restockData = YamlConfiguration.loadConfiguration(restockDataFile);
        File file = new File(getDataFolder(), "items.yml");
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        itemsConfig = yaml;
        ConfigurationSection section = yaml.getConfigurationSection("items");
        if (section == null) return;
        boolean removedLegacyCategories = false;
        boolean migratedRestockIntervals = false;
        Set<Material> loadedMaterials = EnumSet.noneOf(Material.class);
        for (String id : section.getKeys(false)) {
            ConfigurationSection s = section.getConfigurationSection(id);
            if (s == null) continue;
            if (!id.matches("[A-Za-z0-9_-]{1,32}")) {
                getLogger().warning("Invalid item ID '" + id + "'. Use 1-32 letters, digits, '_' or '-'.");
                continue;
            }
            String normalizedId = id.toLowerCase(Locale.ROOT);
            if (items.containsKey(normalizedId)) {
                getLogger().warning("Duplicate item ID (case-insensitive): " + id);
                continue;
            }
            if (s.contains("category")) {
                s.set("category", null);
                removedLegacyCategories = true;
            }
            Material material = Material.matchMaterial(s.getString("material", ""));
            if (material == null || !material.isItem() || material.isAir()) { getLogger().warning("Invalid material for item: " + id); continue; }
            String type = s.getString("type", "UNLIMITED");
            boolean limited = type.equalsIgnoreCase("LIMITED");
            if (!limited && !type.equalsIgnoreCase("UNLIMITED")) {
                getLogger().warning("Unknown type for " + id + "; expected LIMITED or UNLIMITED."); continue;
            }
            double price = s.getDouble("sell.price", -1);
            if (!Double.isFinite(price) || price < 0) { getLogger().warning("Invalid sell.price for " + id); continue; }
            if (loadedMaterials.contains(material)) {
                getLogger().warning("Duplicate material " + material + " for item " + id + "; only the first valid catalog entry is loaded.");
                continue;
            }
            loadedMaterials.add(material);
            long intervalMinutes = s.contains("restock.interval-minutes")
                ? s.getLong("restock.interval-minutes")
                : Math.min(s.getLong("restock.interval-hours", 24L), Long.MAX_VALUE / 3_600_000L) * 60L;
            intervalMinutes = Math.max(1L, Math.min(intervalMinutes, Long.MAX_VALUE / 60_000L));
            if (limited && !s.contains("restock.interval-minutes")) {
                s.set("restock.interval-minutes", intervalMinutes);
                s.set("restock.interval-hours", null);
                migratedRestockIntervals = true;
            }
            items.put(normalizedId, new ShopItem(id, material,
                color(s.getString("name", id)),
                s.getBoolean("sell.enabled", true), price, limited,
                Math.max(0, s.getInt("stock", 0)),
                Math.max(1, s.getInt("max-per-transaction", 64)),
                limited && s.getBoolean("restock.enabled", false),
                intervalMinutes,
                Math.max(0, s.getInt("restock.amount", s.getInt("stock", 0))), s.getInt("gui-slot", -1)));
        }
        if (removedLegacyCategories || migratedRestockIntervals) {
            try {
                yaml.save(file);
                if (removedLegacyCategories) getLogger().info("Removed obsolete category fields from items.yml.");
                if (migratedRestockIntervals) getLogger().info("Migrated LIMITED item restock intervals to interval-minutes in items.yml.");
            } catch (IOException e) {
                getLogger().warning("Could not update items.yml: " + e.getMessage());
            }
        }
        initializeRestockSchedules();
    }

    private void initializeRestockSchedules() {
        long now = System.currentTimeMillis();
        boolean changed = false;
        for (ShopItem item : items.values()) {
            if (!item.limited || !item.autoRestock) {
                String nextKey = "next." + item.id;
                String intervalKey = "interval." + item.id;
                if (restockData.contains(nextKey) || restockData.contains(intervalKey)) {
                    restockData.set(nextKey, null);
                    restockData.set(intervalKey, null);
                    changed = true;
                }
                continue;
            }
            String key = "next." + item.id;
            String intervalKey = "interval." + item.id;
            long next = restockData.getLong(key, 0L);
            long savedInterval = restockData.getLong(intervalKey, -1L);
            if (next <= 0L || savedInterval != item.restockIntervalMillis) {
                restockData.set(key, nextRestockAt(now, item.restockIntervalMillis));
                restockData.set(intervalKey, item.restockIntervalMillis);
                changed = true;
            } else if (now >= next) {
                int previousStock = item.stock;
                item.stock = item.restockAmount;
                if (saveItem(item, "stock", item.stock)) {
                    restockData.set(key, nextRestockAt(now, item.restockIntervalMillis));
                    changed = true;
                    getLogger().info("Automatically restocked " + item.id + " to " + item.stock + ".");
                } else {
                    item.stock = previousStock;
                }
            }
        }
        if (changed) saveRestockData();
    }

    private void processAutomaticRestocks() {
        if (restockData == null) return;
        long now = System.currentTimeMillis();
        boolean changed = false;
        for (ShopItem item : items.values()) {
            if (!item.limited || !item.autoRestock) continue;
            String key = "next." + item.id;
            long next = restockData.getLong(key, 0L);
            if (next <= 0L) {
                restockData.set(key, nextRestockAt(now, item.restockIntervalMillis));
                restockData.set("interval." + item.id, item.restockIntervalMillis);
                changed = true;
                continue;
            }
            if (now < next) continue;
            int previousStock = item.stock;
            item.stock = item.restockAmount;
            if (saveItem(item, "stock", item.stock)) {
                restockData.set(key, nextRestockAt(now, item.restockIntervalMillis));
                restockData.set("interval." + item.id, item.restockIntervalMillis);
                changed = true;
                getLogger().info("Automatically restocked " + item.id + " to " + item.stock + ".");
            } else {
                item.stock = previousStock;
            }
        }
        if (changed) saveRestockData();
    }

    private long nextRestockAt(long now, long intervalMillis) {
        return intervalMillis > Long.MAX_VALUE - now ? Long.MAX_VALUE : now + intervalMillis;
    }

    private void saveRestockData() {
        if (restockData == null || restockDataFile == null) return;
        try { restockData.save(restockDataFile); }
        catch (IOException e) { getLogger().severe("Could not save restock-data.yml: " + e.getMessage()); }
    }

    private void ensureRestockSchedule(ShopItem item) {
        if (restockData == null) return;
        String key = "next." + item.id;
        if (item.limited && item.autoRestock) {
            long now = System.currentTimeMillis();
            long savedInterval = restockData.getLong("interval." + item.id, -1L);
            if (restockData.getLong(key, 0L) <= 0L || savedInterval != item.restockIntervalMillis) {
                restockData.set(key, nextRestockAt(now, item.restockIntervalMillis));
                restockData.set("interval." + item.id, item.restockIntervalMillis);
                saveRestockData();
            }
        } else {
            restockData.set(key, null);
            restockData.set("interval." + item.id, null);
            saveRestockData();
        }
    }

    private boolean isValidGuiSlot(int slot, boolean limited) {
        int row = slot / 9;
        int column = slot % 9;
        if (row < 1 || row > 4) return false;
        return limited ? column >= 1 && column <= 3 && slot != 11
                       : column >= 5 && column <= 7 && slot != 15;
    }

    private static final Pattern HEX_COLOR_PATTERN = Pattern.compile("(?i)&#([0-9a-f]{6})");

    private String color(String s) {
        if (s == null || s.isEmpty()) return "";

        Matcher matcher = HEX_COLOR_PATTERN.matcher(s);
        StringBuffer converted = new StringBuffer();
        while (matcher.find()) {
            String hex = matcher.group(1);
            StringBuilder legacyHex = new StringBuilder("§x");
            for (int i = 0; i < hex.length(); i++) {
                legacyHex.append('§').append(hex.charAt(i));
            }
            matcher.appendReplacement(converted, Matcher.quoteReplacement(legacyHex.toString()));
        }
        matcher.appendTail(converted);

        return ChatColor.translateAlternateColorCodes('&', converted.toString());
    }
    private String msg(String key) { return prefix + color(getConfig().getString("messages." + key, "&cMissing message: " + key)); }
    private void send(Player p, String key) { p.sendMessage(msg(key)); }
    private String money(double n) { return String.format(Locale.US, "%.2f", n); }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("open")) {
            if (!(sender instanceof Player p)) { sender.sendMessage(msg("player-only")); return true; }
            openShop(p);
            return true;
        }

        if (!sender.hasPermission("vendora.admin")) {
            sender.sendMessage(msg("no-permission"));
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "help" -> {
                sender.sendMessage(color("&d&lVendora &8— &fадминистрирование"));
                sender.sendMessage(color("&e/seller list [limited|unlimited] &7— список товаров"));
                sender.sendMessage(color("&e/seller add <id> <материал> <цена> <LIMITED|UNLIMITED> [остаток] &7— добавить товар"));
                sender.sendMessage(color("&e/seller remove <id> &7— удалить товар из каталога"));
                sender.sendMessage(color("&e/seller status <id> &7— информация о товаре"));
                sender.sendMessage(color("&e/seller enable <id> &7— включить товар"));
                sender.sendMessage(color("&e/seller disable <id> &7— выключить товар"));
                sender.sendMessage(color("&e/seller setprice <id> <цена> &7— изменить цену"));
                sender.sendMessage(color("&e/seller setstock <id> <кол-во> &7— изменить остаток LIMITED"));
                sender.sendMessage(color("&e/seller setmax <id> <кол-во> &7— свой лимит сдачи за одну операцию"));
                sender.sendMessage(color("&e/seller reload &7— перезагрузить конфигурацию"));
                sender.sendMessage(color("&e/seller info &7— состояние плагина"));
            }
            case "edit" -> { if (!(sender instanceof Player p)) sender.sendMessage(msg("player-only")); else openEditor(p); }
            case "add" -> addShopItem(sender, args);
            case "remove" -> removeShopItem(sender, args);
            case "reload" -> {
                reloadShop();
                setupEconomy();
                sender.sendMessage(msg("reloaded"));
            }
            case "info" -> {
                setupEconomy();
                long limited = items.values().stream().filter(item -> item.limited).count();
                long unlimited = items.size() - limited;
                sender.sendMessage(prefix + color("&7Всего товаров: &f" + items.size()
                    + " &8| &7LIMITED: &f" + limited + " &8| &7UNLIMITED: &f" + unlimited));
                sender.sendMessage(prefix + color("&7Экономика: &f" + (economy == null ? "&cне подключена" : "&aподключена")));
            }
            case "list" -> {
                String filter = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "all";
                if (!filter.equals("all") && !filter.equals("limited") && !filter.equals("unlimited")) {
                    sender.sendMessage(color("&cИспользование: /seller list [limited|unlimited]"));
                    return true;
                }
                sender.sendMessage(color("&d&lVendora &8— &fкаталог товаров"));
                int count = 0;
                for (ShopItem item : items.values()) {
                    if (filter.equals("limited") && !item.limited) continue;
                    if (filter.equals("unlimited") && item.limited) continue;
                    String type = item.limited ? "&5LIMITED" : "&dUNLIMITED";
                    String state = item.enabled ? "&aвключён" : "&cвыключен";
                    String stock = item.limited ? " &8| &7Остаток: &f" + item.stock : "";
                    sender.sendMessage(color("&7• &f" + item.id + " &8— " + type + " &8| &7Цена: &a"
                        + money(item.price) + getConfig().getString("settings.currency-symbol", "$")
                        + " &8| " + state + stock));
                    count++;
                }
                if (count == 0) sender.sendMessage(color("&7Товаров пока нет."));
            }
            case "status" -> {
                if (args.length < 2) { sender.sendMessage(color("&cИспользование: /seller status <id>")); return true; }
                ShopItem item = items.get(args[1].toLowerCase(Locale.ROOT));
                if (item == null) { sender.sendMessage(msg("invalid-item")); return true; }
                sender.sendMessage(color("&d&lVendora &8— &f" + item.id));
                sender.sendMessage(color("&7Материал: &f" + item.material.name()));
                sender.sendMessage(color("&7Тип: " + (item.limited ? "&5LIMITED" : "&dUNLIMITED")));
                sender.sendMessage(color("&7Цена: &a" + money(item.price) + getConfig().getString("settings.currency-symbol", "$")));
                sender.sendMessage(color("&7Статус: " + (item.enabled ? "&aвключён" : "&cвыключен")));
                sender.sendMessage(color("&7Максимум за одну операцию: &f" + item.maxPerTransaction));
                if (item.limited) {
                    sender.sendMessage(color("&7Остаток: &f" + item.stock));
                    sender.sendMessage(color("&7Автопополнение: " + (item.autoRestock ? "&aвключено" : "&cвыключено")));
                    if (item.autoRestock) sender.sendMessage(color("&7Интервал: &f" + (item.restockIntervalMillis / 60000L)
                        + " мин. &8| &7Целевой запас: &f" + item.restockAmount));
                }
            }
            case "enable", "disable" -> {
                if (args.length < 2) { sender.sendMessage(color("&cИспользование: /seller " + args[0] + " <id>")); return true; }
                ShopItem item = items.get(args[1].toLowerCase(Locale.ROOT));
                if (item == null) { sender.sendMessage(msg("invalid-item")); return true; }
                boolean enabled = args[0].equalsIgnoreCase("enable");
                boolean previous = item.enabled;
                item.enabled = enabled;
                if (!saveItem(item, "sell.enabled", enabled)) {
                    item.enabled = previous;
                    sender.sendMessage(msg("transaction-error"));
                    return true;
                }
                sender.sendMessage(color("&aТовар &f" + item.id + (enabled ? " &aвключён." : " &cвыключен.")));
            }
            case "restock", "setstock" -> {
                if (args.length < 3) { sender.sendMessage(color("&cИспользование: /seller setstock <id> <количество>")); return true; }
                ShopItem item = items.get(args[1].toLowerCase(Locale.ROOT));
                Integer n = nonNegativeInt(args[2]);
                if (item == null) { sender.sendMessage(msg("invalid-item")); return true; }
                if (!item.limited) { sender.sendMessage(msg("unlimited-item")); return true; }
                if (n == null) { sender.sendMessage(msg("invalid-number")); return true; }
                int previous = item.stock;
                item.stock = n;
                if (!saveItem(item, "stock", n)) {
                    item.stock = previous;
                    sender.sendMessage(msg("transaction-error"));
                    return true;
                }
                sender.sendMessage(msg("restocked").replace("{item}", item.id).replace("{stock}", String.valueOf(n)));
            }
            case "setmax" -> {
                if (args.length < 3) { sender.sendMessage(color("&cИспользование: /seller setmax <id> <количество>")); return true; }
                ShopItem item = items.get(args[1].toLowerCase(Locale.ROOT));
                Integer n = positiveInt(args[2]);
                if (item == null) { sender.sendMessage(msg("invalid-item")); return true; }
                if (n == null) { sender.sendMessage(msg("invalid-number")); return true; }
                int previous = item.maxPerTransaction;
                item.maxPerTransaction = n;
                if (!saveItem(item, "max-per-transaction", n)) {
                    item.maxPerTransaction = previous;
                    sender.sendMessage(msg("transaction-error"));
                    return true;
                }
                sender.sendMessage(color("&aЛимит товара &f" + item.id + " &aза одну операцию установлен: &f" + n));
            }
            case "setprice" -> {
                if (args.length < 3) { sender.sendMessage(color("&cИспользование: /seller setprice <id> <цена>")); return true; }
                ShopItem item = items.get(args[1].toLowerCase(Locale.ROOT));
                if (item == null) { sender.sendMessage(msg("invalid-item")); return true; }
                try {
                    double price = Double.parseDouble(args[2].replace(',', '.'));
                    if (!Double.isFinite(price) || price < 0) throw new NumberFormatException();
                    double previous = item.price;
                    item.price = price;
                    if (!saveItem(item, "sell.price", price)) {
                        item.price = previous;
                        sender.sendMessage(msg("transaction-error"));
                        return true;
                    }
                    sender.sendMessage(msg("price-updated").replace("{item}", item.id).replace("{price}", money(price)));
                } catch (NumberFormatException e) {
                    sender.sendMessage(msg("invalid-number"));
                }
            }
            default -> sender.sendMessage(color("&cНеизвестная команда. Используй &e/seller help&c."));
        }
        return true;
    }

    private void removeShopItem(CommandSender sender, String[] args) {
        if (args.length != 2) {
            sender.sendMessage(color("&cИспользование: /seller remove <id>"));
            return;
        }

        String id = args[1].toLowerCase(Locale.ROOT);
        ShopItem item = items.get(id);
        if (item == null) {
            sender.sendMessage(msg("invalid-item"));
            return;
        }

        File file = new File(getDataFolder(), "items.yml");
        YamlConfiguration yaml = itemsConfig;
        if (yaml == null) { sender.sendMessage(color("&cКонфигурация товаров не загружена.")); return; }
        String itemPath = "items." + item.id;
        if (!yaml.contains(itemPath)) {
            sender.sendMessage(color("&cЗапись товара не найдена в items.yml. Перезагрузи Vendora и проверь файл."));
            return;
        }

        Object removedConfig = yaml.get(itemPath);
        yaml.set(itemPath, null);
        try {
            yaml.save(file);
        } catch (IOException e) {
            yaml.set(itemPath, removedConfig);
            getLogger().severe("Could not remove item " + item.id + ": " + e.getMessage());
            sender.sendMessage(color("&cНе удалось сохранить items.yml. Товар не удалён из памяти."));
            return;
        }

        items.remove(id);
        if (restockData != null) {
            restockData.set("next." + item.id, null);
            restockData.set("interval." + item.id, null);
            saveRestockData();
        }

        sender.sendMessage(color("&aТовар &f" + item.id + " &aудалён из каталога Vendora."));
    }

    private void addShopItem(CommandSender sender, String[] args) {
        if (args.length < 5 || args.length > 7) {
            sender.sendMessage(color("&cФормат: /seller add <id> <материал> <цена> LIMITED <остаток> [макс-за-раз]"));
            sender.sendMessage(color("&cИли: /seller add <id> <материал> <цена> UNLIMITED [макс-за-раз]"));
            return;
        }

        String rawId = args[1];
        if (!rawId.matches("[A-Za-z0-9_-]{1,32}")) {
            sender.sendMessage(color("&cID: только латинские буквы, цифры, дефис и подчёркивание (до 32 символов)."));
            return;
        }
        String id = rawId.toLowerCase(Locale.ROOT);
        if (items.containsKey(id)) {
            sender.sendMessage(color("&cТовар с ID &f" + id + " &cуже существует."));
            return;
        }

        Material material = Material.matchMaterial(args[2]);
        if (material == null || !material.isItem() || material.isAir()) {
            sender.sendMessage(color("&cНеизвестный или неподходящий материал: &f" + args[2]));
            return;
        }
        if (items.values().stream().anyMatch(existing -> existing.material == material)) {
            sender.sendMessage(color("&cМатериал &f" + material.name() + " &cуже есть в каталоге. Для одного материала разрешена одна запись."));
            return;
        }

        double price;
        try {
            price = Double.parseDouble(args[3].replace(',', '.'));
            if (!Double.isFinite(price) || price < 0) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            sender.sendMessage(color("&cЦена должна быть числом не меньше нуля."));
            return;
        }

        boolean limited;
        if (args[4].equalsIgnoreCase("LIMITED")) limited = true;
        else if (args[4].equalsIgnoreCase("UNLIMITED")) limited = false;
        else {
            sender.sendMessage(color("&cТип должен быть LIMITED или UNLIMITED."));
            return;
        }

        int stock = 0;
        int maxPerTransaction = 64;
        if (limited) {
            if (args.length < 6 || args.length > 7) {
                sender.sendMessage(color("&cLIMITED: /seller add <id> <материал> <цена> LIMITED <остаток> [макс-за-раз]"));
                return;
            }
            try {
                stock = Integer.parseInt(args[5]);
                if (stock < 0) throw new NumberFormatException();
            } catch (NumberFormatException e) {
                sender.sendMessage(color("&cОстаток LIMITED должен быть целым числом от 0."));
                return;
            }
            if (args.length == 7) {
                Integer limit = positiveInt(args[6]);
                if (limit == null) { sender.sendMessage(color("&cМаксимум за операцию должен быть положительным числом.")); return; }
                maxPerTransaction = limit;
            }
        } else {
            if (args.length > 6) {
                sender.sendMessage(color("&cUNLIMITED: /seller add <id> <материал> <цена> UNLIMITED [макс-за-раз]"));
                return;
            }
            if (args.length == 6) {
                Integer limit = positiveInt(args[5]);
                if (limit == null) { sender.sendMessage(color("&cМаксимум за операцию должен быть положительным числом.")); return; }
                maxPerTransaction = limit;
            }
        }

        File file = new File(getDataFolder(), "items.yml");
        YamlConfiguration yaml = itemsConfig;
        if (yaml == null) { sender.sendMessage(color("&cКонфигурация товаров не загружена.")); return; }
        String itemPath = "items." + id;
        if (yaml.contains(itemPath)) {
            sender.sendMessage(color("&cID &f" + id + " &cуже занят в items.yml. Проверь конфигурацию."));
            return;
        }

        String displayName = "&f" + id.replace('_', ' ').replace('-', ' ');
        yaml.set(itemPath + ".material", material.name());
        yaml.set(itemPath + ".name", displayName);
        yaml.set(itemPath + ".type", limited ? "LIMITED" : "UNLIMITED");
        yaml.set(itemPath + ".sell.enabled", true);
        yaml.set(itemPath + ".sell.price", price);
        yaml.set(itemPath + ".max-per-transaction", maxPerTransaction);
        if (limited) {
            yaml.set(itemPath + ".stock", stock);
            yaml.set(itemPath + ".restock.enabled", false);
            yaml.set(itemPath + ".restock.interval-minutes", 1440);
            yaml.set(itemPath + ".restock.amount", Math.max(1, stock));
        }

        try {
            yaml.save(file);
        } catch (IOException e) {
            yaml.set(itemPath, null);
            getLogger().severe("Could not save new item " + id + ": " + e.getMessage());
            sender.sendMessage(color("&cНе удалось сохранить товар в items.yml. Проверь консоль сервера."));
            return;
        }

        ShopItem item = new ShopItem(id, material, color(displayName), true, price,
            limited, stock, maxPerTransaction, false, 24L, Math.max(1, stock), -1);
        items.put(id, item);
        sender.sendMessage(color("&aТовар &f" + id + " &aдобавлен!"));
        sender.sendMessage(color("&7Материал: &f" + material.name() + " &8| &7Цена: &a" + money(price)
            + getConfig().getString("settings.currency-symbol", "$")
            + " &8| &7Тип: " + (limited ? "&5LIMITED &8| &7Остаток: &f" + stock : "&dUNLIMITED")
            + " &8| &7Макс. за операцию: &f" + maxPerTransaction));
    }

    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission("vendora.admin")) {
            return args.length == 1 ? filterSuggestions(args[0], List.of("open")) : Collections.emptyList();
        }

        List<String> suggestions = new ArrayList<>();
        if (args.length == 1) {
            suggestions.addAll(Arrays.asList("open", "edit", "help", "reload", "info", "list", "status",
                "enable", "disable", "setprice", "setstock", "setmax", "restock", "add", "remove"));
            return filterSuggestions(args[0], suggestions);
        }

        String subcommand = args[0].toLowerCase(Locale.ROOT);
        if (subcommand.equals("add")) {
            if (args.length == 3) {
                for (Material material : Material.values()) {
                    if (material.isItem() && !material.isAir()) suggestions.add(material.name());
                }
                return filterSuggestions(args[2], suggestions);
            }
            if (args.length == 5) {
                return filterSuggestions(args[4], Arrays.asList("LIMITED", "UNLIMITED"));
            }
            if (args.length == 6 && args[4].equalsIgnoreCase("LIMITED")) {
                return filterSuggestions(args[5], Arrays.asList("0", "16", "32", "64"));
            }
            if ((args.length == 6 && args[4].equalsIgnoreCase("UNLIMITED"))
                || (args.length == 7 && args[4].equalsIgnoreCase("LIMITED"))) {
                return filterSuggestions(args[args.length - 1], Arrays.asList("1", "8", "16", "32", "64"));
            }
            return Collections.emptyList();
        }
        if (args.length == 2 && subcommand.equals("list")) {
            return filterSuggestions(args[1], Arrays.asList("limited", "unlimited"));
        }

        if (args.length == 2 && Arrays.asList("status", "enable", "disable", "setprice", "setstock", "setmax", "restock", "remove").contains(subcommand)) {
            for (ShopItem item : items.values()) {
                if ((subcommand.equals("setstock") || subcommand.equals("restock")) && !item.limited) continue;
                suggestions.add(item.id);
            }
            return filterSuggestions(args[1], suggestions);
        }

        if (args.length == 3 && (subcommand.equals("setstock") || subcommand.equals("restock"))) {
            ShopItem item = items.get(args[1].toLowerCase(Locale.ROOT));
            if (item != null && item.limited) suggestions.add(String.valueOf(item.stock));
            return filterSuggestions(args[2], suggestions);
        }

        if (args.length == 3 && subcommand.equals("setmax")) {
            ShopItem item = items.get(args[1].toLowerCase(Locale.ROOT));
            if (item != null) suggestions.add(String.valueOf(item.maxPerTransaction));
            return filterSuggestions(args[2], suggestions);
        }

        if (args.length == 3 && subcommand.equals("setprice")) {
            ShopItem item = items.get(args[1].toLowerCase(Locale.ROOT));
            if (item != null) suggestions.add(money(item.price));
            return filterSuggestions(args[2], suggestions);
        }

        return Collections.emptyList();
    }

    private List<String> filterSuggestions(String input, List<String> candidates) {
        String prefix = input == null ? "" : input.toLowerCase(Locale.ROOT);
        List<String> matches = new ArrayList<>();
        for (String candidate : candidates) {
            if (candidate.toLowerCase(Locale.ROOT).startsWith(prefix)) matches.add(candidate);
        }
        matches.sort(String.CASE_INSENSITIVE_ORDER);
        return matches;
    }

    private Integer positiveInt(String value) {
        try { int n = Integer.parseInt(value); return n > 0 ? n : null; } catch (NumberFormatException e) { return null; }
    }

    private Integer nonNegativeInt(String value) {
        try { int n = Integer.parseInt(value); return n >= 0 ? n : null; } catch (NumberFormatException e) { return null; }
    }

    private boolean saveItem(ShopItem item, String path, Object value) {
        File file = new File(getDataFolder(), "items.yml");
        YamlConfiguration yaml = itemsConfig;
        if (yaml == null) return false;
        String configPath = "items." + item.id + "." + path;
        Object previous = yaml.get(configPath);
        yaml.set(configPath, value);
        try {
            yaml.save(file);
            return true;
        } catch (IOException e) {
            yaml.set(configPath, previous);
            getLogger().severe("Could not save items.yml: " + e.getMessage());
            return false;
        }
    }

    private void openShop(Player player) {
        openShop(player, 0);
    }

    private void openShop(Player player, int requestedPage) {
        List<ShopItem> limitedItems = new ArrayList<>();
        List<ShopItem> unlimitedItems = new ArrayList<>();
        for (ShopItem item : items.values()) {
            if (item.limited) limitedItems.add(item);
            else unlimitedItems.add(item);
        }

        int pageCount = Math.max(1, (Math.max(limitedItems.size(), unlimitedItems.size()) + 8) / 9);
        int page = Math.max(0, Math.min(requestedPage, pageCount - 1));
        Map<Integer, ShopItem> displayedItems = new LinkedHashMap<>();
        Inventory inv = Bukkit.createInventory(new ShopHolder(displayedItems, page), 54,
            color(getConfig().getString("settings.title", "&8Скупщик предметов")));

        Material purple = Material.PURPLE_STAINED_GLASS_PANE;
        Material pink = Material.PINK_STAINED_GLASS_PANE;

        // Outer frame: alternating purple and pink stained glass.
        for (int slot = 0; slot < 9; slot++) {
            inv.setItem(slot, menuButton(slot % 2 == 0 ? purple : pink, " ", Collections.emptyList()));
            inv.setItem(45 + slot, menuButton(slot % 2 == 0 ? pink : purple, " ", Collections.emptyList()));
        }
        // Side borders and the vertical divider separate LIMITED from UNLIMITED.
        for (int row = 1; row <= 4; row++) {
            inv.setItem(row * 9, menuButton(row % 2 == 0 ? purple : pink, " ", Collections.emptyList()));
            inv.setItem(row * 9 + 8, menuButton(row % 2 == 0 ? pink : purple, " ", Collections.emptyList()));
            inv.setItem(row * 9 + 4, menuButton(row % 2 == 0 ? pink : purple, " ", Collections.emptyList()));
        }
        inv.setItem(49, menuButton(pink, " ", Collections.emptyList()));

        inv.setItem(11, menuButton(Material.AMETHYST_SHARD, "&5&lLIMITED",
            Arrays.asList("&7ЛЕВЫЙ СЕКТОР", "&7Товары с ограниченным запасом.", "&7Всего товаров: &f" + limitedItems.size())));
        inv.setItem(15, menuButton(Material.NETHER_STAR, "&d&lUNLIMITED",
            Arrays.asList("&7ПРАВЫЙ СЕКТОР", "&7Приём без ограничения количества.", "&7Всего товаров: &f" + unlimitedItems.size())));

        int[] limitedSlots = {19, 20, 21, 28, 29, 30, 37, 38, 39};
        int[] unlimitedSlots = {23, 24, 25, 32, 33, 34, 41, 42, 43};
        int start = page * 9;
        placeSectionItems(inv, displayedItems, limitedItems, start, limitedSlots, true);
        placeSectionItems(inv, displayedItems, unlimitedItems, start, unlimitedSlots, false);

        inv.setItem(45, menuButton(pink, "&cЗакрыть", List.of("&7Закрыть меню")));
        inv.setItem(46, menuButton(Material.ARROW, "&eПредыдущая страница", List.of("&7Страница " + Math.max(1, page) + " из " + pageCount)));
        inv.setItem(47, menuButton(Material.HOPPER, "&a&lСдать всё",
            Arrays.asList("&7Сдать товары из инвентаря", "&7с учётом лимита каждого товара.", "", "&eНажми, чтобы продать.")));
        inv.setItem(48, menuButton(Material.BOOK, "&b&lКак продавать?",
            Arrays.asList("&7ЛКМ по товару — продать 1 шт.", "&7ПКМ — продать до стака.", "&7Shift + ЛКМ — продать всё", "&7количество этого товара.")));
        inv.setItem(50, menuButton(Material.PAPER, "&dСтраница &f" + (page + 1) + "&7/&f" + pageCount,
            Arrays.asList("&7Страницы обоих секторов", "&7переключаются одновременно.")));
        inv.setItem(52, menuButton(Material.ARROW, "&eСледующая страница", List.of("&7Страница " + Math.min(pageCount, page + 2) + " из " + pageCount)));
        inv.setItem(53, menuButton(purple, "&cЗакрыть", List.of("&7Закрыть меню")));

        fillConfiguredFiller(inv);
        player.openInventory(inv);
    }

    private void placeSectionItems(Inventory inventory, Map<Integer, ShopItem> displayed,
                                   List<ShopItem> sectionItems, int start, int[] defaultSlots, boolean limited) {
        int end = Math.min(start + 9, sectionItems.size());
        if (start >= end) return;
        List<ShopItem> pageItems = sectionItems.subList(start, end);
        Map<ShopItem, Integer> assigned = new LinkedHashMap<>();
        Set<Integer> occupied = new HashSet<>();

        // Reserve valid custom slots first; duplicate assignments fall back to free slots.
        for (ShopItem item : pageItems) {
            if (isValidGuiSlot(item.guiSlot, limited) && occupied.add(item.guiSlot)) {
                assigned.put(item, item.guiSlot);
            }
        }

        List<Integer> candidates = new ArrayList<>();
        for (int slot : defaultSlots) candidates.add(slot);
        int[] extraSlots = limited ? new int[]{10, 12} : new int[]{14, 16};
        for (int slot : extraSlots) candidates.add(slot);

        for (ShopItem item : pageItems) {
            if (assigned.containsKey(item)) continue;
            for (int slot : candidates) {
                if (occupied.add(slot)) {
                    assigned.put(item, slot);
                    break;
                }
            }
        }

        for (Map.Entry<ShopItem, Integer> entry : assigned.entrySet()) {
            displayed.put(entry.getValue(), entry.getKey());
            inventory.setItem(entry.getValue(), icon(entry.getKey()));
        }
    }

    private ItemStack menuButton(Material material, String name, List<String> lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(color(name));
            if (!lore.isEmpty()) {
                List<String> colored = new ArrayList<>();
                for (String line : lore) colored.add(color(line));
                meta.setLore(colored);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private void fillConfiguredFiller(Inventory inventory) {
        if (!getConfig().getBoolean("settings.filler.enabled", false)) return;
        String materialName = getConfig().getString("settings.filler.material", "BLACK_STAINED_GLASS_PANE");
        Material filler = Material.matchMaterial(materialName == null ? "" : materialName);
        if (filler == null || !filler.isItem() || filler.isAir()) {
            getLogger().warning("Invalid settings.filler.material: " + materialName + "; using BLACK_STAINED_GLASS_PANE.");
            filler = Material.BLACK_STAINED_GLASS_PANE;
        }
        String name = getConfig().getString("settings.filler.name", " ");
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            if (inventory.getItem(slot) == null) inventory.setItem(slot, menuButton(filler, name, List.of()));
        }
    }

    private ItemStack icon(ShopItem item) {
        ItemStack stack = new ItemStack(item.material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(color(item.name));
            List<String> lore = new ArrayList<>();
            lore.add(color("&8&m----------------"));
            lore.add(color("&7Тип: " + (item.limited ? "&6Ограниченный" : "&aБезлимитный")));
            lore.add(color("&7Цена за штуку: &a" + money(item.price) + getConfig().getString("settings.currency-symbol", "$")));
            lore.add(color(item.limited ? "&7Остаток: &e" + item.stock : "&7Остаток: &a∞"));
            lore.add(color("&7Максимум за операцию: &f" + item.maxPerTransaction));
            lore.add(color("&8&m----------------"));
            lore.add(color("&eЛКМ &7— продать 1 шт."));
            lore.add(color("&eПКМ &7— продать до стака."));
            lore.add(color("&eShift + ЛКМ &7— продать максимум."));
            meta.setLore(lore);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    @EventHandler public void onInventoryDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (holder instanceof ShopHolder || holder instanceof EditorHolder) event.setCancelled(true);
    }

    @EventHandler public void onPlayerQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        pendingEdits.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler public void onInventoryClick(InventoryClickEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof EditorHolder editor) { handleEditorClick(event, editor); return; }
        if (!(event.getView().getTopInventory().getHolder() instanceof ShopHolder holder)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (event.getClickedInventory() != event.getView().getTopInventory()) return;

        int slot = event.getRawSlot();
        if (slot == 45 || slot == 53) {
            if (!event.isLeftClick()) return;
            player.closeInventory();
            return;
        }
        if (slot == 46) {
            if (!event.isLeftClick()) return;
            openShop(player, holder.page - 1);
            return;
        }
        if (slot == 52) {
            if (!event.isLeftClick()) return;
            openShop(player, holder.page + 1);
            return;
        }
        if (slot == 47) {
            if (!event.isLeftClick()) return;
            if (!setupEconomy()) { send(player, "economy-missing"); return; }
            Set<Material> processedMaterials = EnumSet.noneOf(Material.class);
            for (ShopItem item : items.values()) {
                if (item.enabled && processedMaterials.add(item.material)) sell(player, item, Integer.MAX_VALUE);
            }
            openShop(player, holder.page);
            return;
        }
        if (slot == 48 || slot == 49 || slot == 50 || slot == 51) return;
        if (!event.isLeftClick() && !event.isRightClick()) return;

        ShopItem item = holder.displayedItems.get(slot);
        if (item == null) return;
        if (items.get(item.id.toLowerCase(Locale.ROOT)) != item) {
            openShop(player, holder.page);
            return;
        }
        if (!item.enabled) { send(player, "item-disabled"); return; }
        if (!setupEconomy()) { send(player, "economy-missing"); return; }

        int requested;
        if (event.isShiftClick() && event.isLeftClick()) requested = Integer.MAX_VALUE;
        else if (event.isRightClick()) requested = Math.min(item.maxPerTransaction, item.material.getMaxStackSize());
        else requested = 1;
        sell(player, item, requested);
        openShop(player, holder.page);
    }


    private void openEditor(Player player) {
        openEditor(player, 0);
    }

    private void openEditor(Player player, int requestedPage) {
        int pageCount = Math.max(1, (items.size() + EDITOR_LIST_SLOTS.length - 1) / EDITOR_LIST_SLOTS.length);
        int page = Math.max(0, Math.min(requestedPage, pageCount - 1));
        Inventory inv = Bukkit.createInventory(new EditorHolder("list", null, page), 54, color("&5&lVendora &8» &dРедактор"));
        fillEditorFrame(inv);
        List<ShopItem> allItems = new ArrayList<>(items.values());
        int start = page * EDITOR_LIST_SLOTS.length;
        for (int i = 0; i < EDITOR_LIST_SLOTS.length && start + i < allItems.size(); i++) {
            ShopItem item = allItems.get(start + i);
            inv.setItem(EDITOR_LIST_SLOTS[i], menuButton(item.material, item.name, List.of("&7ID: &f" + item.id,
                "&7Цена: &a" + money(item.price), "&7Тип: " + (item.limited ? "&6LIMITED" : "&dUNLIMITED"), "&eНажми для настройки")));
        }
        inv.setItem(46, menuButton(Material.ARROW, "&eПредыдущая страница", List.of()));
        inv.setItem(50, menuButton(Material.PAPER, "&dСтраница &f" + (page + 1) + "&7/&f" + pageCount, List.of()));
        inv.setItem(52, menuButton(Material.ARROW, "&eСледующая страница", List.of()));
        inv.setItem(49, menuButton(Material.BARRIER, "&cЗакрыть", List.of()));
        fillConfiguredFiller(inv);
        player.openInventory(inv);
    }

    private void openItemEditor(Player player, ShopItem item) {
        Inventory inv = Bukkit.createInventory(new EditorHolder("item", item.id), 54, color("&5&lРедактор &8» &d" + item.id));
        fillEditorFrame(inv);
        inv.setItem(10, menuButton(item.material, item.name, List.of("&7ID: &f" + item.id)));
        inv.setItem(12, menuButton(Material.GOLD_INGOT, "&eЦена: &a" + money(item.price), List.of("&7Нажми и введи значение в чат.")));
        inv.setItem(13, menuButton(Material.NAME_TAG, "&eНазвание", List.of("&7Нажми и введи название в чат.", "&7Поддерживаются HEX &#b06dd2")));
        inv.setItem(14, menuButton(Material.COMPARATOR, "&eТип: " + (item.limited ? "&6LIMITED" : "&dUNLIMITED"), List.of("&7Нажми для переключения.")));
        inv.setItem(20, menuButton(Material.CHEST, "&eОстаток: &f" + item.stock, List.of("&7Нажми, чтобы изменить.")));
        inv.setItem(21, menuButton(Material.HOPPER, "&eМакс. за операцию: &f" + item.maxPerTransaction, List.of("&7Нажми, чтобы изменить.")));
        inv.setItem(22, menuButton(Material.CLOCK, "&eАвтопополнение: " + (item.autoRestock ? "&aВКЛ" : "&cВЫКЛ"), List.of("&7Нажми для переключения.")));
        inv.setItem(23, menuButton(Material.MAP, "&eСлот меню: &f" + (item.guiSlot < 0 ? "авто" : item.guiSlot), List.of("&7Нажми, затем введи слот 10–43 или -1.")));
        inv.setItem(24, menuButton(Material.LEVER, "&eСтатус: " + (item.enabled ? "&aВКЛ" : "&cВЫКЛ"), List.of("&7Нажми для переключения.")));
        inv.setItem(25, menuButton(Material.BARRIER, "&cСнять с селлера", List.of("&7Удалить товар из каталога скупщика.", "&7Потребуется подтверждение.")));
        inv.setItem(31, menuButton(Material.ARROW, "&eНазад", List.of()));
        inv.setItem(49, menuButton(Material.BARRIER, "&cЗакрыть", List.of()));
        fillConfiguredFiller(inv);
        player.openInventory(inv);
    }

    private void openRemoveConfirmation(Player player, ShopItem item) {
        Inventory inv = Bukkit.createInventory(new EditorHolder("confirm-remove", item.id), 54,
            color("&5&lПодтверждение &8» &cУдаление"));
        fillEditorFrame(inv);
        inv.setItem(13, menuButton(item.material, item.name,
            List.of("&7ID: &f" + item.id, "&cТовар будет удалён из каталога.")));
        inv.setItem(21, menuButton(Material.LIME_CONCRETE, "&aПодтвердить снятие",
            List.of("&7Удалить товар и его настройки из items.yml.")));
        inv.setItem(23, menuButton(Material.RED_CONCRETE, "&cОтмена",
            List.of("&7Вернуться к настройкам товара.")));
        inv.setItem(49, menuButton(Material.BARRIER, "&cЗакрыть", List.of()));
        fillConfiguredFiller(inv);
        player.openInventory(inv);
    }

    private void fillEditorFrame(Inventory inv) {
        for (int i = 0; i < 54; i++) if (i < 9 || i >= 45 || i % 9 == 0 || i % 9 == 8)
            inv.setItem(i, menuButton(i % 2 == 0 ? Material.PURPLE_STAINED_GLASS_PANE : Material.PINK_STAINED_GLASS_PANE, " ", List.of()));
    }

    private void handleEditorClick(InventoryClickEvent event, EditorHolder holder) {
        event.setCancelled(true);
        if (!event.isLeftClick()) return;
        if (!(event.getWhoClicked() instanceof Player player) || event.getClickedInventory() != event.getView().getTopInventory()) return;
        int slot = event.getRawSlot();
        if (slot == 49) { player.closeInventory(); return; }
        if (holder.mode.equals("confirm-remove")) {
            ShopItem target = items.get(holder.itemId.toLowerCase(Locale.ROOT));
            if (target == null) { openEditor(player); return; }
            if (slot == 21) {
                removeShopItem(player, new String[]{"remove", target.id});
                openEditor(player);
            } else if (slot == 23) {
                openItemEditor(player, target);
            }
            return;
        }
        if (holder.mode.equals("list")) {
            if (slot == 46) { openEditor(player, holder.page - 1); return; }
            if (slot == 52) { openEditor(player, holder.page + 1); return; }
            int index = -1;
            for (int i = 0; i < EDITOR_LIST_SLOTS.length; i++) if (EDITOR_LIST_SLOTS[i] == slot) { index = i; break; }
            int absoluteIndex = holder.page * EDITOR_LIST_SLOTS.length + index;
            if (index >= 0 && absoluteIndex < items.size()) {
                openItemEditor(player, new ArrayList<>(items.values()).get(absoluteIndex));
            }
            return;
        }
        ShopItem item = items.get(holder.itemId.toLowerCase(Locale.ROOT));
        if (item == null) { openEditor(player); return; }
        switch (slot) {
            case 12 -> promptEdit(player, item, "price", "Введи цену:");
            case 13 -> promptEdit(player, item, "name", "Введи название (поддерживаются &a и &#b06dd2):");
            case 14 -> {
                boolean previousLimited = item.limited;
                boolean previousAutoRestock = item.autoRestock;
                item.limited = !item.limited;
                if (!item.limited) item.autoRestock = false;
                if (!persistItem(item)) {
                    item.limited = previousLimited;
                    item.autoRestock = previousAutoRestock;
                    send(player, "transaction-error");
                    openItemEditor(player, item);
                    return;
                }
                ensureRestockSchedule(item);
                openItemEditor(player, item);
            }
            case 20 -> promptEdit(player, item, "stock", "Введи остаток (0 или больше):");
            case 21 -> promptEdit(player, item, "max", "Введи максимум за операцию:");
            case 22 -> {
                boolean previousAutoRestock = item.autoRestock;
                item.autoRestock = item.limited && !item.autoRestock;
                if (!persistItem(item)) {
                    item.autoRestock = previousAutoRestock;
                    send(player, "transaction-error");
                    openItemEditor(player, item);
                    return;
                }
                ensureRestockSchedule(item);
                openItemEditor(player, item);
            }
            case 23 -> promptEdit(player, item, "slot", "Введи слот своего сектора или -1 для авторазмещения:");
            case 24 -> {
                boolean previousEnabled = item.enabled;
                item.enabled = !item.enabled;
                if (!persistItem(item)) {
                    item.enabled = previousEnabled;
                    send(player, "transaction-error");
                }
                openItemEditor(player, item);
            }
            case 25 -> openRemoveConfirmation(player, item);
            case 31 -> openEditor(player);
            default -> { }
        }
    }

    private void promptEdit(Player player, ShopItem item, String field, String prompt) {
        pendingEdits.put(player.getUniqueId(), new PendingEdit(item.id, field));
        player.closeInventory();
        player.sendMessage(color("&dVendora &8» &f" + prompt + " &7(отмена: cancel)"));
    }

    @EventHandler public void onEditorChat(org.bukkit.event.player.AsyncPlayerChatEvent event) {
        PendingEdit pending = pendingEdits.remove(event.getPlayer().getUniqueId());
        if (pending == null) return;
        event.setCancelled(true);
        String input = event.getMessage().trim();
        Bukkit.getScheduler().runTask(this, () -> {
            Player player = event.getPlayer();
            ShopItem item = items.get(pending.itemId.toLowerCase(Locale.ROOT));
            if (input.equalsIgnoreCase("cancel")) { if (item != null) openItemEditor(player, item); return; }
            if (item == null) { openEditor(player); return; }
            double previousPrice = item.price;
            String previousName = item.name;
            int previousStock = item.stock;
            int previousMax = item.maxPerTransaction;
            int previousSlot = item.guiSlot;
            try {
                switch (pending.field) {
                    case "price" -> { double n = Double.parseDouble(input.replace(',', '.')); if (!Double.isFinite(n) || n < 0) throw new IllegalArgumentException(); item.price = n; }
                    case "name" -> item.name = color(input);
                    case "stock" -> { int n = Integer.parseInt(input); if (n < 0) throw new IllegalArgumentException(); item.stock = n; }
                    case "max" -> { int n = Integer.parseInt(input); if (n < 1) throw new IllegalArgumentException(); item.maxPerTransaction = n; }
                    case "slot" -> {
                int n = Integer.parseInt(input);
                if (n != -1 && !isValidGuiSlot(n, item.limited)) throw new IllegalArgumentException();
                item.guiSlot = n;
            }
                }
                if (!persistItem(item)) {
                    item.price = previousPrice;
                    item.name = previousName;
                    item.stock = previousStock;
                    item.maxPerTransaction = previousMax;
                    item.guiSlot = previousSlot;
                    send(player, "transaction-error");
                    openItemEditor(player, item);
                    return;
                }
                player.sendMessage(color("&aНастройка сохранена."));
            } catch (IllegalArgumentException ex) {
                player.sendMessage(color("&cНекорректное значение, настройка не изменена."));
            }
            openItemEditor(player, item);
        });
    }

    private boolean persistItem(ShopItem item) {
        File file = new File(getDataFolder(), "items.yml");
        YamlConfiguration yaml = itemsConfig;
        if (yaml == null) return false;
        String p = "items." + item.id;
        Map<String, Object> previous = new LinkedHashMap<>();
        for (String suffix : List.of(".name", ".sell.enabled", ".sell.price", ".type", ".stock",
                ".max-per-transaction", ".restock.enabled", ".gui-slot")) {
            previous.put(p + suffix, yaml.get(p + suffix));
        }
        yaml.set(p + ".name", item.name);
        yaml.set(p + ".sell.enabled", item.enabled);
        yaml.set(p + ".sell.price", item.price);
        yaml.set(p + ".type", item.limited ? "LIMITED" : "UNLIMITED");
        yaml.set(p + ".stock", item.stock);
        yaml.set(p + ".max-per-transaction", item.maxPerTransaction);
        yaml.set(p + ".restock.enabled", item.autoRestock);
        yaml.set(p + ".gui-slot", item.guiSlot);
        try {
            yaml.save(file);
            return true;
        } catch (IOException e) {
            previous.forEach(yaml::set);
            getLogger().severe("Could not save edited item " + item.id + ": " + e.getMessage());
            return false;
        }
    }

    private static final class EditorHolder implements InventoryHolder {
        final String mode, itemId;
        final int page;
        EditorHolder(String mode, String itemId) { this(mode, itemId, 0); }
        EditorHolder(String mode, String itemId, int page) {
            this.mode = mode;
            this.itemId = itemId;
            this.page = page;
        }
        @Override public Inventory getInventory() { return null; }
    }
    private record PendingEdit(String itemId, String field) {}

    private void sell(Player player, ShopItem item, int requested) {
        int available = 0;
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack != null && stack.getType() == item.material) available += stack.getAmount();
        }
        int amount = Math.min(Math.min(requested, available), item.maxPerTransaction);
        if (item.limited) amount = Math.min(amount, item.stock);
        if (amount <= 0) {
            send(player, item.limited && item.stock <= 0 ? "out-of-stock" : "not-enough-items");
            return;
        }

        double total = item.price * amount;
        if (!Double.isFinite(total) || total < 0) { send(player, "transaction-error"); return; }
        if (!removeItems(player, item.material, amount)) { send(player, "transaction-error"); return; }

        int previousStock = item.stock;
        if (item.limited) {
            item.stock -= amount;
            if (!saveItem(item, "stock", item.stock)) {
                item.stock = previousStock;
                restoreItems(player, item.material, amount);
                send(player, "transaction-error");
                return;
            }
        }

        boolean paid;
        try {
            paid = economy.depositPlayer(player, total).transactionSuccess();
        } catch (RuntimeException exception) {
            getLogger().severe("Economy provider threw while paying " + player.getName() + ": " + exception.getMessage());
            paid = false;
        }
        if (!paid) {
            if (item.limited) {
                item.stock = previousStock;
                if (!saveItem(item, "stock", item.stock)) {
                    getLogger().severe("Could not roll back stock for " + item.id + " after a failed payment.");
                }
            }
            restoreItems(player, item.material, amount);
            send(player, "transaction-error");
            return;
        }

        player.sendMessage(msg("sold").replace("{item}", item.name).replace("{amount}", String.valueOf(amount))
            .replace("{price}", money(total)).replace("{currency}", getConfig().getString("settings.currency-symbol", "$")));
    }

    private void restoreItems(Player player, Material material, int amount) {
        Map<Integer, ItemStack> overflow = player.getInventory().addItem(new ItemStack(material, amount));
        for (ItemStack stack : overflow.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), stack);
        }
    }

    private boolean removeItems(Player player, Material material, int amount) {
        int remaining = amount;
        for (int slot = 0; slot <  storageSize(player); slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (stack == null || stack.getType() != material) continue;
            int take = Math.min(remaining, stack.getAmount());
            if (take == stack.getAmount()) player.getInventory().setItem(slot, null);
            else stack.setAmount(stack.getAmount() - take);
            remaining -= take;
            if (remaining == 0) return true;
        }
        return false;
    }

    private int storageSize(Player player) { return player.getInventory().getStorageContents().length; }

    private static final class ShopHolder implements InventoryHolder {
        private final Map<Integer, ShopItem> displayedItems;
        private final int page;
        private ShopHolder(Map<Integer, ShopItem> displayedItems, int page) {
            this.displayedItems = displayedItems;
            this.page = page;
        }
        @Override public Inventory getInventory() { return null; }
    }
    private static final class ShopItem {
        final String id;
        String name;
        final Material material;
        boolean enabled;
        boolean limited;
        int guiSlot;
        int maxPerTransaction;
        double price;
        int stock;
        ShopItem(String id, Material material, String name, boolean enabled, double price,
                 boolean limited, int stock, int maxPerTransaction, boolean autoRestock,
                 long intervalMinutes, int restockAmount, int guiSlot) {
            this.id=id; this.material=material; this.name=name; this.enabled=enabled;
            this.price=price; this.limited=limited; this.stock=stock; this.maxPerTransaction=maxPerTransaction;
            this.autoRestock=autoRestock; this.restockIntervalMillis=intervalMinutes * 60L * 1000L;
            this.restockAmount=restockAmount; this.guiSlot=guiSlot;
        }
        boolean autoRestock;
        final long restockIntervalMillis;
        final int restockAmount;
    }
}

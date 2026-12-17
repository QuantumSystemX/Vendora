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

public final class VendoraPlugin extends JavaPlugin implements Listener, CommandExecutor {
    private Economy economy;
    private final Map<String, ShopItem> items = new LinkedHashMap<>();
    private String prefix;
    private File restockDataFile;
    private YamlConfiguration restockData;

    @Override public void onEnable() {
        saveDefaultConfig();
        saveResource("items.yml", false);
        reloadShop();
        Objects.requireNonNull(getCommand("vendora"), "vendora command missing").setExecutor(this);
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
        ConfigurationSection section = yaml.getConfigurationSection("items");
        if (section == null) return;
        for (String id : section.getKeys(false)) {
            ConfigurationSection s = section.getConfigurationSection(id);
            if (s == null) continue;
            Material material = Material.matchMaterial(s.getString("material", ""));
            if (material == null || !material.isItem()) { getLogger().warning("Invalid material for item: " + id); continue; }
            String type = s.getString("type", "UNLIMITED");
            boolean limited = type.equalsIgnoreCase("LIMITED");
            if (!limited && !type.equalsIgnoreCase("UNLIMITED")) {
                getLogger().warning("Unknown type for " + id + "; expected LIMITED or UNLIMITED."); continue;
            }
            double price = s.getDouble("sell.price", -1);
            if (!Double.isFinite(price) || price < 0) { getLogger().warning("Invalid sell.price for " + id); continue; }
            items.put(id.toLowerCase(Locale.ROOT), new ShopItem(id, material,
                color(s.getString("name", id)), s.getString("category", "other"),
                s.getBoolean("sell.enabled", true), price, limited,
                Math.max(0, s.getInt("stock", 0)),
                Math.max(1, s.getInt("max-per-transaction", 64)),
                limited && s.getBoolean("restock.enabled", false),
                Math.max(1L, s.getLong("restock.interval-hours", 24L)),
                Math.max(1, s.getInt("restock.amount", s.getInt("stock", 0)))));
        }
        initializeRestockSchedules();
    }

    private void initializeRestockSchedules() {
        long now = System.currentTimeMillis();
        boolean changed = false;
        for (ShopItem item : items.values()) {
            if (!item.limited || !item.autoRestock) continue;
            String key = "next." + item.id;
            long next = restockData.getLong(key, 0L);
            if (next <= 0L) {
                restockData.set(key, now + item.restockIntervalMillis);
                changed = true;
            } else if (now >= next) {
                item.stock = item.restockAmount;
                saveItem(item, "stock", item.stock);
                restockData.set(key, now + item.restockIntervalMillis);
                changed = true;
                getLogger().info("Automatically restocked " + item.id + " to " + item.stock + ".");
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
            long next = restockData.getLong(key, now + item.restockIntervalMillis);
            if (now < next) continue;
            item.stock = item.restockAmount;
            saveItem(item, "stock", item.stock);
            restockData.set(key, now + item.restockIntervalMillis);
            changed = true;
            getLogger().info("Automatically restocked " + item.id + " to " + item.stock + ".");
        }
        if (changed) saveRestockData();
    }

    private void saveRestockData() {
        if (restockData == null || restockDataFile == null) return;
        try { restockData.save(restockDataFile); }
        catch (IOException e) { getLogger().severe("Could not save restock-data.yml: " + e.getMessage()); }
    }

    private String color(String s) { return ChatColor.translateAlternateColorCodes('&', s == null ? "" : s); }
    private String msg(String key) { return prefix + color(getConfig().getString("messages." + key, "&cMissing message: " + key)); }
    private void send(Player p, String key) { p.sendMessage(msg(key)); }
    private String money(double n) { return String.format(Locale.US, "%.2f", n); }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("open")) {
            if (!(sender instanceof Player p)) { sender.sendMessage(msg("player-only")); return true; }
            if (!p.hasPermission("vendora.use")) { send(p, "no-permission"); return true; }
            openShop(p); return true;
        }
        if (!sender.hasPermission("vendora.admin")) { sender.sendMessage(msg("no-permission")); return true; }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "reload" -> { reloadShop(); setupEconomy(); sender.sendMessage(msg("reloaded")); }
            case "info" -> sender.sendMessage(prefix + color("&7Товаров: &f" + items.size() + " &7| Экономика: &f" + (economy == null ? "не подключена" : "подключена")));
            case "restock" -> {
                if (args.length < 3) { sender.sendMessage(color("&c/vendora restock <id> <количество>")); return true; }
                ShopItem item = items.get(args[1].toLowerCase(Locale.ROOT)); Integer n = positiveInt(args[2]);
                if (item == null) { sender.sendMessage(msg("invalid-item")); return true; }
                if (!item.limited) { sender.sendMessage(msg("unlimited-item")); return true; }
                if (n == null) { sender.sendMessage(msg("invalid-number")); return true; }
                item.stock = n; saveItem(item, "stock", n);
                sender.sendMessage(msg("restocked").replace("{item}", item.id).replace("{stock}", String.valueOf(n)));
            }
            case "setprice" -> {
                if (args.length < 3) { sender.sendMessage(color("&c/vendora setprice <id> <цена>")); return true; }
                ShopItem item = items.get(args[1].toLowerCase(Locale.ROOT));
                if (item == null) { sender.sendMessage(msg("invalid-item")); return true; }
                try {
                    double price = Double.parseDouble(args[2]);
                    if (!Double.isFinite(price) || price < 0) throw new NumberFormatException();
                    item.price = price; saveItem(item, "sell.price", price);
                    sender.sendMessage(msg("price-updated").replace("{item}", item.id).replace("{price}", money(price)));
                } catch (NumberFormatException e) { sender.sendMessage(msg("invalid-number")); }
            }
            default -> sender.sendMessage(color("&e/vendora open &7| &e/vendora reload &7| &e/vendora info &7| &e/vendora restock <id> <кол-во> &7| &e/vendora setprice <id> <цена>"));
        }
        return true;
    }

    private Integer positiveInt(String value) {
        try { int n = Integer.parseInt(value); return n > 0 ? n : null; } catch (NumberFormatException e) { return null; }
    }

    private void saveItem(ShopItem item, String path, Object value) {
        File file = new File(getDataFolder(), "items.yml");
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        yaml.set("items." + item.id + "." + path, value);
        try { yaml.save(file); } catch (IOException e) { getLogger().severe("Could not save items.yml: " + e.getMessage()); }
    }

    private void openShop(Player player) {
        int rows = Math.max(1, Math.min(6, getConfig().getInt("settings.rows", 6)));
        Inventory inv = Bukkit.createInventory(new ShopHolder(), rows * 9, color(getConfig().getString("settings.title", "&8Скупщик")));
        if (getConfig().getBoolean("settings.filler.enabled", true)) {
            Material mat = Material.matchMaterial(getConfig().getString("settings.filler.material", "BLACK_STAINED_GLASS_PANE"));
            if (mat == null || !mat.isItem()) mat = Material.BLACK_STAINED_GLASS_PANE;
            ItemStack pane = new ItemStack(mat); ItemMeta meta = pane.getItemMeta();
            if (meta != null) { meta.setDisplayName(color(getConfig().getString("settings.filler.name", " "))); pane.setItemMeta(meta); }
            for (int i = 0; i < inv.getSize(); i++) inv.setItem(i, pane);
        }
        int slot = 0;
        for (ShopItem item : items.values()) {
            if (slot >= inv.getSize()) break;
            inv.setItem(slot++, icon(item));
        }
        player.openInventory(inv);
    }

    private ItemStack icon(ShopItem item) {
        ItemStack stack = new ItemStack(item.material); ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(item.name);
            List<String> lore = new ArrayList<>();
            lore.add(color("&7Категория: &f" + item.category));
            lore.add(color("&7Тип: " + (item.limited ? "&eLIMITED" : "&aUNLIMITED")));
            lore.add(color("&7Цена скупки за 1 шт.: &a" + money(item.price) + getConfig().getString("settings.currency-symbol", "$")));
            lore.add(color(item.limited ? "&7Остаток лимита: &f" + item.stock : "&7Приём: &aбез ограничения"));
            lore.add(color("&8ЛКМ — сдать 1 | ПКМ — сдать максимум"));
            meta.setLore(lore); stack.setItemMeta(meta);
        }
        return stack;
    }

    @EventHandler public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof ShopHolder)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || event.getClickedInventory() != event.getView().getTopInventory()) return;
        int slot = event.getRawSlot();
        List<ShopItem> list = new ArrayList<>(items.values());
        if (slot < 0 || slot >= list.size()) return;
        ShopItem item = list.get(slot);
        if (!item.enabled) { send(player, "item-disabled"); return; }
        if (economy == null) { send(player, "economy-missing"); return; }
        int requested = event.isRightClick() ? item.maxPerTransaction : 1;
        sell(player, item, requested);
        player.updateInventory();
    }

    private void sell(Player player, ShopItem item, int requested) {
        int available = 0;
        for (ItemStack stack : player.getInventory().getStorageContents())
            if (stack != null && stack.getType() == item.material) available += stack.getAmount();
        int amount = Math.min(requested, available);
        if (item.limited) amount = Math.min(amount, item.stock);
        if (amount <= 0) { send(player, item.limited && item.stock <= 0 ? "out-of-stock" : "not-enough-items"); return; }

        double total = item.price * amount;
        if (!Double.isFinite(total) || total < 0) { send(player, "transaction-error"); return; }
        if (!removeItems(player, item.material, amount)) { send(player, "transaction-error"); return; }
        if (!economy.depositPlayer(player, total).transactionSuccess()) {
            Map<Integer, ItemStack> overflow = player.getInventory().addItem(new ItemStack(item.material, amount));
            if (!overflow.isEmpty()) for (ItemStack stack : overflow.values()) player.getWorld().dropItemNaturally(player.getLocation(), stack);
            send(player, "transaction-error"); return;
        }
        if (item.limited) { item.stock -= amount; saveItem(item, "stock", item.stock); }
        player.sendMessage(msg("sold").replace("{item}", item.name).replace("{amount}", String.valueOf(amount))
            .replace("{price}", money(total)).replace("{currency}", getConfig().getString("settings.currency-symbol", "$")));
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
        @Override public Inventory getInventory() { return null; }
    }
    private static final class ShopItem {
        final String id, name, category;
        final Material material;
        final boolean enabled, limited;
        final int maxPerTransaction;
        double price;
        int stock;
        ShopItem(String id, Material material, String name, String category, boolean enabled, double price,
                 boolean limited, int stock, int maxPerTransaction, boolean autoRestock,
                 long intervalHours, int restockAmount) {
            this.id=id; this.material=material; this.name=name; this.category=category; this.enabled=enabled;
            this.price=price; this.limited=limited; this.stock=stock; this.maxPerTransaction=maxPerTransaction;
            this.autoRestock=autoRestock; this.restockIntervalMillis=intervalHours * 60L * 60L * 1000L;
            this.restockAmount=restockAmount;
        }
        final boolean autoRestock;
        final long restockIntervalMillis;
        final int restockAmount;
    }
}

package ru.quantum.vendora;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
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

    @Override public void onEnable() {
        saveDefaultConfig();
        saveResource("items.yml", false);
        reloadShop();
        Objects.requireNonNull(getCommand("vendora")).setExecutor(this);
        Bukkit.getPluginManager().registerEvents(this, this);
        setupEconomy();
        getLogger().info("Vendora enabled; loaded " + items.size() + " items.");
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
        var yaml = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(new File(getDataFolder(), "items.yml"));
        ConfigurationSection section = yaml.getConfigurationSection("items");
        if (section == null) return;
        for (String id : section.getKeys(false)) {
            ConfigurationSection s = section.getConfigurationSection(id);
            if (s == null) continue;
            Material material = Material.matchMaterial(s.getString("material", ""));
            if (material == null || !material.isItem()) { getLogger().warning("Invalid material: " + id); continue; }
            boolean limited = s.getString("type", "UNLIMITED").equalsIgnoreCase("LIMITED");
            items.put(id.toLowerCase(Locale.ROOT), new ShopItem(id, material, color(s.getString("name", id)),
                s.getString("category", "other"), limited, s.getBoolean("buy.enabled", true), s.getDouble("buy.price"),
                s.getBoolean("sell.enabled", false), s.getDouble("sell.price"), s.getInt("stock", -1),
                Math.max(1, s.getInt("max-per-transaction", 64))));
        }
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
                if (n == null) { sender.sendMessage(msg("invalid-number")); return true; }
                item.stock = n; saveItem(item, "stock", n);
                sender.sendMessage(msg("restocked").replace("{item}", item.id).replace("{stock}", String.valueOf(n)));
            }
            case "setprice" -> {
                if (args.length < 4) { sender.sendMessage(color("&c/vendora setprice <id> <buy|sell> <цена>")); return true; }
                ShopItem item = items.get(args[1].toLowerCase(Locale.ROOT));
                if (item == null) { sender.sendMessage(msg("invalid-item")); return true; }
                try {
                    double price = Double.parseDouble(args[3]);
                    if (!Double.isFinite(price) || price < 0) throw new NumberFormatException();
                    if (args[2].equalsIgnoreCase("buy")) { item.buyPrice = price; saveItem(item, "buy.price", price); }
                    else if (args[2].equalsIgnoreCase("sell")) { item.sellPrice = price; saveItem(item, "sell.price", price); }
                    else { sender.sendMessage(color("&cУкажи buy или sell.")); return true; }
                    sender.sendMessage(msg("price-updated").replace("{item}", item.id).replace("{price}", money(price)));
                } catch (NumberFormatException e) { sender.sendMessage(msg("invalid-number")); }
            }
            default -> sender.sendMessage(color("&e/vendora open &7| &e/vendora reload &7| &e/vendora info &7| &e/vendora restock <id> <кол-во> &7| &e/vendora setprice <id> <buy|sell> <цена>"));
        }
        return true;
    }

    private Integer positiveInt(String value) {
        try { int n = Integer.parseInt(value); return n > 0 ? n : null; } catch (NumberFormatException e) { return null; }
    }
    private void saveItem(ShopItem item, String path, Object value) {
        var yaml = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(new File(getDataFolder(), "items.yml"));
        yaml.set("items." + item.id + "." + path, value);
        try { yaml.save(new File(getDataFolder(), "items.yml")); } catch (IOException e) { getLogger().severe("Save failed: " + e.getMessage()); }
    }

    private void openShop(Player player) {
        int rows = Math.max(1, Math.min(6, getConfig().getInt("settings.rows", 6)));
        Inventory inv = Bukkit.createInventory(new ShopHolder(), rows * 9, color(getConfig().getString("settings.title", "&8Магазин")));
        if (getConfig().getBoolean("settings.filler.enabled", true)) {
            Material mat = Material.matchMaterial(getConfig().getString("settings.filler.material", "BLACK_STAINED_GLASS_PANE"));
            if (mat == null || !mat.isItem()) mat = Material.BLACK_STAINED_GLASS_PANE;
            ItemStack pane = new ItemStack(mat); ItemMeta meta = pane.getItemMeta();
            if (meta != null) { meta.setDisplayName(color(getConfig().getString("settings.filler.name", " "))); pane.setItemMeta(meta); }
            for (int i=0; i<inv.getSize(); i++) inv.setItem(i, pane);
        }
        int slot=0;
        for (ShopItem item : items.values()) { if (slot >= inv.getSize()) break; inv.setItem(slot++, icon(item)); }
        player.openInventory(inv);
    }

    private ItemStack icon(ShopItem item) {
        ItemStack stack = new ItemStack(item.material); ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(item.name);
            List<String> lore = new ArrayList<>();
            lore.add(color("&7Категория: &f" + item.category));
            lore.add(color("&7Тип: " + (item.limited ? "&eLIMITED" : "&aUNLIMITED")));
            if (item.buyEnabled) lore.add(color("&aКупить: &f" + money(item.buyPrice) + getConfig().getString("settings.currency-symbol", "$")));
            if (item.sellEnabled) lore.add(color("&cПродать: &f" + money(item.sellPrice) + getConfig().getString("settings.currency-symbol", "$")));
            lore.add(color(item.limited ? "&7Остаток: &f" + Math.max(0, item.stock) : "&7Остаток: &a∞"));
            lore.add(color("&8ЛКМ — купить | ПКМ — продать"));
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
        if (economy == null) { send(player, "economy-missing"); return; }
        int amount = Math.min(item.maxPerTransaction, item.material.getMaxStackSize());
        if (event.isLeftClick()) buy(player, item, amount);
        else if (event.isRightClick()) sell(player, item, amount);
        player.updateInventory();
    }

    private void buy(Player p, ShopItem item, int amount) {
        if (!item.buyEnabled) return;
        if (item.limited && item.stock < amount) { send(p, "out-of-stock"); return; }
        double total = item.buyPrice * amount;
        if (!economy.has(p, total)) { send(p, "not-enough-money"); return; }
        if (p.getInventory().firstEmpty() == -1) { p.sendMessage(prefix + color("&cОсвободи место в инвентаре.")); return; }
        if (!economy.withdrawPlayer(p, total).transactionSuccess()) { send(p, "not-enough-money"); return; }
        Map<Integer, ItemStack> overflow = p.getInventory().addItem(new ItemStack(item.material, amount));
        if (!overflow.isEmpty()) { economy.depositPlayer(p, total); return; }
        if (item.limited) { item.stock -= amount; saveItem(item, "stock", item.stock); }
        p.sendMessage(msg("bought").replace("{item}", item.name).replace("{amount}", ""+amount).replace("{price}", money(total)).replace("{currency}", getConfig().getString("settings.currency-symbol", "$")));
    }

    private void sell(Player p, ShopItem item, int amount) {
        if (!item.sellEnabled) return;
        int have=0;
        for (ItemStack stack : p.getInventory().getStorageContents()) if (stack != null && stack.getType()==item.material) have += stack.getAmount();
        if (have < amount) { send(p, "not-enough-items"); return; }
        double total=item.sellPrice*amount;
        if (!economy.depositPlayer(p,total).transactionSuccess()) { send(p,"not-enough-money"); return; }
        int left=amount;
        for (int i=0; i< p.getInventory().getStorageContents().length && left>0; i++) {
            ItemStack stack=p.getInventory().getItem(i);
            if (stack==null || stack.getType()!=item.material) continue;
            int take=Math.min(left,stack.getAmount()); stack.setAmount(stack.getAmount()-take);
            if (stack.getAmount()<=0) p.getInventory().setItem(i,null);
            left-=take;
        }
        p.sendMessage(msg("sold").replace("{item}",item.name).replace("{amount}",""+amount).replace("{price}",money(total)).replace("{currency}",getConfig().getString("settings.currency-symbol","$")));
    }

    private static final class ShopHolder implements InventoryHolder { public Inventory getInventory() { return null; } }
    private static final class ShopItem {
        final String id,name,category; final Material material; final boolean limited,buyEnabled,sellEnabled; final int maxPerTransaction;
        double buyPrice,sellPrice; int stock;
        ShopItem(String id,Material material,String name,String category,boolean limited,boolean buyEnabled,double buyPrice,boolean sellEnabled,double sellPrice,int stock,int max) {
            this.id=id;this.material=material;this.name=name;this.category=category;this.limited=limited;this.buyEnabled=buyEnabled;this.buyPrice=buyPrice;this.sellEnabled=sellEnabled;this.sellPrice=sellPrice;this.stock=stock;this.maxPerTransaction=max;
        }
    }
}

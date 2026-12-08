package net.aurelia.death;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.projectiles.ProjectileSource;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * AureliaDeath: vanilla olum mesajlarinin yerine ozel, rastgele secilen mesajlar gosterir.
 * Folia uyumludur: sadece olen oyuncunun kendi thread'inde calisir, baskalarinin konumuna dokunmaz.
 */
public class AureliaDeath extends JavaPlugin implements Listener, TabExecutor {

    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.builder().character('&').hexColors().build();

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    static final List<String> CATEGORIES = List.of(
            "pvp", "pvp-projectile", "mob", "mob-projectile", "creeper", "fall", "fire", "lava",
            "drowning", "starvation", "suffocation", "void", "lightning", "explosion", "cactus",
            "freeze", "magic", "falling-block", "suicide", "kill", "kinetic", "cramming",
            "thorns", "world-border", "other");

    /** Bir olumun cozumlenmis hali. */
    private record DeathInfo(String key, String killer, String weapon, String mob) { }

    private final Set<UUID> hidden = ConcurrentHashSet.create();
    private final Object saveLock = new Object();

    private YamlConfiguration messages = new YamlConfiguration();
    private File dataFile;

    private boolean enabled = true;
    private boolean console = true;
    private boolean showCoordinates = true;
    private final Set<String> disabledWorlds = new HashSet<>();

    // ------------------------------------------------------------------ yasam dongusu

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getDataFolder().mkdirs();
        dataFile = new File(getDataFolder(), "data.yml");

        loadSettings();
        loadData();

        PluginCommand cmd = getCommand("deathmsg");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("AureliaDeath etkinlestirildi.");
    }

    @Override
    public void onDisable() {
        saveData();
    }

    // ------------------------------------------------------------------ ayarlar ve mesajlar

    private void loadSettings() {
        reloadConfig();
        loadMessages();
        enabled = getConfig().getBoolean("settings.enabled", true);
        console = getConfig().getBoolean("settings.console", true);
        showCoordinates = getConfig().getBoolean("settings.show-coordinates", true);
        disabledWorlds.clear();
        disabledWorlds.addAll(getConfig().getStringList("settings.disabled-worlds"));
    }

    private void loadMessages() {
        File file = new File(getDataFolder(), "messages.yml");
        if (!file.exists()) {
            saveResource("messages.yml", false);
        }
        messages = YamlConfiguration.loadConfiguration(file);
        try (InputStream in = getResource("messages.yml")) {
            if (in != null) {
                messages.setDefaults(YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8)));
            }
        } catch (IOException ex) {
            getLogger().warning("Varsayilan mesajlar okunamadi: " + ex.getMessage());
        }
    }

    private String msg(String path) {
        String s = messages.getString(path);
        return s == null ? "" : s;
    }

    private Component comp(String text) {
        return LEGACY.deserialize(text).decoration(TextDecoration.ITALIC, false);
    }

    private String fill(String s, String... kv) {
        for (int i = 0; i + 1 < kv.length; i += 2) {
            s = s.replace("%" + kv[i] + "%", kv[i + 1]);
        }
        return s;
    }

    private void reply(CommandSender to, String key, String... kv) {
        to.sendMessage(comp(fill(msg("prefix") + " " + msg("messages." + key), kv)));
    }

    // ------------------------------------------------------------------ kalici veri

    private void loadData() {
        if (dataFile == null || !dataFile.exists()) {
            return;
        }
        YamlConfiguration y = YamlConfiguration.loadConfiguration(dataFile);
        for (String s : y.getStringList("hidden")) {
            try {
                hidden.add(UUID.fromString(s));
            } catch (IllegalArgumentException ex) {
                getLogger().warning("Gecersiz UUID atlandi: " + s);
            }
        }
    }

    private void saveData() {
        synchronized (saveLock) {
            YamlConfiguration y = new YamlConfiguration();
            List<String> list = new ArrayList<>();
            for (UUID id : hidden) {
                list.add(id.toString());
            }
            y.set("hidden", list);
            try {
                y.save(dataFile);
            } catch (IOException ex) {
                getLogger().warning("data.yml kaydedilemedi: " + ex.getMessage());
            }
        }
    }

    // ------------------------------------------------------------------ isim cevirileri

    private String pretty(String key) {
        StringBuilder sb = new StringBuilder();
        for (String part : key.split("_")) {
            if (part.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.toString();
    }

    private String mobName(LivingEntity mob) {
        try {
            Component custom = mob.customName();
            if (custom != null) {
                return PLAIN.serialize(custom);
            }
        } catch (Throwable ignored) {
            // baska bolgedeki varlik olabilir, cevirili isme dus
        }
        String key = mob.getType().getKey().getKey();
        String translated = messages.getString("mobs." + key);
        return translated != null ? translated : pretty(key);
    }

    private String weaponOf(Player killer) {
        try {
            ItemStack item = killer.getInventory().getItemInMainHand();
            if (item.getType().isAir()) {
                return msg("labels.fist");
            }
            ItemMeta meta = item.getItemMeta();
            if (meta != null && meta.hasDisplayName()) {
                Component name = meta.displayName();
                if (name != null) {
                    return PLAIN.serialize(name);
                }
            }
            String key = item.getType().getKey().getKey();
            String translated = messages.getString("items." + key);
            return translated != null ? translated : pretty(key);
        } catch (Throwable ex) {
            // Folia'da baska bolgedeki oyuncunun envanterine erisilemeyebilir
            return msg("labels.unknown-weapon");
        }
    }

    // ------------------------------------------------------------------ olum cozumleme

    private String categoryFromCause(String cause) {
        return switch (cause) {
            case "FALL" -> "fall";
            case "FIRE", "FIRE_TICK", "HOT_FLOOR" -> "fire";
            case "LAVA" -> "lava";
            case "DROWNING" -> "drowning";
            case "STARVATION" -> "starvation";
            case "SUFFOCATION" -> "suffocation";
            case "VOID" -> "void";
            case "LIGHTNING" -> "lightning";
            case "BLOCK_EXPLOSION", "ENTITY_EXPLOSION" -> "explosion";
            case "CONTACT" -> "cactus";
            case "FREEZE" -> "freeze";
            case "POISON", "MAGIC", "WITHER", "DRAGON_BREATH" -> "magic";
            case "FALLING_BLOCK" -> "falling-block";
            case "SUICIDE" -> "suicide";
            case "KILL" -> "kill";
            case "FLY_INTO_WALL" -> "kinetic";
            case "CRAMMING" -> "cramming";
            case "THORNS" -> "thorns";
            case "WORLD_BORDER" -> "world-border";
            default -> "other";
        };
    }

    private DeathInfo analyze(Player victim) {
        EntityDamageEvent last = victim.getLastDamageCause();
        if (last == null) {
            return new DeathInfo("other", "", "", "");
        }

        Entity source = null;
        boolean projectile = false;
        if (last instanceof EntityDamageByEntityEvent byEntity) {
            Entity damager = byEntity.getDamager();
            source = damager;
            if (damager instanceof Projectile pr) {
                projectile = true;
                ProjectileSource shooter = pr.getShooter();
                source = (shooter instanceof Entity shooterEntity) ? shooterEntity : null;
            }
        }

        if (source instanceof Player killer && !killer.getUniqueId().equals(victim.getUniqueId())) {
            return new DeathInfo(projectile ? "pvp-projectile" : "pvp", killer.getName(), weaponOf(killer), "");
        }
        if (source instanceof LivingEntity mob && !(source instanceof Player)) {
            String name = mobName(mob);
            if (source instanceof Creeper) {
                return new DeathInfo("creeper", "", "", name);
            }
            return new DeathInfo(projectile ? "mob-projectile" : "mob", "", "", name);
        }
        return new DeathInfo(categoryFromCause(last.getCause().name()), "", "", "");
    }

    private String buildMessage(String key, String player, String killer, String weapon, String mob) {
        List<String> list = messages.getStringList("death." + key);
        if (list.isEmpty()) {
            list = messages.getStringList("death.other");
        }
        if (list.isEmpty()) {
            return null;
        }
        String template = list.get(ThreadLocalRandom.current().nextInt(list.size()));
        String text = fill(template, "player", player, "killer", killer, "weapon", weapon, "mob", mob);
        return msg("prefix") + " " + text;
    }

    // ------------------------------------------------------------------ olay

    @EventHandler(priority = EventPriority.HIGH)
    public void onDeath(PlayerDeathEvent e) {
        if (!enabled) {
            return;
        }
        Player victim = e.getEntity();
        if (disabledWorlds.contains(victim.getWorld().getName())) {
            return;
        }

        DeathInfo info = analyze(victim);
        String text = buildMessage(info.key(), victim.getName(), info.killer(), info.weapon(), info.mob());
        if (text == null) {
            return;
        }

        e.deathMessage(null);
        broadcast(comp(text));

        if (showCoordinates) {
            var loc = victim.getLocation();
            victim.sendMessage(comp(fill(msg("prefix") + " " + msg("messages.coordinates"),
                    "world", loc.getWorld().getName(),
                    "x", String.valueOf(loc.getBlockX()),
                    "y", String.valueOf(loc.getBlockY()),
                    "z", String.valueOf(loc.getBlockZ()))));
        }
    }

    private void broadcast(Component message) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!hidden.contains(p.getUniqueId())) {
                p.sendMessage(message);
            }
        }
        if (console) {
            Bukkit.getConsoleSender().sendMessage(message);
        }
    }

    // ------------------------------------------------------------------ komutlar

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sendHelp(sender);
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "toggle" -> {
                if (!(sender instanceof Player p)) {
                    reply(sender, "player-only");
                    return true;
                }
                if (hidden.remove(p.getUniqueId())) {
                    reply(sender, "toggled-on");
                } else {
                    hidden.add(p.getUniqueId());
                    reply(sender, "toggled-off");
                }
                saveData();
            }
            case "reload" -> {
                if (!sender.hasPermission("aureliadeath.admin")) {
                    reply(sender, "no-permission");
                } else {
                    loadSettings();
                    reply(sender, "reloaded");
                }
            }
            case "test" -> {
                if (!sender.hasPermission("aureliadeath.admin")) {
                    reply(sender, "no-permission");
                    return true;
                }
                if (args.length < 2 || !CATEGORIES.contains(args[1].toLowerCase(Locale.ROOT))) {
                    reply(sender, "unknown-category", "list", String.join(", ", CATEGORIES));
                    return true;
                }
                String weapon = messages.getString("items.diamond_sword", "Diamond Sword");
                String mob = messages.getString("mobs.zombie", "Zombie");
                String text = buildMessage(args[1].toLowerCase(Locale.ROOT), sender.getName(), "Steve", weapon, mob);
                if (text != null) {
                    sender.sendMessage(comp(text));
                }
            }
            default -> sendHelp(sender);
        }
        return true;
    }

    private void sendHelp(CommandSender sender) {
        String[] lines = msg("messages.help").split("\n");
        for (int i = 0; i < lines.length; i++) {
            String prefix = i == 0 ? msg("prefix") + " " : "";
            sender.sendMessage(comp(prefix + lines[i]));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        boolean admin = sender.hasPermission("aureliadeath.admin");
        if (args.length == 1) {
            String typed = args[0].toLowerCase(Locale.ROOT);
            List<String> options = new ArrayList<>(List.of("toggle"));
            if (admin) {
                options.add("reload");
                options.add("test");
            }
            for (String o : options) {
                if (o.startsWith(typed)) {
                    out.add(o);
                }
            }
        } else if (args.length == 2 && admin && args[0].equalsIgnoreCase("test")) {
            String typed = args[1].toLowerCase(Locale.ROOT);
            for (String c : CATEGORIES) {
                if (c.startsWith(typed)) {
                    out.add(c);
                }
            }
        }
        return out;
    }

    /** Java'da hazir "concurrent set" yazimini kisaltmak icin. */
    private static final class ConcurrentHashSet {
        static <T> Set<T> create() {
            return java.util.concurrent.ConcurrentHashMap.newKeySet();
        }
    }
}

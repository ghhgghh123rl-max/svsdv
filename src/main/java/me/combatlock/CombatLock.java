package me.combatlock;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;
import java.util.*;

public class CombatLock extends JavaPlugin implements Listener {
    // A zone covers every height, so nobody can jump or pearl over it.
    record Zone(String world, int x1, int z1, int x2, int z2) {
        boolean has(String w, double x, double z) {
            return world.equals(w) && x >= x1 && x < x2 + 1 && z >= z1 && z < z2 + 1;
        }
        boolean edge(String w, int x, int z) {
            return has(w, x, z) && (x == x1 || x == x2 || z == z1 || z == z2);
        }
    }

    private final List<Zone> zones = new ArrayList<>();
    private final Map<UUID, Long> tagged = new HashMap<>();
    private final Map<UUID, Set<Location>> walls = new HashMap<>();
    private final Map<UUID, Location[]> picks = new HashMap<>();
    private final Map<UUID, Location> safe = new HashMap<>();
    private NamespacedKey wandKey;

    @Override public void onEnable() {
        saveDefaultConfig();
        wandKey = new NamespacedKey(this, "wand");
        for (String s : getConfig().getStringList("zones")) {
            String[] a = s.split(";");
            zones.add(new Zone(a[0], Integer.parseInt(a[1]), Integer.parseInt(a[2]), Integer.parseInt(a[3]), Integer.parseInt(a[4])));
        }
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::update, 5L, 5L);
    }

    @Override public void onDisable() {
        getServer().getOnlinePlayers().forEach(this::clearWall);
    }

    private static void msg(Player p, String text, NamedTextColor color) {
        p.sendMessage(Component.text(text, color));
    }

    private boolean inCombat(Player p) {
        return tagged.getOrDefault(p.getUniqueId(), 0L) > System.currentTimeMillis();
    }

    private void tag(Player p) {
        if (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) return;
        if (!inCombat(p)) {
            msg(p, "You are in combat! Commands are disabled.", NamedTextColor.RED);
            p.closeInventory();
        }
        tagged.put(p.getUniqueId(), System.currentTimeMillis() + getConfig().getInt("combat-seconds") * 1000L);
    }

    private void release(Player p) {
        tagged.remove(p.getUniqueId());
        safe.remove(p.getUniqueId());
        clearWall(p);
    }

    private void update() {
        for (Player p : getServer().getOnlinePlayers()) {
            if (!tagged.containsKey(p.getUniqueId())) continue;
            if (!inCombat(p)) {
                release(p);
                p.sendActionBar(Component.text("You are out of combat.", NamedTextColor.GREEN));
                continue;
            }
            long left = (tagged.get(p.getUniqueId()) - System.currentTimeMillis()) / 1000 + 1;
            p.sendActionBar(Component.text("⚔ Combat: " + left + "s", NamedTextColor.RED));
            // boats, horses and minecarts don't fire move events for the rider
            if (p.isInsideVehicle()) {
                Location last = safe.get(p.getUniqueId());
                if (last != null && enters(last, p.getLocation())) {
                    p.leaveVehicle();
                    p.teleport(last);
                    continue;
                }
            }
            safe.put(p.getUniqueId(), p.getLocation());
            drawWall(p);
        }
    }

    // ---------- the wall ----------
    private boolean enters(Location from, Location to) {
        if (from.getWorld() != to.getWorld()) return false;
        String w = to.getWorld().getName();
        Vector step = to.toVector().subtract(from.toVector());
        int n = (int) Math.min(1000, Math.ceil(step.length() * 4) + 1);
        for (Zone z : zones) {
            if (z.has(w, from.getX(), from.getZ())) continue; // already inside: let them move
            for (int i = 1; i <= n; i++) {
                double f = (double) i / n;
                if (z.has(w, from.getX() + step.getX() * f, from.getZ() + step.getZ() * f)) return true;
            }
        }
        return false;
    }

    private void drawWall(Player p) {
        Set<Location> wanted = new HashSet<>();
        Location at = p.getLocation();
        String w = p.getWorld().getName();
        for (int x = at.getBlockX() - 6; x <= at.getBlockX() + 6; x++) {
            for (int z = at.getBlockZ() - 6; z <= at.getBlockZ() + 6; z++) {
                int fx = x, fz = z;
                if (zones.stream().noneMatch(zone -> zone.edge(w, fx, fz) && !zone.has(w, at.getX(), at.getZ()))) continue;
                for (int y = at.getBlockY() - 2; y <= at.getBlockY() + 4; y++) {
                    Block b = p.getWorld().getBlockAt(x, y, z);
                    if (b.isPassable()) wanted.add(b.getLocation());
                }
            }
        }
        Set<Location> old = walls.getOrDefault(p.getUniqueId(), Set.of());
        for (Location l : old) if (!wanted.contains(l) && l.getWorld() == p.getWorld()) p.sendBlockChange(l, l.getBlock().getBlockData());
        BlockData glass = Material.RED_STAINED_GLASS.createBlockData();
        for (Location l : wanted) p.sendBlockChange(l, glass);
        walls.put(p.getUniqueId(), wanted);
    }

    private void clearWall(Player p) {
        Set<Location> old = walls.remove(p.getUniqueId());
        if (old != null) for (Location l : old) if (l.getWorld() == p.getWorld()) p.sendBlockChange(l, l.getBlock().getBlockData());
    }

    @EventHandler(ignoreCancelled = true) public void onMove(PlayerMoveEvent e) {
        if (inCombat(e.getPlayer()) && enters(e.getFrom(), e.getTo())) e.setTo(e.getFrom());
    }

    @EventHandler(ignoreCancelled = true) public void onTeleport(PlayerTeleportEvent e) {
        if (inCombat(e.getPlayer()) && enters(e.getFrom(), e.getTo())) e.setCancelled(true);
    }

    // ---------- combat ----------
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) return;
        Entity source = e.getDamager();
        if (source instanceof Projectile shot && shot.getShooter() instanceof Player shooter) source = shooter;
        if (source instanceof Player attacker && attacker != victim) {
            tag(victim);
            tag(attacker);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST) public void onCommandTyped(PlayerCommandPreprocessEvent e) {
        if (!inCombat(e.getPlayer())) return;
        e.setCancelled(true);
        msg(e.getPlayer(), "You can't use commands in combat!", NamedTextColor.RED);
    }

    // NPCs run commands for players, so block them too
    @EventHandler(priority = EventPriority.LOWEST) public void onNpc(PlayerInteractEntityEvent e) {
        if (inCombat(e.getPlayer()) && e.getRightClicked().getType().name().equals("MANNEQUIN")) e.setCancelled(true);
    }

    @EventHandler public void onDeath(PlayerDeathEvent e) { release(e.getEntity()); }

    @EventHandler public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        if (inCombat(p) && e.getReason() != PlayerQuitEvent.QuitReason.KICKED) {
            for (ItemStack item : p.getInventory().getContents()) {
                if (item != null && !item.isEmpty()) p.getWorld().dropItemNaturally(p.getLocation(), item);
            }
            p.getInventory().clear();
            p.setHealth(0);
        }
        release(p);
    }

    // ---------- wand and command ----------
    @EventHandler public void onWand(PlayerInteractEvent e) {
        ItemStack held = e.getItem();
        if (e.getHand() != EquipmentSlot.HAND || e.getClickedBlock() == null || held == null || !held.hasItemMeta()) return;
        if (!held.getItemMeta().getPersistentDataContainer().has(wandKey)) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        if (!p.hasPermission("combatlock.admin")) return;
        int i = e.getAction() == Action.LEFT_CLICK_BLOCK ? 0 : 1;
        picks.computeIfAbsent(p.getUniqueId(), k -> new Location[2])[i] = e.getClickedBlock().getLocation();
        msg(p, "Corner " + (i + 1) + " set.", NamedTextColor.YELLOW);
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p) || args.length == 0) return false;
        switch (args[0].toLowerCase()) {
            case "edit" -> {
                ItemStack wand = new ItemStack(Material.BLAZE_ROD);
                wand.editMeta(m -> {
                    m.displayName(Component.text("Combat Wand", NamedTextColor.GOLD));
                    m.getPersistentDataContainer().set(wandKey, PersistentDataType.BOOLEAN, true);
                });
                p.getInventory().addItem(wand);
                msg(p, "Left-click corner 1, right-click corner 2, then /combat save", NamedTextColor.YELLOW);
            }
            case "save" -> {
                Location[] c = picks.get(p.getUniqueId());
                if (c == null || c[0] == null || c[1] == null || c[0].getWorld() != c[1].getWorld()) {
                    msg(p, "Set both corners first.", NamedTextColor.RED);
                    return true;
                }
                zones.add(new Zone(c[0].getWorld().getName(),
                        Math.min(c[0].getBlockX(), c[1].getBlockX()), Math.min(c[0].getBlockZ(), c[1].getBlockZ()),
                        Math.max(c[0].getBlockX(), c[1].getBlockX()), Math.max(c[0].getBlockZ(), c[1].getBlockZ())));
                picks.remove(p.getUniqueId());
                store();
                msg(p, "Zone saved.", NamedTextColor.GREEN);
            }
            case "delete" -> {
                Location l = p.getLocation();
                boolean gone = zones.removeIf(z -> z.has(l.getWorld().getName(), l.getX(), l.getZ()));
                store();
                msg(p, gone ? "Zone deleted." : "Stand inside a zone to delete it.", NamedTextColor.YELLOW);
            }
            default -> { return false; }
        }
        return true;
    }

    private void store() {
        getConfig().set("zones", zones.stream().map(z -> z.world() + ";" + z.x1() + ";" + z.z1() + ";" + z.x2() + ";" + z.z2()).toList());
        saveConfig();
    }
}

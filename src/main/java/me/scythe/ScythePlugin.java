package me.scythe;

import org.bukkit.*;
import org.bukkit.attribute.*;
import org.bukkit.command.*;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.*;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.*;
import org.bukkit.util.Vector;
import org.bukkit.util.RayTraceResult;
import java.util.*;

public class ScythePlugin extends JavaPlugin implements Listener {
    static final int MODEL = 6491;
    static final Particle.DustOptions BLOOD = new Particle.DustOptions(Color.fromRGB(204, 0, 0), 1.0f);
    static final Particle.DustOptions BEAM = new Particle.DustOptions(Color.fromRGB(204, 0, 0), 1.2f);
    static final Map<String, Integer> ENCHANTS = new LinkedHashMap<>();
    static {
        ENCHANTS.put("bloodlust", 3); ENCHANTS.put("pull", 3); ENCHANTS.put("executioner", 3);
        ENCHANTS.put("crowd_reaper", 3); ENCHANTS.put("blood_mark", 2); ENCHANTS.put("harvest_rush", 3);
    }
    static final List<PotionEffectType> BAD = List.of(PotionEffectType.POISON, PotionEffectType.WITHER,
            PotionEffectType.SLOWNESS, PotionEffectType.WEAKNESS, PotionEffectType.BLINDNESS,
            PotionEffectType.NAUSEA, PotionEffectType.HUNGER, PotionEffectType.MINING_FATIGUE,
            PotionEffectType.LEVITATION, PotionEffectType.UNLUCK, PotionEffectType.DARKNESS);

    private final Map<UUID, Long> beamReady = new HashMap<>();
    private final Map<UUID, Long> combat = new HashMap<>();
    private final Map<UUID, Long> marked = new HashMap<>();
    private NamespacedKey kills, dmgKey, spdKey, crowdDmg, crowdSpd;
    private long ticks;
    private com.sun.net.httpserver.HttpServer web;
    private String packUrl = "";
    private byte[] packHash;

    @Override public void onEnable() {
        saveDefaultConfig();
        startPack();
        kills = new NamespacedKey(this, "kills");
        dmgKey = new NamespacedKey(this, "damage");
        spdKey = new NamespacedKey(this, "speed");
        crowdDmg = new NamespacedKey(this, "crowd_damage");
        crowdSpd = new NamespacedKey(this, "crowd_speed");
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 1L, 1L);
    }

    /** Serves the resource pack stored inside this jar, so players get it on join. */
    private void startPack() {
        String host = getConfig().getString("pack-host", "");
        if (host.isEmpty()) {
            getLogger().warning("Set pack-host in config.yml to send the resource pack to players.");
            return;
        }
        int port = getConfig().getInt("pack-port", 8163);
        try (java.io.InputStream in = getResource("pack.zip")) {
            byte[] zip = in.readAllBytes();
            packHash = java.security.MessageDigest.getInstance("SHA-1").digest(zip);
            web = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress(port), 0);
            web.createContext("/pack.zip", x -> {
                x.getResponseHeaders().set("Content-Type", "application/zip");
                x.sendResponseHeaders(200, zip.length);
                try (java.io.OutputStream out = x.getResponseBody()) { out.write(zip); }
            });
            web.start();
            packUrl = "http://" + host + ":" + port + "/pack.zip";
        } catch (Exception ex) {
            getLogger().severe("Could not serve the resource pack: " + ex);
        }
    }

    @Override public void onDisable() {
        if (web != null) web.stop(0);
        for (Player p : getServer().getOnlinePlayers()) crowd(p, 0, 0);
    }

    // ---------- item ----------
    boolean isScythe(ItemStack i) {
        return i != null && i.hasItemMeta() && i.getItemMeta().getPersistentDataContainer().has(kills, PersistentDataType.INTEGER);
    }
    int data(ItemStack i, NamespacedKey k) {
        return i.getItemMeta().getPersistentDataContainer().getOrDefault(k, PersistentDataType.INTEGER, 0);
    }
    int level(ItemStack i, String name) { return data(i, new NamespacedKey(this, "ench_" + name)); }

    ItemStack createScythe() {
        ItemStack item = new ItemStack(Material.NETHERITE_SWORD);
        ItemMeta m = item.getItemMeta();
        m.setDisplayName(ChatColor.RED + "Clown's Scythe");
        m.setCustomModelData(MODEL);
        m.setEnchantmentGlintOverride(true);
        ((org.bukkit.inventory.meta.Damageable) m).setMaxDamage(500);
        m.getPersistentDataContainer().set(kills, PersistentDataType.INTEGER, 0);
        item.setItemMeta(m);
        refresh(item);
        return item;
    }

    static String roman(int n) { return new String[]{"", "I", "II", "III"}[n]; }

    /** Rebuilds attributes and lore from the stored kills and enchantments. */
    void refresh(ItemStack item) {
        ItemMeta m = item.getItemMeta();
        int k = data(item, kills);
        int per = Math.max(1, getConfig().getInt("kills-per-damage"));
        int bonus = Math.min(5, k / per);
        m.removeAttributeModifier(Attribute.ATTACK_DAMAGE);
        m.removeAttributeModifier(Attribute.ATTACK_SPEED);
        m.addAttributeModifier(Attribute.ATTACK_DAMAGE, new AttributeModifier(dmgKey,
                getConfig().getDouble("attack-damage") - 1 + bonus, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND));
        m.addAttributeModifier(Attribute.ATTACK_SPEED, new AttributeModifier(spdKey,
                -2.4, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND));

        List<String> lore = new ArrayList<>();
        for (Map.Entry<String, Integer> e : ENCHANTS.entrySet()) {
            int l = level(item, e.getKey());
            if (l == 0) continue;
            StringBuilder n = new StringBuilder();
            for (String w : e.getKey().split("_")) n.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1)).append(' ');
            lore.add("§7" + n + roman(l));
        }
        lore.add("§7Kills: §c" + k);
        lore.add("§7Damage Bonus: §c+" + bonus);
        if (bonus < 5) lore.add("§8" + (per - k % per) + " kills to +" + (bonus + 1));
        int a1 = getConfig().getInt("aura1-kills"), a2 = getConfig().getInt("aura2-kills");
        if (k >= a2) lore.add("§4❈ Blood Aura II §8(Strength II, Speed II, Resistance I)");
        else if (k >= a1) lore.add("§c❈ Blood Aura I §7— " + (a2 - k) + " kills to Tier II");
        else lore.add("§8❈ Blood Aura locked §7— " + (a1 - k) + " kills to unlock");
        lore.add("");
        lore.add("§8▶ Right-click to fire a Blood Beam");
        lore.add("§8  Costs 1.5 hearts · 1.5s cooldown");
        m.setLore(lore);
        item.setItemMeta(m);
    }

    // ---------- melee ----------
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMelee(EntityDamageByEntityEvent e) {
        if (beaming || e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        if (!(e.getDamager() instanceof Player p) || !(e.getEntity() instanceof LivingEntity t)) return;
        ItemStack item = p.getInventory().getItemInMainHand();
        if (!isScythe(item)) return;

        double extra = 0;
        int exec = level(item, "executioner");
        if (exec > 0 && p.getHealth() <= 6) extra += 1.5 * exec;
        int mark = level(item, "blood_mark");
        if (mark > 0) {
            if (marked.getOrDefault(t.getUniqueId(), 0L) > ticks) extra += mark;
            marked.put(t.getUniqueId(), ticks + 100);
            t.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 100, 0));
        }
        e.setDamage(e.getDamage() + extra);

        heal(p, getConfig().getDouble("attack-damage") * getConfig().getDouble("lifesteal-percent") + level(item, "bloodlust") * 0.5);

        double strength = 0.4 + (1 + level(item, "pull")) * 0.15;
        getServer().getScheduler().runTask(this, () -> {
            if (!t.isValid() || !t.getWorld().equals(p.getWorld())) return;
            Vector d = p.getLocation().toVector().subtract(t.getLocation().toVector());
            if (d.lengthSquared() < 0.01) return;
            d.normalize();
            t.setVelocity(new Vector(d.getX() * strength, Math.max(d.getY() * 0.1, -0.1), d.getZ() * strength));
        });
    }

    static void heal(LivingEntity l, double amount) {
        if (l.isDead()) return;
        l.setHealth(Math.min(l.getAttribute(Attribute.MAX_HEALTH).getValue(), l.getHealth() + amount));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAnyDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p) combat.put(p.getUniqueId(), ticks);
        if (e instanceof EntityDamageByEntityEvent by) {
            Entity a = by.getDamager();
            if (a instanceof Projectile pr && pr.getShooter() instanceof Entity s) a = s;
            if (a instanceof Player p) combat.put(p.getUniqueId(), ticks);
        }
    }

    // ---------- kills ----------
    @EventHandler public void onPlayerDeath(PlayerDeathEvent e) {
        Player k = e.getEntity().getKiller();
        if (k == null || k == e.getEntity()) return;
        ItemStack item = k.getInventory().getItemInMainHand();
        if (!isScythe(item)) return;
        addKills(k, item, 1);
        int n = data(item, kills);
        String v = e.getEntity().getName();
        e.setDeathMessage(n >= 100 ? "☠ " + v + " was condemned by " + k.getName() + ". [" + n + " kills]"
                : n >= 50 ? "☠ " + v + " was reaped by " + k.getName() + ". [" + n + " kills]"
                : "☠ " + v + " was slain by " + k.getName() + "'s Scythe.");
    }

    @EventHandler public void onMobDeath(EntityDeathEvent e) {
        Player k = e.getEntity().getKiller();
        if (k == null || e.getEntity() instanceof Player || !getConfig().getBoolean("count-mob-kills")) return;
        ItemStack item = k.getInventory().getItemInMainHand();
        if (isScythe(item)) addKills(k, item, 1);
    }

    void addKills(Player p, ItemStack item, int amount) {
        int before = data(item, kills), now = Math.max(0, before + amount);
        ItemMeta m = item.getItemMeta();
        m.getPersistentDataContainer().set(kills, PersistentDataType.INTEGER, now);
        item.setItemMeta(m);
        refresh(item);
        int per = Math.max(1, getConfig().getInt("kills-per-damage"));
        if (now / per > before / per && now / per <= 5)
            p.sendTitle("§4Scythe Milestone", "§cYour scythe now has +" + now / per + " bonus damage.", 5, 40, 10);
        if (before < getConfig().getInt("aura1-kills") && now >= getConfig().getInt("aura1-kills"))
            p.sendTitle("§4Blood Aura", "§cYou are becoming something else.", 5, 60, 10);
        if (before < getConfig().getInt("aura2-kills") && now >= getConfig().getInt("aura2-kills"))
            p.sendTitle("§4Blood Aura II", "§cThere is no going back.", 5, 60, 10);
        p.sendMessage("§4[Scythe] §7Kills: §c" + now);
        int rush = level(item, "harvest_rush");
        if (rush > 0 && amount > 0 && Math.random() * 100 < new int[]{0, 40, 70, 100}[rush]) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 60, 1));
            p.addPotionEffect(new PotionEffect(PotionEffectType.HASTE, 60, 1));
            p.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, 60, 0));
        }
    }

    // ---------- blood beam ----------
    @EventHandler public void onUse(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        if (!isScythe(e.getItem()) || !getConfig().getBoolean("beam-enabled")) return;
        if (e.getClickedBlock() != null && e.getClickedBlock().getType().isInteractable() && !p.isSneaking()) return;
        long left = beamReady.getOrDefault(p.getUniqueId(), 0L) - ticks;
        if (left > 0) { bar(p, "§cBeam recharging... §7(" + String.format("%.1f", left / 20.0) + "s)"); return; }
        double cost = getConfig().getDouble("beam-health-cost");
        boolean free = p.getGameMode() == GameMode.CREATIVE;
        if (!free && p.getHealth() <= cost) { bar(p, "§cNot enough health to fire!"); return; }
        if (!free) p.setHealth(p.getHealth() - cost);

        List<PotionEffect> moved = new ArrayList<>();
        for (PotionEffectType type : BAD) {
            PotionEffect eff = p.getPotionEffect(type);
            if (eff != null) { moved.add(eff); p.removePotionEffect(type); }
        }
        int cd = getConfig().getInt("beam-cooldown-ticks");
        beamReady.put(p.getUniqueId(), ticks + cd);
        p.setCooldown(Material.NETHERITE_SWORD, cd);
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_WITHER_SHOOT, 1.5f, 0.8f);
        fireBeam(p, p.getEyeLocation().subtract(0, 0.1, 0), p.getEyeLocation().getDirection(),
                getConfig().getDouble("beam-damage"), moved);
    }

    static void bar(Player p, String s) {
        p.sendTitle(" ", s, 0, 20, 5);
    }

    void fireBeam(LivingEntity owner, Location start, Vector dir, double damage, List<PotionEffect> moved) {
        World w = start.getWorld();
        Vector step = dir.clone().normalize();
        Vector side = new Vector(-step.getZ(), 0, step.getX());
        if (side.lengthSquared() < 1.0E-4) side = new Vector(1, 0, 0);
        side.normalize();
        Vector perp = side;
        double range = getConfig().getInt("beam-range");
        new org.bukkit.scheduler.BukkitRunnable() {
            final Location pos = start.clone();
            double travelled;
            @Override public void run() {
                // two 1-block sub-steps per tick (2 blocks/tick, like the mod)
                for (int i = 0; i < 2; i++) {
                    if (travelled >= range || !owner.isValid()) { cancel(); return; }
                    for (double o = -1.5; o <= 1.5; o += 0.4)
                        for (double y = -0.5; y <= 0.5; y += 0.4)
                            if (i == 0) w.spawnParticle(Particle.DUST, pos.getX() + perp.getX() * o, pos.getY() + y,
                                    pos.getZ() + perp.getZ() * o, 1, 0.05, 0.05, 0.05, 0, BEAM);
                    for (Entity en : w.getNearbyEntities(pos, 1.5, 0.5, 1.5)) {
                        if (en == owner || !(en instanceof LivingEntity t) || en instanceof ArmorStand || t.isDead()) continue;
                        if (en instanceof Player tp && (tp.getGameMode() == GameMode.SPECTATOR || tp.getGameMode() == GameMode.CREATIVE)) continue;
                        hit(owner, t, damage, moved);
                        cancel();
                        return;
                    }
                    RayTraceResult r = w.rayTraceBlocks(pos, step, 1.0, FluidCollisionMode.NEVER, true);
                    if (r != null) {
                        Vector h = r.getHitPosition();
                        w.spawnParticle(Particle.DUST, h.getX(), h.getY(), h.getZ(), 20, 0.4, 0.4, 0.4, 0, BEAM);
                        cancel();
                        return;
                    }
                    pos.add(step);
                    travelled++;
                }
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private boolean beaming; // stops beam damage counting as a melee hit
    private void hit(LivingEntity owner, LivingEntity t, double damage, List<PotionEffect> moved) {
        double before = t.getHealth() + t.getAbsorptionAmount();
        beaming = true;
        try {
            if (!(owner instanceof Player) || getConfig().getBoolean("beam-kill-credit")) {
                org.bukkit.damage.DamageSource src = org.bukkit.damage.DamageSource
                        .builder(org.bukkit.damage.DamageType.MOB_PROJECTILE)
                        .withCausingEntity(owner).withDirectEntity(owner).build();
                t.damage(damage, src);
            } else t.damage(damage);
        } finally { beaming = false; }
        if (t.getHealth() + t.getAbsorptionAmount() >= before) return; // blocked by protection
        for (PotionEffect eff : moved) t.addPotionEffect(eff);
        Location l = t.getLocation();
        for (double o = -1.5; o <= 1.5; o += 0.3)
            t.getWorld().spawnParticle(Particle.DUST, l.getX() + o, l.getY() + 1, l.getZ() + o, 3, 0.3, 0.3, 0.3, 0, BEAM);
        t.getWorld().spawnParticle(Particle.DAMAGE_INDICATOR, l.clone().add(0, 1, 0), 8, 0.3, 0.3, 0.3, 0.05);
    }

    // ---------- aura + crowd reaper ----------
    private void tick() {
        ticks++;
        for (Player p : getServer().getOnlinePlayers()) {
            if (p.isDead()) continue;
            ItemStack item = p.getInventory().getItemInMainHand();
            if (!isScythe(item)) { crowd(p, 0, 0); continue; }
            int crowdLevel = level(item, "crowd_reaper");
            if (ticks % 5 == 0) {
                int near = 0;
                if (crowdLevel > 0)
                    for (Entity en : p.getNearbyEntities(8, 8, 8))
                        if (en instanceof Monster || (en instanceof Player o && o.getGameMode() != GameMode.CREATIVE && o.getGameMode() != GameMode.SPECTATOR)) near++;
                near = Math.min(5, near);
                crowd(p, near * crowdLevel * 0.25, near * crowdLevel * 0.03);
            }
            int k = data(item, kills);
            if (!getConfig().getBoolean("aura-enabled") || k < getConfig().getInt("aura1-kills")) continue;
            boolean two = k >= getConfig().getInt("aura2-kills");
            if (ticks % 10 == 0) {
                give(p, PotionEffectType.STRENGTH, two ? 1 : 0);
                give(p, PotionEffectType.SPEED, two ? 1 : 0);
                give(p, PotionEffectType.RESISTANCE, 0);
            }
            boolean fighting = combat.containsKey(p.getUniqueId()) && ticks - combat.get(p.getUniqueId()) <= getConfig().getInt("combat-window-ticks");
            int every = Math.max(1, getConfig().getInt(two ? "aura2-regen-ticks" : "aura1-regen-ticks"));
            if (fighting && ticks % every == 0) heal(p, getConfig().getDouble("aura-heal"));
            if (ticks % 4 == 0)
                p.getWorld().spawnParticle(Particle.DUST, p.getLocation().add((Math.random() - 0.5) * 1.5, 2.2,
                        (Math.random() - 0.5) * 1.5), 1, 0, 0, 0, 0, BLOOD);
        }
    }

    private static void give(Player p, PotionEffectType type, int amp) {
        PotionEffect cur = p.getPotionEffect(type);
        if (cur == null || cur.getAmplifier() < amp || (cur.getAmplifier() == amp && cur.getDuration() < 20))
            p.addPotionEffect(new PotionEffect(type, 25, amp, false, false, true));
    }

    private void crowd(Player p, double damage, double speed) {
        set(p.getAttribute(Attribute.ATTACK_DAMAGE), crowdDmg, damage);
        set(p.getAttribute(Attribute.ATTACK_SPEED), crowdSpd, speed);
    }
    private static void set(AttributeInstance a, NamespacedKey key, double value) {
        for (AttributeModifier m : new ArrayList<>(a.getModifiers()))
            if (m.getKey().equals(key)) a.removeModifier(m);
        if (value > 0) a.addModifier(new AttributeModifier(key, value, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY));
    }

    @EventHandler public void onJoin(PlayerJoinEvent e) {
        crowd(e.getPlayer(), 0, 0);
        String url = getConfig().getString("resource-pack-url", "");
        if (!url.isEmpty()) e.getPlayer().setResourcePack(url);
        else if (!packUrl.isEmpty()) e.getPlayer().setResourcePack(packUrl, packHash);
    }

    // ---------- command ----------
    @Override public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (a.length == 0) return false;
        String sub = a[0].toLowerCase();
        if (sub.equals("reload")) { reloadConfig(); s.sendMessage("Reloaded."); return true; }
        if (sub.equals("give")) {
            Player t = a.length > 1 ? getServer().getPlayer(a[1]) : s instanceof Player p ? p : null;
            if (t == null) { s.sendMessage("Player not found."); return true; }
            t.getInventory().addItem(createScythe()).values().forEach(i -> t.getWorld().dropItem(t.getLocation(), i));
            return true;
        }
        if (!(s instanceof Player p)) { s.sendMessage("Run this in game."); return true; }
        ItemStack item = p.getInventory().getItemInMainHand();
        if (!isScythe(item)) { s.sendMessage("§cHold the scythe first."); return true; }
        try {
            if (sub.equals("kills") && a.length == 2) { addKills(p, item, Integer.parseInt(a[1]) - data(item, kills)); return true; }
            if (sub.equals("enchant") && a.length == 3 && ENCHANTS.containsKey(a[1].toLowerCase())) {
                int l = Math.max(0, Math.min(ENCHANTS.get(a[1].toLowerCase()), Integer.parseInt(a[2])));
                ItemMeta m = item.getItemMeta();
                m.getPersistentDataContainer().set(new NamespacedKey(this, "ench_" + a[1].toLowerCase()), PersistentDataType.INTEGER, l);
                item.setItemMeta(m);
                refresh(item);
                return true;
            }
        } catch (NumberFormatException ex) { s.sendMessage("§cThat is not a number."); return true; }
        s.sendMessage("§cEnchants: " + String.join(", ", ENCHANTS.keySet()));
        return true;
    }

    @Override public List<String> onTabComplete(CommandSender s, Command c, String label, String[] a) {
        if (a.length == 1) return List.of("give", "enchant", "kills", "reload").stream().filter(x -> x.startsWith(a[0])).toList();
        if (a.length == 2 && a[0].equals("enchant")) return ENCHANTS.keySet().stream().filter(x -> x.startsWith(a[1])).toList();
        return null;
    }
}

package com.aiwars;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.NamespacedKey;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public final class AIWars extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {

    private final Map<UUID, Warrior> warriors = new HashMap<>();
    private final Set<UUID> warnedMinutes = new HashSet<>();
    private final Set<UUID> lethalAiTargets = new HashSet<>();
    private final Map<Integer, UUID> squadTargets = new HashMap<>();
    private final Map<UUID, Long> defensiveWindows = new HashMap<>();
    private final Map<UUID, Long> lastComboHit = new HashMap<>();
    private final Map<UUID, Integer> comboStacks = new HashMap<>();
    private final Map<UUID, Long> nextMovementBurst = new HashMap<>();
    private int warriorSequence;

    private NamespacedKey warriorKey;
    private NamespacedKey targetKey;
    private boolean aiEnabled = true;
    private boolean warActive;
    private boolean spawningComplete;
    private int remainingToSpawn;
    private int eliminated;
    private long nextWarAt;
    private BukkitTask scheduleTask;
    private BukkitTask spawnTask;
    private BukkitTask targetTask;
    private BukkitTask performanceTask;
    private BukkitTask combatTask;

    private static final class Warrior {
        private final UUID entityId;
        private UUID targetId;
        private final int squadId;
        private Warrior(UUID entityId, UUID targetId, int squadId) {
            this.entityId = entityId;
            this.targetId = targetId;
            this.squadId = squadId;
        }
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        warriorKey = new NamespacedKey(this, "warrior");
        targetKey = new NamespacedKey(this, "target");
        cleanupOldWarriors();

        PluginCommand command = getCommand("ai");
        if (command != null) {
            command.setExecutor(this);
            command.setTabCompleter(this);
        }
        getServer().getPluginManager().registerEvents(this, this);

        nextWarAt = System.currentTimeMillis() + intervalMillis();
        scheduleTask = Bukkit.getScheduler().runTaskTimer(this, this::tickSchedule, 20L, 20L);
        performanceTask = Bukkit.getScheduler().runTaskTimer(this, this::updateAiActivity, 40L, 40L);
        combatTask = Bukkit.getScheduler().runTaskTimer(this, this::runCombatTactics, 5L, 5L);
        getLogger().info("AI Wars enabled. Next invasion is scheduled.");
    }

    @Override
    public void onDisable() {
        if (scheduleTask != null) scheduleTask.cancel();
        if (spawnTask != null) spawnTask.cancel();
        if (targetTask != null) targetTask.cancel();
        if (performanceTask != null) performanceTask.cancel();
        if (combatTask != null) combatTask.cancel();
        removeAllWarriors();
    }

    private long intervalMillis() {
        long hours = Math.max(1L, getConfig().getLong("settings.interval-hours", 3L));
        return hours * 60L * 60L * 1000L;
    }

    private void tickSchedule() {
        if (!aiEnabled || warActive) return;

        long secondsLeft = Math.max(0L, (nextWarAt - System.currentTimeMillis()) / 1000L);
        if (getConfig().getBoolean("announcements.enabled", true)) {
            for (Map<?, ?> warning : getConfig().getMapList("announcements.warnings")) {
                Object rawMinutes = warning.get("minutes");
                Object rawMessage = warning.get("message");
                if (!(rawMinutes instanceof Number minutes) || rawMessage == null) continue;
                long threshold = minutes.longValue() * 60L;
                if (secondsLeft <= threshold && secondsLeft > threshold - 1L
                        && warnedMinutes.add(UUID.nameUUIDFromBytes(("warning-" + minutes).getBytes()))) {
                    broadcast(String.valueOf(rawMessage));
                }
            }
        }
        if (System.currentTimeMillis() >= nextWarAt) {
            if (Bukkit.getOnlinePlayers().isEmpty()) {
                nextWarAt = System.currentTimeMillis() + 60_000L;
                return;
            }
            startWar();
        }
    }

    private void startWar() {
        if (!aiEnabled || warActive) return;
        if (Bukkit.getOnlinePlayers().isEmpty()) {
            nextWarAt = System.currentTimeMillis() + 60_000L;
            return;
        }

        warActive = true;
        spawningComplete = false;
        eliminated = 0;
        warriors.clear();
        squadTargets.clear();
        warriorSequence = 0;
        lethalAiTargets.clear();
        remainingToSpawn = Math.max(1, getConfig().getInt("settings.warriors-per-war", 100));
        warnedMinutes.clear();
        broadcast(message("war-start").replace("100", String.valueOf(remainingToSpawn)));

        int batchSize = Math.max(1, getConfig().getInt("settings.spawn-batch-size", 5));
        long delay = Math.max(1L, getConfig().getLong("settings.spawn-batch-delay-ticks", 20L));
        spawnTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            if (!warActive || !aiEnabled) {
                if (spawnTask != null) spawnTask.cancel();
                return;
            }
            int count = Math.min(batchSize, remainingToSpawn);
            int spawned = 0;
            for (int i = 0; i < count; i++) {
                if (spawnWarrior()) spawned++;
            }
            remainingToSpawn -= spawned;
            if (remainingToSpawn <= 0) {
                spawningComplete = true;
                if (spawnTask != null) spawnTask.cancel();
                checkWarEnd();
            }
        }, 1L, delay);

        long refresh = Math.max(10L, getConfig().getLong("settings.target-refresh-ticks", 40L));
        targetTask = Bukkit.getScheduler().runTaskTimer(this, this::refreshTargets, refresh, refresh);
    }

    private boolean spawnWarrior() {
        if (Bukkit.getOnlinePlayers().isEmpty()) return false;

        int squadId = warriorSequence / Math.max(1, getConfig().getInt("tactics.squad-size", 5));
        Player target = squadTargets.containsKey(squadId) ? Bukkit.getPlayer(squadTargets.get(squadId)) : null;
        if (target == null || !target.isOnline() || target.isDead()) {
            target = chooseTarget(null, null);
            if (target == null) return false;
            squadTargets.put(squadId, target.getUniqueId());
        }

        Location spawn = findSpawnLocation(target);
        if (spawn == null) return false;

        Zombie zombie = spawn.getWorld().spawn(spawn, Zombie.class);
        zombie.setAdult();
        zombie.setPersistent(true);
        zombie.setRemoveWhenFarAway(false);
        zombie.setCanPickupItems(false);
        zombie.setShouldBurnInDay(false);
        zombie.setCustomName(color("&c&l" + getConfig().getString("settings.warrior-rank", "LT2")
                + " &8| &fOG-" + String.format("%03d", warriors.size() + 1)));
        zombie.setCustomNameVisible(true);
        zombie.getPersistentDataContainer().set(warriorKey, PersistentDataType.BYTE, (byte) 1);
        zombie.getPersistentDataContainer().set(targetKey, PersistentDataType.STRING, target.getUniqueId().toString());
        equipWarrior(zombie);
        tuneCombatAttributes(zombie);
        zombie.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, Integer.MAX_VALUE, 1, false, false));
        zombie.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, Integer.MAX_VALUE, 0, false, false));
        zombie.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, Integer.MAX_VALUE, 0, false, false));
        zombie.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, Integer.MAX_VALUE, 0, false, false));
        zombie.setTarget(target);

        warriorSequence++;
        warriors.put(zombie.getUniqueId(), new Warrior(zombie.getUniqueId(), target.getUniqueId(), squadId));
        if (warriorSequence == 1 || warriorSequence % Math.max(1, getConfig().getInt("tactics.squad-size", 5)) == 1) {
            target.sendMessage(color(message("target-marked").replace("%target%", target.getName())));
        }
        return true;
    }

    private void equipWarrior(Zombie zombie) {
        EntityEquipment equipment = zombie.getEquipment();
        if (equipment == null) return;
        ItemStack sword = new ItemStack(Material.NETHERITE_SWORD);
        sword.addUnsafeEnchantment(Enchantment.SHARPNESS, 3);
        ItemStack helmet = new ItemStack(Material.NETHERITE_HELMET);
        ItemStack chest = new ItemStack(Material.NETHERITE_CHESTPLATE);
        ItemStack legs = new ItemStack(Material.NETHERITE_LEGGINGS);
        ItemStack boots = new ItemStack(Material.NETHERITE_BOOTS);
        ItemStack shield = new ItemStack(Material.SHIELD);
        sword.addUnsafeEnchantment(Enchantment.SHARPNESS, 5);
        sword.addUnsafeEnchantment(Enchantment.FIRE_ASPECT, 1);
        for (ItemStack item : List.of(helmet, chest, legs, boots)) {
            item.addUnsafeEnchantment(Enchantment.PROTECTION, 3);
            item.addUnsafeEnchantment(Enchantment.UNBREAKING, 3);
        }
        equipment.setItemInOffHand(shield);
        equipment.setItemInMainHand(sword);
        equipment.setHelmet(helmet);
        equipment.setChestplate(chest);
        equipment.setLeggings(legs);
        equipment.setBoots(boots);
        equipment.setItemInMainHandDropChance(0.0f);
        equipment.setHelmetDropChance(0.0f);
        equipment.setChestplateDropChance(0.0f);
        equipment.setLeggingsDropChance(0.0f);
        equipment.setBootsDropChance(0.0f);
        equipment.setItemInOffHandDropChance(0.0f);
    }

    private void tuneCombatAttributes(Zombie zombie) {
        double maxHealth = Math.max(20.0, getConfig().getDouble("combat.max-health", 36.0));
        setAttribute(zombie, Attribute.ATTACK_DAMAGE, getConfig().getDouble("combat.attack-damage", 11.0));
        setAttribute(zombie, Attribute.ATTACK_SPEED, getConfig().getDouble("combat.attack-speed", 4.0));
        setAttribute(zombie, Attribute.MOVEMENT_SPEED, getConfig().getDouble("combat.movement-speed", 0.34));
        setAttribute(zombie, Attribute.FOLLOW_RANGE, getConfig().getDouble("combat.follow-range", 48.0));
        setAttribute(zombie, Attribute.MAX_HEALTH, maxHealth);
        setAttribute(zombie, Attribute.KNOCKBACK_RESISTANCE, getConfig().getDouble("combat.knockback-resistance", 0.35));
        zombie.setHealth(maxHealth);
    }

    private void setAttribute(LivingEntity entity, Attribute attribute, double value) {
        var instance = entity.getAttribute(attribute);
        if (instance != null) instance.setBaseValue(value);
    }

    private Location findSpawnLocation(Player target) {
        World world = target.getWorld();
        int min = Math.max(8, getConfig().getInt("settings.spawn-min-radius", 18));
        int max = Math.max(min, getConfig().getInt("settings.spawn-max-radius", 30));
        for (int attempt = 0; attempt < 12; attempt++) {
            double angle = ThreadLocalRandom.current().nextDouble(0, Math.PI * 2);
            int radius = ThreadLocalRandom.current().nextInt(min, max + 1);
            int x = target.getLocation().getBlockX() + (int) Math.round(Math.cos(angle) * radius);
            int z = target.getLocation().getBlockZ() + (int) Math.round(Math.sin(angle) * radius);
            int y = world.getHighestBlockYAt(x, z) + 1;
            Location candidate = new Location(world, x + 0.5, y, z + 0.5);
            if (candidate.getBlock().isPassable() && candidate.clone().add(0, 1, 0).getBlock().isPassable()) {
                return candidate;
            }
        }
        return target.getLocation().clone().add(0, 1, 0);
    }

    private Player chooseTarget(UUID excluded, World requiredWorld) {
        List<Player> candidates = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.isOnline() || player.isDead() || player.getGameMode().name().equals("SPECTATOR")) continue;
            if (excluded != null && excluded.equals(player.getUniqueId())) continue;
            if (requiredWorld != null && getConfig().getBoolean("settings.same-world-targets-only", true)
                    && !requiredWorld.equals(player.getWorld())) continue;
            candidates.add(player);
        }
        if (candidates.isEmpty()) return null;

        Map<UUID, Integer> load = new HashMap<>();
        for (Warrior warrior : warriors.values()) {
            if (warrior.targetId != null) load.merge(warrior.targetId, 1, Integer::sum);
        }
        candidates.sort(Comparator.comparingInt(p -> load.getOrDefault(p.getUniqueId(), 0)));
        int lowest = load.getOrDefault(candidates.get(0).getUniqueId(), 0);
        List<Player> leastTargeted = candidates.stream()
                .filter(p -> load.getOrDefault(p.getUniqueId(), 0) == lowest).toList();
        return leastTargeted.get(ThreadLocalRandom.current().nextInt(leastTargeted.size()));
    }

    private void updateAiActivity() {
        if (!warActive) return;
        double radius = Math.max(32.0, getConfig().getDouble("settings.ai-active-radius", 128.0));
        double radiusSquared = radius * radius;
        for (Warrior warrior : warriors.values()) {
            Entity entity = Bukkit.getEntity(warrior.entityId);
            if (!(entity instanceof Zombie zombie) || !zombie.isValid()) continue;
            Player target = warrior.targetId == null ? null : Bukkit.getPlayer(warrior.targetId);
            boolean nearby = target != null && target.isOnline() && !target.isDead()
                    && target.getWorld().equals(zombie.getWorld())
                    && target.getLocation().distanceSquared(zombie.getLocation()) <= radiusSquared;
            zombie.setAware(nearby);
            if (nearby && zombie.getTarget() != target) zombie.setTarget(target);
            if (!nearby) zombie.setTarget(null);
        }
    }

    private void runCombatTactics() {
        if (!warActive) return;
        long now = System.currentTimeMillis();
        for (Warrior warrior : warriors.values()) {
            Entity entity = Bukkit.getEntity(warrior.entityId);
            if (!(entity instanceof Zombie zombie) || !zombie.isValid() || !zombie.isAware()) continue;
            Player target = warrior.targetId == null ? null : Bukkit.getPlayer(warrior.targetId);
            if (target == null || !target.isOnline() || target.isDead()
                    || !target.getWorld().equals(zombie.getWorld())) continue;

            double distanceSquared = zombie.getLocation().distanceSquared(target.getLocation());
            if (distanceSquared > 8.0 * 8.0 || distanceSquared < 0.01) continue;

            // Close-range lateral movement makes the NPC less stationary in sword fights.
            long nextMove = nextMovementBurst.getOrDefault(zombie.getUniqueId(), 0L);
            if (now >= nextMove && distanceSquared <= 6.0 * 6.0) {
                Vector toward = target.getLocation().toVector().subtract(zombie.getLocation().toVector()).setY(0);
                if (toward.lengthSquared() > 0.001) {
                    toward.normalize();
                    Vector side = new Vector(-toward.getZ(), 0, toward.getX());
                    double sideSign = ThreadLocalRandom.current().nextBoolean() ? 1.0 : -1.0;
                    Vector burst;
                    if (distanceSquared < 2.8 * 2.8) {
                        burst = toward.clone().multiply(-0.22).add(side.multiply(sideSign * 0.25));
                    } else {
                        burst = toward.clone().multiply(0.12).add(side.multiply(sideSign * 0.30));
                    }
                    burst.setY(zombie.getVelocity().getY());
                    zombie.setVelocity(burst);
                }
                nextMovementBurst.put(zombie.getUniqueId(), now + ThreadLocalRandom.current().nextLong(450L, 850L));
            }

            // Short defensive windows reduce incoming damage; shield stays equipped in the offhand.
            long defensiveUntil = defensiveWindows.getOrDefault(zombie.getUniqueId(), 0L);
            if (now > defensiveUntil && ThreadLocalRandom.current().nextDouble() < 0.08) {
                defensiveWindows.put(zombie.getUniqueId(), now + 450L);
            }
        }
    }

    private void refreshTargets() {
        if (!warActive) return;
        for (Warrior warrior : new ArrayList<>(warriors.values())) {
            Entity entity = Bukkit.getEntity(warrior.entityId);
            if (!(entity instanceof Zombie zombie) || !zombie.isValid()) continue;
            Player current = warrior.targetId == null ? null : Bukkit.getPlayer(warrior.targetId);
            if (current == null || !current.isOnline() || current.isDead()
                    || (getConfig().getBoolean("settings.same-world-targets-only", true)
                    && !current.getWorld().equals(zombie.getWorld()))) {
                Player replacement = chooseTarget(warrior.targetId, zombie.getWorld());
                if (replacement == null) replacement = chooseTarget(null, zombie.getWorld());
                if (replacement == null) {
                    zombie.setTarget(null);
                    warrior.targetId = null;
                    zombie.getPersistentDataContainer().remove(targetKey);
                    continue;
                }
                UUID squadTarget = squadTargets.get(warrior.squadId);
                if (squadTarget == null || !squadTarget.equals(replacement.getUniqueId())) {
                    squadTargets.put(warrior.squadId, replacement.getUniqueId());
                    for (Warrior teammate : warriors.values()) {
                        if (teammate.squadId != warrior.squadId) continue;
                        teammate.targetId = replacement.getUniqueId();
                        Entity teammateEntity = Bukkit.getEntity(teammate.entityId);
                        if (teammateEntity instanceof Zombie teammateZombie && teammateZombie.isValid()) {
                            teammateZombie.getPersistentDataContainer().set(targetKey, PersistentDataType.STRING,
                                    replacement.getUniqueId().toString());
                            teammateZombie.setTarget(replacement);
                        }
                    }
                    replacement.sendMessage(color(message("target-marked").replace("%target%", replacement.getName())));
                }
            } else if (!(zombie.getTarget() instanceof Player p) || !p.getUniqueId().equals(current.getUniqueId())) {
                zombie.setTarget(current);
            }
        }
    }

    @EventHandler
    public void onEntityDamage(EntityDamageByEntityEvent event) {
        // A player who hits an AI becomes its immediate combat focus.
        if (event.getEntity() instanceof Zombie damagedZombie) {
            Warrior damagedWarrior = warriors.get(damagedZombie.getUniqueId());
            if (damagedWarrior != null && event.getDamager() instanceof Player attacker) {
                damagedWarrior.targetId = attacker.getUniqueId();
                damagedZombie.setTarget(attacker);
                damagedZombie.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 80, 1, false, false));
                damagedZombie.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, 60, 1, false, false));
                damagedZombie.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, 80, 1, false, false));
                damagedZombie.getPersistentDataContainer().set(targetKey, PersistentDataType.STRING,
                        attacker.getUniqueId().toString());

                // Nearby squad members assist the teammate under attack.
                double assistRangeSquared = 24.0 * 24.0;
                for (Warrior teammate : warriors.values()) {
                    if (teammate.squadId != damagedWarrior.squadId || teammate.entityId.equals(damagedWarrior.entityId)) continue;
                    Entity ally = Bukkit.getEntity(teammate.entityId);
                    if (ally instanceof Zombie allyZombie && allyZombie.isValid()
                            && allyZombie.getWorld().equals(damagedZombie.getWorld())
                            && allyZombie.getLocation().distanceSquared(damagedZombie.getLocation()) <= assistRangeSquared) {
                        teammate.targetId = attacker.getUniqueId();
                        allyZombie.setTarget(attacker);
                        allyZombie.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 60, 1, false, false));
                    }
                }
            }
        }

        if (event.getEntity() instanceof Zombie defendingZombie && warriors.containsKey(defendingZombie.getUniqueId())) {
            long defensiveUntil = defensiveWindows.getOrDefault(defendingZombie.getUniqueId(), 0L);
            if (System.currentTimeMillis() <= defensiveUntil && event.getDamager() instanceof Player) {
                event.setDamage(event.getDamage() * getConfig().getDouble("combat.block-damage-multiplier", 0.45));
            }
        }

        if (!(event.getEntity() instanceof Player victim) || !(event.getDamager() instanceof Zombie zombie)) return;
        Warrior warrior = warriors.get(zombie.getUniqueId());
        if (warrior == null || warrior.targetId == null || !warrior.targetId.equals(victim.getUniqueId())) return;

        // Consecutive hits build a short combo chain, then reset if the pressure stops.
        long now = System.currentTimeMillis();
        long previousHit = lastComboHit.getOrDefault(zombie.getUniqueId(), 0L);
        int combo = now - previousHit <= 2200L
                ? Math.min(4, comboStacks.getOrDefault(zombie.getUniqueId(), 0) + 1) : 1;
        lastComboHit.put(zombie.getUniqueId(), now);
        comboStacks.put(zombie.getUniqueId(), combo);
        if (combo >= 2) {
            double bonus = getConfig().getDouble("combat.combo-bonus-damage", 0.75) * (combo - 1);
            event.setDamage(event.getDamage() + bonus);
        }

        if (event.getFinalDamage() >= victim.getHealth()) {
            lethalAiTargets.add(victim.getUniqueId());
        }
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent event) {
        Player victim = event.getEntity();
        if (!lethalAiTargets.remove(victim.getUniqueId())) return;

        int withdrawn = 0;
        for (Warrior warrior : new ArrayList<>(warriors.values())) {
            if (!victim.getUniqueId().equals(warrior.targetId)) continue;
            Entity entity = Bukkit.getEntity(warrior.entityId);
            if (entity != null) entity.remove();
            warriors.remove(warrior.entityId);
            withdrawn++;
        }
        squadTargets.entrySet().removeIf(entry -> entry.getValue().equals(victim.getUniqueId()));
        broadcast(message("target-defeated").replace("%target%", victim.getName()));
        checkWarEnd();
    }

    @EventHandler
    public void onWarriorDeath(EntityDeathEvent event) {
        Entity entity = event.getEntity();
        if (!(entity instanceof Zombie zombie)) return;
        Warrior warrior = warriors.remove(zombie.getUniqueId());
        if (warrior == null) return;

        eliminated++;
        Player killer = zombie.getKiller();
        if (killer != null) {
            broadcast(message("warrior-eliminated").replace("%player%", killer.getName()));
        }
        checkWarEnd();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        // The periodic target manager will reassign this player's warriors.
    }

    private void checkWarEnd() {
        if (!warActive || !spawningComplete || !warriors.isEmpty()) return;
        warActive = false;
        if (targetTask != null) targetTask.cancel();
        broadcast(message("war-end")
                .replace("%alive%", "0")
                .replace("%eliminated%", String.valueOf(eliminated)));
        nextWarAt = System.currentTimeMillis() + intervalMillis();
        warnedMinutes.clear();
    }

    private void stopWar(boolean announce) {
        if (spawnTask != null) spawnTask.cancel();
        if (targetTask != null) targetTask.cancel();
        removeAllWarriors();
        warActive = false;
        spawningComplete = true;
        remainingToSpawn = 0;
        lethalAiTargets.clear();
        squadTargets.clear();
        if (announce) broadcast(message("stopped"));
        nextWarAt = System.currentTimeMillis() + intervalMillis();
        warnedMinutes.clear();
    }

    private void removeAllWarriors() {
        for (UUID id : new ArrayList<>(warriors.keySet())) {
            Entity entity = Bukkit.getEntity(id);
            if (entity != null) entity.remove();
        }
        warriors.clear();
        squadTargets.clear();
        defensiveWindows.clear();
        lastComboHit.clear();
        comboStacks.clear();
        nextMovementBurst.clear();
    }

    private void cleanupOldWarriors() {
        for (World world : Bukkit.getWorlds()) {
            for (Entity entity : world.getEntities()) {
                if (entity.getPersistentDataContainer().has(warriorKey, PersistentDataType.BYTE)) {
                    entity.remove();
                }
            }
        }
    }

    private String message(String key) {
        return getConfig().getString("messages." + key, "&cMissing message: " + key);
    }

    private void broadcast(String text) {
        Bukkit.broadcastMessage(color(getConfig().getString("messages.prefix", "") + text));
    }

    private String color(String text) {
        return ChatColor.translateAlternateColorCodes('&', text);
    }

    private String statusText() {
        return message("status")
                .replace("%enabled%", aiEnabled ? "ON" : "OFF")
                .replace("%war%", warActive ? "ACTIVE" : "SCHEDULED")
                .replace("%alive%", String.valueOf(warriors.size()))
                .replace("%eliminated%", String.valueOf(eliminated));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("aiwars.admin")) {
            sender.sendMessage(color(message("no-permission")));
            return true;
        }
        if (args.length != 1) {
            sender.sendMessage(color(message("usage")));
            return true;
        }

        switch (args[0].toLowerCase()) {
            case "off" -> {
                if (!aiEnabled) sender.sendMessage(color(message("already-disabled")));
                else {
                    aiEnabled = false;
                    stopWar(false);
                    sender.sendMessage(color(message("disabled")));
                }
            }
            case "start" -> {
                if (aiEnabled) sender.sendMessage(color(message("already-enabled")));
                else {
                    aiEnabled = true;
                    nextWarAt = System.currentTimeMillis() + intervalMillis();
                    warnedMinutes.clear();
                    sender.sendMessage(color(message("enabled")));
                }
            }
            case "status" -> sender.sendMessage(color(statusText()));
            case "stop" -> {
                if (!warActive) sender.sendMessage(color(message("no-war")));
                else stopWar(true);
            }
            case "reload" -> {
                reloadConfig();
                sender.sendMessage(color(message("prefix") + "&aConfiguration reloaded."));
            }
            default -> sender.sendMessage(color(message("usage")));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length != 1) return List.of();
        return List.of("off", "start", "status", "stop", "reload").stream()
                .filter(s -> s.startsWith(args[0].toLowerCase())).toList();
    }
}

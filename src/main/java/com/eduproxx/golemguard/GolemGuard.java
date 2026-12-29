package com.eduproxx.golemguard;

import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.*;

public class GolemGuard extends JavaPlugin implements Listener {

    private static final String MAIN_MENU_TITLE = ChatColor.DARK_GRAY + "Gestión del Gólem";
    private static final String BERSERK_MENU_TITLE = ChatColor.DARK_RED + "Modo Berserker (Depósito)";
    private static final String BLACKLIST_MENU_TITLE = ChatColor.DARK_GRAY + "Blacklist (Cabezas)";

    private static final long BERSERK_DURATION_SECONDS = 120L;  // 2 minutos
    private static final long RESPAWN_COOLDOWN_SECONDS = 3600L; // 1 hora
    private static final long TELEPORT_INTERVAL_SECONDS = 10L;  // cada 10s

    private static final int REQ_DIAMONDS = 32;
    private static final int REQ_EYES = 10;
    private static final int REQ_SKULLS = 1;
    private static final int REQ_REDSTONE = 32;

    private static final Set<Material> UNBREAKABLE_BLOCKS = Set.of(
            Material.BEDROCK, Material.OBSIDIAN, Material.CRYING_OBSIDIAN,
            Material.END_PORTAL_FRAME, Material.END_PORTAL, Material.NETHER_PORTAL,
            Material.BARRIER, Material.COMMAND_BLOCK, Material.REINFORCED_DEEPSLATE,
            Material.CHEST, Material.TRAPPED_CHEST, Material.BARREL, Material.ENDER_CHEST
    );

    private NamespacedKey ownerKey, blockWorldKey, blockXKey, blockYKey, blockZKey;
    private NamespacedKey berserkActiveKey, hologramTagKey;
    private NamespacedKey depDiamondKey, depEyeKey, depSkullKey, depRedstoneKey;
    private NamespacedKey blacklistKey, headUuidKey;

    private final Map<Location, UUID> linkedGolems = new HashMap<>();
    private final Set<UUID> activeBerserkGolems = new HashSet<>();
    private final Map<UUID, UUID> menuGolem = new HashMap<>(); // playerUUID -> golemUUID

    @Override
    public void onEnable() {
        ownerKey = new NamespacedKey(this, "golem_owner");
        blockWorldKey = new NamespacedKey(this, "golem_block_world");
        blockXKey = new NamespacedKey(this, "golem_block_x");
        blockYKey = new NamespacedKey(this, "golem_block_y");
        blockZKey = new NamespacedKey(this, "golem_block_z");
        berserkActiveKey = new NamespacedKey(this, "golem_berserk_active");
        hologramTagKey = new NamespacedKey(this, "golem_hologram");

        depDiamondKey = new NamespacedKey(this, "dep_diamond");
        depEyeKey = new NamespacedKey(this, "dep_eye");
        depSkullKey = new NamespacedKey(this, "dep_skull");
        depRedstoneKey = new NamespacedKey(this, "dep_redstone");
        blacklistKey = new NamespacedKey(this, "golem_blacklist_uuids");
        headUuidKey = new NamespacedKey(this, "head_uuid");

        getServer().getPluginManager().registerEvents(this, this);
        restoreGolemLinks();
        startBlacklistTargetLoop();
        getLogger().info("GolemGuard 2.0 (Persistencia + Depósito Berserker + Blacklist con Cabezas) activado.");
    }

    @Override
    public void onDisable() {
        // Limpiar hologramas TextDisplay al apagar para evitar duplicados
        for (World world : Bukkit.getWorlds()) {
            for (TextDisplay td : world.getEntitiesByClass(TextDisplay.class)) {
                if (td.getPersistentDataContainer().has(hologramTagKey, PersistentDataType.BYTE)) {
                    td.remove();
                }
            }
        }
        activeBerserkGolems.clear();
        linkedGolems.clear();
    }

    // =========================================================================
    // 1. PERSISTENCIA DE BLOQUES Y VÍNCULOS TRAS REINICIAR
    // =========================================================================

    private void saveGolemBlockLink(LivingEntity golem, Location blockLoc) {
        if (blockLoc.getWorld() == null) return;
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        pdc.set(blockWorldKey, PersistentDataType.STRING, blockLoc.getWorld().getName());
        pdc.set(blockXKey, PersistentDataType.INTEGER, blockLoc.getBlockX());
        pdc.set(blockYKey, PersistentDataType.INTEGER, blockLoc.getBlockY());
        pdc.set(blockZKey, PersistentDataType.INTEGER, blockLoc.getBlockZ());
        linkedGolems.put(blockLoc.getBlock().getLocation(), golem.getUniqueId());
    }

    private void restoreGolemLinks() {
        linkedGolems.clear();
        int restored = 0;
        for (World world : Bukkit.getWorlds()) {
            for (Entity entity : world.getEntities()) {
                if (!(entity instanceof IronGolem || entity instanceof Snowman)) continue;
                PersistentDataContainer pdc = entity.getPersistentDataContainer();
                String wName = pdc.get(blockWorldKey, PersistentDataType.STRING);
                if (wName == null) continue;
                World targetWorld = Bukkit.getWorld(wName);
                if (targetWorld == null) continue;

                Integer x = pdc.get(blockXKey, PersistentDataType.INTEGER);
                Integer y = pdc.get(blockYKey, PersistentDataType.INTEGER);
                Integer z = pdc.get(blockZKey, PersistentDataType.INTEGER);
                if (x == null || y == null || z == null) continue;

                Location loc = new Location(targetWorld, x, y, z);
                linkedGolems.put(loc, entity.getUniqueId());
                restored++;
            }
        }
        getLogger().info("Vínculos de gólems restaurados: " + restored);
    }

    // =========================================================================
    // 2. ABRIR MENÚ PRINCIPAL (Shift + clic derecho en el gólem o en su bloque)
    // =========================================================================

    @EventHandler
    public void onInteractGolem(PlayerInteractEntityEvent event) {
        Entity entity = event.getRightClicked();
        if (!(entity instanceof LivingEntity golem)) return;
        if (!(golem instanceof IronGolem || golem instanceof Snowman)) return;

        Player player = event.getPlayer();
        if (!player.isSneaking()) return;

        event.setCancelled(true);
        PersistentDataContainer pdc = golem.getPersistentDataContainer();

        // Si no tiene dueño, vincula al jugador y guarda el bloque debajo como base
        if (!pdc.has(ownerKey, PersistentDataType.STRING)) {
            pdc.set(ownerKey, PersistentDataType.STRING, player.getUniqueId().toString());
            saveGolemBlockLink(golem, golem.getLocation().clone().add(0, -1, 0));
            player.sendMessage(ChatColor.GREEN + "[GolemGuard] ¡Gólem vinculado a ti y a este bloque!");
        }

        String ownerStr = pdc.get(ownerKey, PersistentDataType.STRING);
        if (!ownerStr.equals(player.getUniqueId().toString()) && !player.isOp()) {
            player.spigot().sendMessage(ChatMessageType.ACTION_BAR,
                    new TextComponent(ChatColor.RED + "Este gólem pertenece a otro jugador."));
            return;
        }

        openMainMenu(player, golem);
    }

    @EventHandler
    public void onInteractBaseBlock(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Block block = event.getClickedBlock();
        if (block == null) return;

        UUID golemId = linkedGolems.get(block.getLocation());
        if (golemId == null) return;

        Entity e = Bukkit.getEntity(golemId);
        if (!(e instanceof LivingEntity golem) || golem.isDead()) return;

        Player player = event.getPlayer();
        if (!player.isSneaking()) return;

        event.setCancelled(true);
        String ownerStr = golem.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        if (ownerStr != null && !ownerStr.equals(player.getUniqueId().toString()) && !player.isOp()) {
            player.spigot().sendMessage(ChatMessageType.ACTION_BAR,
                    new TextComponent(ChatColor.RED + "Este gólem pertenece a otro jugador."));
            return;
        }

        openMainMenu(player, golem);
    }

    private void openMainMenu(Player player, LivingEntity golem) {
        Inventory inv = Bukkit.createInventory(null, 27, MAIN_MENU_TITLE);
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        boolean isBerserk = activeBerserkGolems.contains(golem.getUniqueId());

        int diam = pdc.getOrDefault(depDiamondKey, PersistentDataType.INTEGER, 0);
        int eye = pdc.getOrDefault(depEyeKey, PersistentDataType.INTEGER, 0);
        int skull = pdc.getOrDefault(depSkullKey, PersistentDataType.INTEGER, 0);
        int red = pdc.getOrDefault(depRedstoneKey, PersistentDataType.INTEGER, 0);
        boolean ready = (diam >= REQ_DIAMONDS && eye >= REQ_EYES && skull >= REQ_SKULLS && red >= REQ_REDSTONE);

        inv.setItem(11, createItem(Material.NETHER_STAR,
                ChatColor.RED + "" + ChatColor.BOLD + "Modo Berserker",
                isBerserk ? ChatColor.DARK_RED + "Estado: ¡ACTIVO!"
                          : (ready ? ChatColor.GREEN + "Estado: ¡Listo para activar!"
                                   : ChatColor.YELLOW + "Estado: Faltan materiales"),
                ChatColor.GRAY + "Guarda los materiales aquí y",
                ChatColor.GRAY + "actívalo solo cuando quieras."));

        inv.setItem(15, createItem(Material.PLAYER_HEAD,
                ChatColor.GOLD + "" + ChatColor.BOLD + "Blacklist (Cabezas)",
                ChatColor.GRAY + "Clic en las cabezas para añadir o",
                ChatColor.GRAY + "quitar jugadores sin escribir nombres."));

        menuGolem.put(player.getUniqueId(), golem.getUniqueId());
        player.openInventory(inv);
    }

    @EventHandler
    public void onMainMenuClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!event.getView().getTitle().equals(MAIN_MENU_TITLE)) return;
        event.setCancelled(true);

        LivingEntity golem = getMenuGolem(player);
        if (golem == null) return;

        switch (event.getRawSlot()) {
            case 11 -> openBerserkMenu(player, golem);
            case 15 -> openBlacklistMenu(player, golem);
        }
    }

    // =========================================================================
    // 3. SUBMENÚ: DEPÓSITO DE MATERIALES + BOTÓN ACTIVAR MODO BERSERKER
    // =========================================================================

    private void openBerserkMenu(Player player, LivingEntity golem) {
        Inventory inv = Bukkit.createInventory(null, 27, BERSERK_MENU_TITLE);
        PersistentDataContainer pdc = golem.getPersistentDataContainer();

        int diam = pdc.getOrDefault(depDiamondKey, PersistentDataType.INTEGER, 0);
        int eye = pdc.getOrDefault(depEyeKey, PersistentDataType.INTEGER, 0);
        int skull = pdc.getOrDefault(depSkullKey, PersistentDataType.INTEGER, 0);
        int red = pdc.getOrDefault(depRedstoneKey, PersistentDataType.INTEGER, 0);

        inv.setItem(10, createItem(Material.DIAMOND,
                ChatColor.AQUA + "Diamantes: " + diam + " / " + REQ_DIAMONDS,
                ChatColor.GRAY + "Clic para depositar desde tu inventario."));
        inv.setItem(11, createItem(Material.ENDER_EYE,
                ChatColor.DARK_GREEN + "Ojos de Ender: " + eye + " / " + REQ_EYES,
                ChatColor.GRAY + "Clic para depositar desde tu inventario."));
        inv.setItem(12, createItem(Material.WITHER_SKELETON_SKULL,
                ChatColor.DARK_GRAY + "Cabeza Wither: " + skull + " / " + REQ_SKULLS,
                ChatColor.GRAY + "Clic para depositar desde tu inventario."));
        inv.setItem(13, createItem(Material.REDSTONE,
                ChatColor.RED + "Redstone: " + red + " / " + REQ_REDSTONE,
                ChatColor.GRAY + "Clic para depositar desde tu inventario."));

        boolean isActive = activeBerserkGolems.contains(golem.getUniqueId());
        boolean ready = (diam >= REQ_DIAMONDS && eye >= REQ_EYES && skull >= REQ_SKULLS && red >= REQ_REDSTONE);

        if (isActive) {
            inv.setItem(16, createItem(Material.RED_CONCRETE,
                    ChatColor.DARK_RED + "" + ChatColor.BOLD + "MODO BERSERKER ACTIVO",
                    ChatColor.GRAY + "Ya está en combate."));
        } else {
            inv.setItem(16, createItem(
                    ready ? Material.EMERALD_BLOCK : Material.GRAY_CONCRETE,
                    ready ? ChatColor.GREEN + "" + ChatColor.BOLD + "ACTIVAR MODO BERSERKER"
                          : ChatColor.GRAY + "Faltan materiales",
                    ready ? ChatColor.YELLOW + "Clic para activar los 2 minutos!"
                          : ChatColor.DARK_GRAY + "Completa las 4 casillas primero."));
        }

        inv.setItem(22, createItem(Material.ARROW, ChatColor.YELLOW + "Volver al menú"));

        menuGolem.put(player.getUniqueId(), golem.getUniqueId());
        player.openInventory(inv);
    }

    @EventHandler
    public void onBerserkMenuClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!event.getView().getTitle().equals(BERSERK_MENU_TITLE)) return;
        event.setCancelled(true);

        LivingEntity golem = getMenuGolem(player);
        if (golem == null) return;

        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        switch (event.getRawSlot()) {
            case 10 -> depositMaterial(player, pdc, depDiamondKey, Material.DIAMOND, REQ_DIAMONDS);
            case 11 -> depositMaterial(player, pdc, depEyeKey, Material.ENDER_EYE, REQ_EYES);
            case 12 -> depositMaterial(player, pdc, depSkullKey, Material.WITHER_SKELETON_SKULL, REQ_SKULLS);
            case 13 -> depositMaterial(player, pdc, depRedstoneKey, Material.REDSTONE, REQ_REDSTONE);
            case 16 -> {
                if (activeBerserkGolems.contains(golem.getUniqueId())) return;
                int diam = pdc.getOrDefault(depDiamondKey, PersistentDataType.INTEGER, 0);
                int eye = pdc.getOrDefault(depEyeKey, PersistentDataType.INTEGER, 0);
                int skull = pdc.getOrDefault(depSkullKey, PersistentDataType.INTEGER, 0);
                int red = pdc.getOrDefault(depRedstoneKey, PersistentDataType.INTEGER, 0);

                if (diam >= REQ_DIAMONDS && eye >= REQ_EYES && skull >= REQ_SKULLS && red >= REQ_REDSTONE) {
                    pdc.set(depDiamondKey, PersistentDataType.INTEGER, 0);
                    pdc.set(depEyeKey, PersistentDataType.INTEGER, 0);
                    pdc.set(depSkullKey, PersistentDataType.INTEGER, 0);
                    pdc.set(depRedstoneKey, PersistentDataType.INTEGER, 0);
                    player.closeInventory();
                    startBerserkerMode(golem, player);
                    return;
                } else {
                    player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1.0f, 1.0f);
                }
            }
            case 22 -> {
                openMainMenu(player, golem);
                return;
            }
            default -> { return; }
        }
        openBerserkMenu(player, golem);
    }

    private void depositMaterial(Player player, PersistentDataContainer pdc, NamespacedKey key, Material mat, int max) {
        int current = pdc.getOrDefault(key, PersistentDataType.INTEGER, 0);
        int needed = max - current;
        if (needed <= 0) return;

        int taken = 0;
        ItemStack[] contents = player.getInventory().getContents();
        for (int i = 0; i < contents.length && taken < needed; i++) {
            ItemStack item = contents[i];
            if (item == null || item.getType() != mat) continue;
            int take = Math.min(needed - taken, item.getAmount());
            if (item.getAmount() - take <= 0) player.getInventory().setItem(i, null);
            else item.setAmount(item.getAmount() - take);
            taken += take;
        }

        if (taken > 0) {
            pdc.set(key, PersistentDataType.INTEGER, current + taken);
            player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 1.0f, 1.2f);
        }
    }

    // =========================================================================
    // 4. LÓGICA DEL MODO BERSERKER (2 min, rompe bloques, TP 10s, 1h respawn)
    // =========================================================================

    private void startBerserkerMode(LivingEntity golem, Player activator) {
        UUID golemId = golem.getUniqueId();
        EntityType golemType = golem.getType();
        String ownerStr = golem.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        Location spawnLoc = golem.getLocation().clone();

        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        if (pdc.has(blockWorldKey, PersistentDataType.STRING)) {
            World w = Bukkit.getWorld(pdc.get(blockWorldKey, PersistentDataType.STRING));
            if (w != null) {
                spawnLoc = new Location(w,
                        pdc.getOrDefault(blockXKey, PersistentDataType.INTEGER, golem.getLocation().getBlockX()),
                        pdc.getOrDefault(blockYKey, PersistentDataType.INTEGER, golem.getLocation().getBlockY()) + 1,
                        pdc.getOrDefault(blockZKey, PersistentDataType.INTEGER, golem.getLocation().getBlockZ()));
            }
        }
        final Location respawnLoc = spawnLoc.clone();

        activeBerserkGolems.add(golemId);
        pdc.set(berserkActiveKey, PersistentDataType.BYTE, (byte) 1);

        AttributeInstance maxHp = golem.getAttribute(Attribute.MAX_HEALTH);
        if (maxHp != null) {
            maxHp.setBaseValue(250.0);
            golem.setHealth(250.0);
        }
        AttributeInstance dmg = golem.getAttribute(Attribute.ATTACK_DAMAGE);
        if (dmg != null) dmg.setBaseValue(30.0);

        int ticks = (int) (BERSERK_DURATION_SECONDS * 20);
        golem.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, ticks, 1));
        golem.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, ticks, 1));
        golem.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, ticks, 1));
        golem.setCustomName(ChatColor.DARK_RED + "" + ChatColor.BOLD + "BERSERKER");
        golem.setCustomNameVisible(true);

        golem.getWorld().strikeLightningEffect(golem.getLocation());
        activator.sendMessage(ChatColor.RED + "" + ChatColor.BOLD + "[GolemGuard] ¡MODO BERSERKER ACTIVADO por 2 minutos!");

        new BukkitRunnable() {
            long elapsed = 0;

            @Override
            public void run() {
                if (golem.isDead() || !golem.isValid()) {
                    activeBerserkGolems.remove(golemId);
                    schedulePlainRespawn(golemType, respawnLoc, ownerStr);
                    cancel();
                    return;
                }

                elapsed++;

                // Romper bloques frente a él
                Vector dir = golem.getLocation().getDirection().setY(0).normalize();
                for (int y = 0; y <= 2; y++) {
                    Block front = golem.getLocation().clone().add(dir.clone().multiply(1.3)).add(0, y, 0).getBlock();
                    if (!front.getType().isAir() && !UNBREAKABLE_BLOCKS.contains(front.getType()) && front.getType().getHardness() >= 0) {
                        front.breakNaturally();
                    }
                }

                // Teletransportarse cada 10s hacia su objetivo
                if (elapsed % TELEPORT_INTERVAL_SECONDS == 0 && golem instanceof Mob mob && mob.getTarget() != null) {
                    Location targetLoc = mob.getTarget().getLocation().clone();
                    golem.teleport(targetLoc.add(0.5, 0.2, 0.5));
                    golem.getWorld().playSound(targetLoc, Sound.ENTITY_ENDERMAN_TELEPORT, 1.0f, 0.8f);
                    golem.getWorld().spawnParticle(Particle.PORTAL, targetLoc, 15, 0.5, 0.5, 0.5, 0.1);
                }

                // Al finalizar los 2 minutos: rayo, explosión, muerte y 1h de respawn sin mejoras
                if (elapsed >= BERSERK_DURATION_SECONDS) {
                    Location deathLoc = golem.getLocation();
                    activeBerserkGolems.remove(golemId);
                    deathLoc.getWorld().strikeLightningEffect(deathLoc);
                    deathLoc.getWorld().createExplosion(deathLoc, 4.0f, false, false);
                    golem.setHealth(0.0);

                    Bukkit.broadcastMessage(ChatColor.DARK_RED + "[GolemGuard] El gólem Berserker explotó. Reaparecerá en 1 hora sin mejoras.");
                    schedulePlainRespawn(golemType, respawnLoc, ownerStr);
                    cancel();
                }
            }
        }.runTaskTimer(this, 20L, 20L);
    }

    private void schedulePlainRespawn(EntityType type, Location respawnLoc, String ownerStr) {
        new BukkitRunnable() {
            @Override
            public void run() {
                if (respawnLoc.getWorld() == null) return;
                Entity respawned = respawnLoc.getWorld().spawnEntity(respawnLoc, type);
                if (respawned instanceof LivingEntity living) {
                    living.setCustomName(null);
                    living.setCustomNameVisible(false);
                    if (ownerStr != null) {
                        living.getPersistentDataContainer().set(ownerKey, PersistentDataType.STRING, ownerStr);
                    }
                    saveGolemBlockLink(living, respawnLoc.clone().add(0, -1, 0));
                }
                Bukkit.broadcastMessage(ChatColor.GREEN + "[GolemGuard] Un gólem ha reaparecido en su base (sin mejoras).");
            }
        }.runTaskLater(this, RESPAWN_COOLDOWN_SECONDS * 20L);
    }

    // =========================================================================
    // 5. SUBMENÚ: BLACKLIST VISUAL CON CABEZAS DE JUGADORES
    // =========================================================================

    private void openBlacklistMenu(Player player, LivingEntity golem) {
        Inventory inv = Bukkit.createInventory(null, 54, BLACKLIST_MENU_TITLE);
        Set<UUID> blacklist = getBlacklist(golem);

        Set<UUID> toShow = new LinkedHashSet<>(blacklist);
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (!online.getUniqueId().equals(player.getUniqueId())) {
                toShow.add(online.getUniqueId());
            }
        }

        int slot = 0;
        for (UUID targetId : toShow) {
            if (slot >= 45) break;
            OfflinePlayer op = Bukkit.getOfflinePlayer(targetId);
            boolean isBlocked = blacklist.contains(targetId);

            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta meta = (SkullMeta) head.getItemMeta();
            meta.setOwningPlayer(op);
            String name = op.getName() != null ? op.getName() : "Jugador";
            meta.setDisplayName((isBlocked ? ChatColor.RED + "[EN BLACKLIST] " : ChatColor.GREEN + "[PERMITIDO] ") + name);
            meta.setLore(List.of(
                    isBlocked ? ChatColor.GRAY + "Clic para quitar de la blacklist."
                              : ChatColor.GRAY + "Clic para añadir a la blacklist."
            ));
            meta.getPersistentDataContainer().set(headUuidKey, PersistentDataType.STRING, targetId.toString());
            head.setItemMeta(meta);
            inv.setItem(slot++, head);
        }

        inv.setItem(49, createItem(Material.ARROW, ChatColor.YELLOW + "Volver al menú"));

        menuGolem.put(player.getUniqueId(), golem.getUniqueId());
        player.openInventory(inv);
    }

    @EventHandler
    public void onBlacklistMenuClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!event.getView().getTitle().equals(BLACKLIST_MENU_TITLE)) return;
        event.setCancelled(true);

        LivingEntity golem = getMenuGolem(player);
        if (golem == null) return;

        if (event.getRawSlot() == 49) {
            openMainMenu(player, golem);
            return;
        }

        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || clicked.getType() != Material.PLAYER_HEAD || !clicked.hasItemMeta()) return;

        String uuidStr = clicked.getItemMeta().getPersistentDataContainer().get(headUuidKey, PersistentDataType.STRING);
        if (uuidStr == null) return;

        UUID targetId = UUID.fromString(uuidStr);
        Set<UUID> blacklist = getBlacklist(golem);
        if (blacklist.contains(targetId)) {
            blacklist.remove(targetId);
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.8f, 1.4f);
        } else {
            blacklist.add(targetId);
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.8f, 0.8f);
        }
        saveBlacklist(golem, blacklist);
        openBlacklistMenu(player, golem);
    }

    // Bucle para que el gólem ataque a jugadores en su blacklist
    private void startBlacklistTargetLoop() {
        new BukkitRunnable() {
            @Override
            public void run() {
                for (World world : Bukkit.getWorlds()) {
                    for (Entity entity : world.getEntities()) {
                        if (!(entity instanceof Mob golem)) continue;
                        if (!(golem instanceof IronGolem || golem instanceof Snowman)) continue;

                        Set<UUID> blacklist = getBlacklist(golem);
                        if (blacklist.isEmpty()) continue;

                        Player closest = null;
                        double bestDist = 256.0; // 16 bloques
                        for (Player p : world.getPlayers()) {
                            if (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) continue;
                            if (!blacklist.contains(p.getUniqueId())) continue;
                            double d = p.getLocation().distanceSquared(golem.getLocation());
                            if (d < bestDist) {
                                bestDist = d;
                                closest = p;
                            }
                        }
                        if (closest != null) {
                            golem.setTarget(closest);
                        }
                    }
                }
            }
        }.runTaskTimer(this, 40L, 40L);
    }

    // Evitar que el gólem dañe a su propio dueño
    @EventHandler
    public void onFriendlyFire(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        if (!(event.getDamager() instanceof IronGolem || event.getDamager() instanceof Snowman)) return;
        String ownerStr = event.getDamager().getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        if (ownerStr != null && ownerStr.equals(player.getUniqueId().toString())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onGolemDeath(EntityDeathEvent event) {
        UUID id = event.getEntity().getUniqueId();
        activeBerserkGolems.remove(id);
        linkedGolems.values().removeIf(uid -> uid.equals(id));
    }

    // =========================================================================
    // UTILIDADES
    // =========================================================================

    private LivingEntity getMenuGolem(Player player) {
        UUID golemId = menuGolem.get(player.getUniqueId());
        if (golemId == null) return null;
        Entity e = Bukkit.getEntity(golemId);
        return (e instanceof LivingEntity living) ? living : null;
    }

    private Set<UUID> getBlacklist(LivingEntity golem) {
        Set<UUID> set = new LinkedHashSet<>();
        String raw = golem.getPersistentDataContainer().getOrDefault(blacklistKey, PersistentDataType.STRING, "");
        if (!raw.isEmpty()) {
            for (String part : raw.split(",")) {
                try {
                    set.add(UUID.fromString(part));
                } catch (IllegalArgumentException ignored) {}
            }
        }
        return set;
    }

    private void saveBlacklist(LivingEntity golem, Set<UUID> set) {
        String joined = String.join(",", set.stream().map(UUID::toString).toList());
        golem.getPersistentDataContainer().set(blacklistKey, PersistentDataType.STRING, joined);
    }

    private ItemStack createItem(Material mat, String name, String... lore) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        if (lore.length > 0) meta.setLore(Arrays.asList(lore));
        item.setItemMeta(meta);
        return item;
    }
}

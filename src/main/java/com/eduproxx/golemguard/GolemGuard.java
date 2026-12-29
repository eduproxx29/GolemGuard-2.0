package com.eduproxx.golemguard;

import java.util.Iterator;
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
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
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

    private static final String MAIN_MENU_TITLE = ChatColor.DARK_GRAY + "Panel de Control - Gólem";
    private static final String UPGRADE_MENU_TITLE = ChatColor.DARK_AQUA + "Mejoras y Combate";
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

    private NamespacedKey ownerKey, ownerNameKey, blockWorldKey, blockXKey, blockYKey, blockZKey;
    private NamespacedKey followKey, rangeKey, damageKey, healthLevelKey;
    private NamespacedKey berserkActiveKey, hologramTagKey, panelItemKey, panelGolemIdKey;
    private NamespacedKey depDiamondKey, depEyeKey, depSkullKey, depRedstoneKey;
    private NamespacedKey blacklistKey, headUuidKey;

    private final Map<Location, UUID> linkedGolems = new HashMap<>();
    private final Map<UUID, UUID> golemHolograms = new HashMap<>();
    private final Set<UUID> activeBerserkGolems = new HashSet<>();
    private final Map<UUID, UUID> menuGolem = new HashMap<>();
    private final Map<Location, UUID> lastPumpkinPlacer = new HashMap<>();

    @Override
    public void onEnable() {
        ownerKey = new NamespacedKey(this, "golem_owner");
        ownerNameKey = new NamespacedKey(this, "golem_owner_name");
        blockWorldKey = new NamespacedKey(this, "golem_block_world");
        blockXKey = new NamespacedKey(this, "golem_block_x");
        blockYKey = new NamespacedKey(this, "golem_block_y");
        blockZKey = new NamespacedKey(this, "golem_block_z");

        followKey = new NamespacedKey(this, "golem_follow_mode");
        rangeKey = new NamespacedKey(this, "golem_range");
        damageKey = new NamespacedKey(this, "golem_damage");
        healthLevelKey = new NamespacedKey(this, "golem_hp_level");

        berserkActiveKey = new NamespacedKey(this, "golem_berserk_active");
        hologramTagKey = new NamespacedKey(this, "golem_hologram");
        panelItemKey = new NamespacedKey(this, "golem_panel_item");
        panelGolemIdKey = new NamespacedKey(this, "golem_panel_id");

        depDiamondKey = new NamespacedKey(this, "dep_diamond");
        depEyeKey = new NamespacedKey(this, "dep_eye");
        depSkullKey = new NamespacedKey(this, "dep_skull");
        depRedstoneKey = new NamespacedKey(this, "dep_redstone");
        blacklistKey = new NamespacedKey(this, "golem_blacklist_uuids");
        headUuidKey = new NamespacedKey(this, "head_uuid");

        getServer().getPluginManager().registerEvents(this, this);
        restoreGolemLinks();
        startGolemBehaviorLoop();
        getLogger().info("GolemGuard 2.1 activado correctamente.");
    }

    @Override
    public void onDisable() {
        for (World world : Bukkit.getWorlds()) {
            for (TextDisplay td : world.getEntitiesByClass(TextDisplay.class)) {
                if (td.getPersistentDataContainer().has(hologramTagKey, PersistentDataType.BYTE)) {
                    td.remove();
                }
            }
        }
        golemHolograms.clear();
        activeBerserkGolems.clear();
        linkedGolems.clear();
    }

    // =========================================================================
    // 1. VINCULACIÓN AUTOMÁTICA AL CONSTRUIR EL GÓLEM
    // =========================================================================

    @EventHandler
    public void onPumpkinPlace(BlockPlaceEvent event) {
        Material type = event.getBlockPlaced().getType();
        if (type == Material.CARVED_PUMPKIN || type == Material.JACK_O_LANTERN) {
            Location loc = event.getBlockPlaced().getLocation();
            lastPumpkinPlacer.put(loc, event.getPlayer().getUniqueId());
            Bukkit.getScheduler().runTaskLater(this, () -> lastPumpkinPlacer.remove(loc), 10L);
        }
    }

   @EventHandler
    public void onGolemBuild(CreatureSpawnEvent event) {
        if (event.getSpawnReason() != CreatureSpawnEvent.SpawnReason.BUILD_IRONGOLEM
                && event.getSpawnReason() != CreatureSpawnEvent.SpawnReason.BUILD_SNOWMAN) {
            return;
        }
        if (!(event.getEntity() instanceof LivingEntity golem)) return;

        UUID ownerId = null;
        Location foundKey = null;
        Location spawnLoc = golem.getLocation();

        for (Map.Entry<Location, UUID> entry : lastPumpkinPlacer.entrySet()) {
            if (entry.getKey().getWorld().equals(spawnLoc.getWorld())
                    && entry.getKey().distanceSquared(spawnLoc) <= 9.0) {
                ownerId = entry.getValue();
                foundKey = entry.getKey();
                break;
            }
        }
        if (foundKey != null) {
            lastPumpkinPlacer.remove(foundKey);
        }
        if (ownerId == null) return;

        Player owner = Bukkit.getPlayer(ownerId);
        initGolem(golem, ownerId, owner != null ? owner.getName() : "Jugador", spawnLoc.clone().add(0, -1, 0));
        if (owner != null) {
            owner.sendMessage(ChatColor.GREEN + "[GolemGuard] ¡Gólem creado y vinculado a ti! Haz Shift + clic derecho para abrir su Panel de Control.");
            owner.playSound(spawnLoc, Sound.BLOCK_ANVIL_USE, 0.7f, 1.3f);
        }
    }

    private void initGolem(LivingEntity golem, UUID ownerId, String ownerName, Location baseBlock) {
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        pdc.set(ownerKey, PersistentDataType.STRING, ownerId.toString());
        pdc.set(ownerNameKey, PersistentDataType.STRING, ownerName);
        pdc.set(followKey, PersistentDataType.BYTE, (byte) 0); // Empieza en Modo Torreta (quieto)
        pdc.set(rangeKey, PersistentDataType.INTEGER, 12);     // 12 bloques de rango base
        pdc.set(damageKey, PersistentDataType.DOUBLE, golem instanceof IronGolem ? 15.0 : 4.0);
        pdc.set(healthLevelKey, PersistentDataType.INTEGER, 1);
        golem.setRemoveWhenFarAway(false);

        saveGolemBlockLink(golem, baseBlock);
        updateHologram(golem);
    }

    // =========================================================================
    // 2. PERSISTENCIA Y HOLOGRAMA (TextDisplay)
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

                linkedGolems.put(new Location(targetWorld, x, y, z), entity.getUniqueId());
                if (entity instanceof LivingEntity living) {
                    updateHologram(living);
                }
                restored++;
            }
        }
        getLogger().info("Vínculos de gólems restaurados: " + restored);
    }

    private void updateHologram(LivingEntity golem) {
        UUID oldHolo = golemHolograms.remove(golem.getUniqueId());
        if (oldHolo != null) {
            Entity old = Bukkit.getEntity(oldHolo);
            if (old != null) old.remove();
        }
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        String ownerName = pdc.getOrDefault(ownerNameKey, PersistentDataType.STRING, "Desconocido");
        boolean follow = pdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0) == 1;
        int range = pdc.getOrDefault(rangeKey, PersistentDataType.INTEGER, 12);

        String modeLabel = activeBerserkGolems.contains(golem.getUniqueId())
                ? ChatColor.DARK_RED + "BERSERKER"
                : (follow ? ChatColor.GREEN + "Siguiendo" : ChatColor.AQUA + "Torreta (Fijo)");

        Location holoLoc = golem.getLocation().add(0, golem instanceof IronGolem ? 3.1 : 2.3, 0);
        TextDisplay td = (TextDisplay) golem.getWorld().spawnEntity(holoLoc, EntityType.TEXT_DISPLAY);
        td.setText(ChatColor.GOLD + "Dueño: " + ownerName + "\n" + modeLabel + ChatColor.GRAY + " | Rango: " + range);
        td.setBillboard(Display.Billboard.CENTER);
        td.getPersistentDataContainer().set(hologramTagKey, PersistentDataType.BYTE, (byte) 1);
        golemHolograms.put(golem.getUniqueId(), td.getUniqueId());
    }

    // =========================================================================
    // 3. ABRIR PANEL DE CONTROL (Gólem, Bloque o Panel Guardado)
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
        if (!pdc.has(ownerKey, PersistentDataType.STRING)) {
            initGolem(golem, player.getUniqueId(), player.getName(), golem.getLocation().clone().add(0, -1, 0));
            player.sendMessage(ChatColor.GREEN + "[GolemGuard] ¡Gólem vinculado a ti!");
        }

        if (!isOwnerOrOp(player, golem)) {
            player.spigot().sendMessage(ChatMessageType.ACTION_BAR,
                    new TextComponent(ChatColor.RED + "Este gólem pertenece a otro jugador."));
            return;
        }
        openMainMenu(player, golem);
    }

    @EventHandler
    public void onInteractBaseBlockOrPanelItem(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        ItemStack hand = event.getItem();

        // Clic derecho con el ítem "Panel de Control Guardado"
        if ((event.getAction() == Action.RIGHT_CLICK_AIR || event.getAction() == Action.RIGHT_CLICK_BLOCK)
                && hand != null && hand.hasItemMeta()
                && hand.getItemMeta().getPersistentDataContainer().has(panelItemKey, PersistentDataType.BYTE)) {
            event.setCancelled(true);
            String golemIdStr = hand.getItemMeta().getPersistentDataContainer().get(panelGolemIdKey, PersistentDataType.STRING);
            if (golemIdStr == null) return;
            Entity e = Bukkit.getEntity(UUID.fromString(golemIdStr));
            if (e instanceof LivingEntity golem && !golem.isDead()) {
                if (isOwnerOrOp(player, golem)) {
                    openMainMenu(player, golem);
                } else {
                    player.spigot().sendMessage(ChatMessageType.ACTION_BAR,
                            new TextComponent(ChatColor.RED + "No eres el dueño de este gólem."));
                }
            } else {
                player.spigot().sendMessage(ChatMessageType.ACTION_BAR,
                        new TextComponent(ChatColor.RED + "El gólem no está cargado o ha muerto."));
            }
            return;
        }

        // Shift + clic derecho en el bloque base vinculado
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || !player.isSneaking()) return;
        Block block = event.getClickedBlock();
        if (block == null) return;

        UUID golemId = linkedGolems.get(block.getLocation());
        if (golemId == null) return;
        Entity e = Bukkit.getEntity(golemId);
        if (!(e instanceof LivingEntity golem) || golem.isDead()) return;

        event.setCancelled(true);
        if (isOwnerOrOp(player, golem)) {
            openMainMenu(player, golem);
        }
    }

    private void openMainMenu(Player player, LivingEntity golem) {
        Inventory inv = Bukkit.createInventory(null, 27, MAIN_MENU_TITLE);
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        boolean follow = pdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0) == 1;

        inv.setItem(10, createItem(
                follow ? Material.LEAD : Material.IRON_BARS,
                follow ? ChatColor.GREEN + "Modo: SIGUIENDO" : ChatColor.AQUA + "Modo: TORRETA (Quieto)",
                ChatColor.GRAY + "Clic para cambiar entre seguirte",
                ChatColor.GRAY + "o defender esta posición."));

        inv.setItem(12, createItem(Material.ANVIL,
                ChatColor.AQUA + "" + ChatColor.BOLD + "Mejoras y Combate",
                ChatColor.GRAY + "Configura el daño, la vida",
                ChatColor.GRAY + "y el rango de detección."));

        inv.setItem(14, createItem(Material.NETHER_STAR,
                ChatColor.RED + "" + ChatColor.BOLD + "Modo Berserker",
                ChatColor.GRAY + "Deposita los materiales y",
                ChatColor.GRAY + "actívalo cuando quieras."));

        inv.setItem(16, createItem(Material.PLAYER_HEAD,
                ChatColor.GOLD + "" + ChatColor.BOLD + "Blacklist (Cabezas)",
                ChatColor.GRAY + "Añade o quita jugadores",
                ChatColor.GRAY + "haciendo clic en su cabeza."));

        inv.setItem(22, createItem(Material.BOOK,
                ChatColor.YELLOW + "Guardar Panel de Control",
                ChatColor.GRAY + "Recibe un ítem portátil para abrir",
                ChatColor.GRAY + "este panel desde cualquier lugar."));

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
            case 10 -> {
                PersistentDataContainer pdc = golem.getPersistentDataContainer();
                byte next = (byte) (pdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0) == 1 ? 0 : 1);
                pdc.set(followKey, PersistentDataType.BYTE, next);
                updateHologram(golem);
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, next == 1 ? 1.3f : 0.8f);
                openMainMenu(player, golem);
            }
            case 12 -> openUpgradeMenu(player, golem);
            case 14 -> openBerserkMenu(player, golem);
            case 16 -> openBlacklistMenu(player, golem);
            case 22 -> {
                giveSavedPanelItem(player, golem);
                player.closeInventory();
            }
        }
    }

    private void giveSavedPanelItem(Player player, LivingEntity golem) {
        String ownerName = golem.getPersistentDataContainer().getOrDefault(ownerNameKey, PersistentDataType.STRING, player.getName());
        ItemStack panel = createItem(Material.CLOCK,
                ChatColor.GOLD + "" + ChatColor.BOLD + "Panel de Gólem (" + ownerName + ")",
                ChatColor.GRAY + "Clic derecho para abrir el panel",
                ChatColor.GRAY + "de control de este gólem.");
        ItemMeta meta = panel.getItemMeta();
        meta.getPersistentDataContainer().set(panelItemKey, PersistentDataType.BYTE, (byte) 1);
        meta.getPersistentDataContainer().set(panelGolemIdKey, PersistentDataType.STRING, golem.getUniqueId().toString());
        panel.setItemMeta(meta);

        player.getInventory().addItem(panel).values()
                .forEach(left -> player.getWorld().dropItemNaturally(player.getLocation(), left));
        player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 1.0f, 1.2f);
        player.sendMessage(ChatColor.GREEN + "[GolemGuard] ¡Panel de control guardado en tu inventario!");
    }

    // =========================================================================
    // 4. SUBMENÚ: MEJORAS (RANGO, DAÑO Y VIDA)
    // =========================================================================

    private void openUpgradeMenu(Player player, LivingEntity golem) {
        Inventory inv = Bukkit.createInventory(null, 27, UPGRADE_MENU_TITLE);
        PersistentDataContainer pdc = golem.getPersistentDataContainer();

        int range = pdc.getOrDefault(rangeKey, PersistentDataType.INTEGER, 12);
        double dmg = pdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, golem instanceof IronGolem ? 15.0 : 4.0);
        int hpLvl = pdc.getOrDefault(healthLevelKey, PersistentDataType.INTEGER, 1);

        inv.setItem(10, createItem(Material.SPYGLASS,
                ChatColor.AQUA + "Rango de detección: " + range + " bloques",
                ChatColor.GRAY + "Clic izq.: +2 bloques (máx. 24)",
                ChatColor.GRAY + "Clic der.: -2 bloques (mín. 6)"));

        inv.setItem(13, createItem(Material.IRON_SWORD,
                ChatColor.RED + "Daño base: " + String.format("%.1f", dmg),
                ChatColor.GRAY + "Clic izq.: +2 de daño (1 Lingote de Hierro)",
                ChatColor.GRAY + "Clic der.: -2 de daño (gratis)"));

        inv.setItem(16, createItem(Material.GOLDEN_APPLE,
                ChatColor.GREEN + "Nivel de Vida: " + hpLvl,
                ChatColor.GRAY + "Clic: +20 HP máx. (2 Lingotes de Hierro)"));

        inv.setItem(22, createItem(Material.ARROW, ChatColor.YELLOW + "Volver al panel"));

        menuGolem.put(player.getUniqueId(), golem.getUniqueId());
        player.openInventory(inv);
    }

    @EventHandler
    public void onUpgradeMenuClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!event.getView().getTitle().equals(UPGRADE_MENU_TITLE)) return;
        event.setCancelled(true);

        LivingEntity golem = getMenuGolem(player);
        if (golem == null) return;
        PersistentDataContainer pdc = golem.getPersistentDataContainer();

        switch (event.getRawSlot()) {
            case 10 -> {
                int range = pdc.getOrDefault(rangeKey, PersistentDataType.INTEGER, 12);
                if (event.isRightClick()) range = Math.max(6, range - 2);
                else range = Math.min(24, range + 2);
                pdc.set(rangeKey, PersistentDataType.INTEGER, range);
                updateHologram(golem);
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.2f);
            }
            case 13 -> {
                double dmg = pdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, golem instanceof IronGolem ? 15.0 : 4.0);
                if (event.isRightClick()) {
                    dmg = Math.max(2.0, dmg - 2.0);
                } else {
                    if (player.getGameMode() != GameMode.CREATIVE && !consumeItem(player, Material.IRON_INGOT, 1)) {
                        player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1.0f, 1.0f);
                        return;
                    }
                    dmg = Math.min(40.0, dmg + 2.0);
                }
                pdc.set(damageKey, PersistentDataType.DOUBLE, dmg);
                AttributeInstance attr = golem.getAttribute(Attribute.ATTACK_DAMAGE);
                if (attr != null) attr.setBaseValue(dmg);
                player.playSound(player.getLocation(), Sound.BLOCK_ANVIL_USE, 0.6f, 1.4f);
            }
            case 16 -> {
                if (player.getGameMode() != GameMode.CREATIVE && !consumeItem(player, Material.IRON_INGOT, 2)) {
                    player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1.0f, 1.0f);
                    return;
                }
                int hpLvl = pdc.getOrDefault(healthLevelKey, PersistentDataType.INTEGER, 1) + 1;
                pdc.set(healthLevelKey, PersistentDataType.INTEGER, hpLvl);
                AttributeInstance maxHp = golem.getAttribute(Attribute.MAX_HEALTH);
                if (maxHp != null) {
                    maxHp.setBaseValue(maxHp.getBaseValue() + 20.0);
                    golem.setHealth(maxHp.getBaseValue());
                }
                player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.5f);
            }
            case 22 -> {
                openMainMenu(player, golem);
                return;
            }
            default -> { return; }
        }
        openUpgradeMenu(player, golem);
    }

    // =========================================================================
    // 5. SUBMENÚ: DEPÓSITO Y ACTIVACIÓN DEL MODO BERSERKER
    // =========================================================================

    private void openBerserkMenu(Player player, LivingEntity golem) {
        Inventory inv = Bukkit.createInventory(null, 27, BERSERK_MENU_TITLE);
        PersistentDataContainer pdc = golem.getPersistentDataContainer();

        int diam = pdc.getOrDefault(depDiamondKey, PersistentDataType.INTEGER, 0);
        int eye = pdc.getOrDefault(depEyeKey, PersistentDataType.INTEGER, 0);
        int skull = pdc.getOrDefault(depSkullKey, PersistentDataType.INTEGER, 0);
        int red = pdc.getOrDefault(depRedstoneKey, PersistentDataType.INTEGER, 0);

        inv.setItem(10, createItem(Material.DIAMOND, ChatColor.AQUA + "Diamantes: " + diam + " / " + REQ_DIAMONDS,
                ChatColor.GRAY + "Clic para depositar."));
        inv.setItem(11, createItem(Material.ENDER_EYE, ChatColor.DARK_GREEN + "Ojos de Ender: " + eye + " / " + REQ_EYES,
                ChatColor.GRAY + "Clic para depositar."));
        inv.setItem(12, createItem(Material.WITHER_SKELETON_SKULL, ChatColor.DARK_GRAY + "Cabeza Wither: " + skull + " / " + REQ_SKULLS,
                ChatColor.GRAY + "Clic para depositar."));
        inv.setItem(13, createItem(Material.REDSTONE, ChatColor.RED + "Redstone: " + red + " / " + REQ_REDSTONE,
                ChatColor.GRAY + "Clic para depositar."));

        boolean isActive = activeBerserkGolems.contains(golem.getUniqueId());
        boolean ready = (diam >= REQ_DIAMONDS && eye >= REQ_EYES && skull >= REQ_SKULLS && red >= REQ_REDSTONE);

        if (isActive) {
            inv.setItem(16, createItem(Material.RED_CONCRETE, ChatColor.DARK_RED + "" + ChatColor.BOLD + "BERSERKER ACTIVO"));
        } else {
            inv.setItem(16, createItem(ready ? Material.EMERALD_BLOCK : Material.GRAY_CONCRETE,
                    ready ? ChatColor.GREEN + "" + ChatColor.BOLD + "ACTIVAR MODO BERSERKER" : ChatColor.GRAY + "Faltan materiales",
                    ready ? ChatColor.YELLOW + "Clic para activar los 2 minutos!" : ChatColor.DARK_GRAY + "Completa las 4 casillas."));
        }
        inv.setItem(22, createItem(Material.ARROW, ChatColor.YELLOW + "Volver al panel"));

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

    private void startBerserkerMode(LivingEntity golem, Player activator) {
        UUID golemId = golem.getUniqueId();
        EntityType golemType = golem.getType();
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        String ownerStr = pdc.get(ownerKey, PersistentDataType.STRING);
        String ownerName = pdc.getOrDefault(ownerNameKey, PersistentDataType.STRING, activator.getName());
        Location spawnLoc = golem.getLocation().clone();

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
        updateHologram(golem);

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

        golem.getWorld().strikeLightningEffect(golem.getLocation());
        activator.sendMessage(ChatColor.RED + "" + ChatColor.BOLD + "[GolemGuard] ¡MODO BERSERKER ACTIVADO por 2 minutos!");

        new BukkitRunnable() {
            long elapsed = 0;

            @Override
            public void run() {
                if (golem.isDead() || !golem.isValid()) {
                    activeBerserkGolems.remove(golemId);
                    schedulePlainRespawn(golemType, respawnLoc, ownerStr, ownerName);
                    cancel();
                    return;
                }
                elapsed++;

                Vector dir = golem.getLocation().getDirection().setY(0).normalize();
                for (int y = 0; y <= 2; y++) {
                    Block front = golem.getLocation().clone().add(dir.clone().multiply(1.3)).add(0, y, 0).getBlock();
                    if (!front.getType().isAir() && !UNBREAKABLE_BLOCKS.contains(front.getType()) && front.getType().getHardness() >= 0) {
                        front.breakNaturally();
                    }
                }

                if (elapsed % TELEPORT_INTERVAL_SECONDS == 0 && golem instanceof Mob mob && mob.getTarget() != null) {
                    Location targetLoc = mob.getTarget().getLocation().clone();
                    golem.teleport(targetLoc.add(0.5, 0.2, 0.5));
                    golem.getWorld().playSound(targetLoc, Sound.ENTITY_ENDERMAN_TELEPORT, 1.0f, 0.8f);
                }

                if (elapsed >= BERSERK_DURATION_SECONDS) {
                    Location deathLoc = golem.getLocation();
                    activeBerserkGolems.remove(golemId);
                    deathLoc.getWorld().strikeLightningEffect(deathLoc);
                    deathLoc.getWorld().createExplosion(deathLoc, 4.0f, false, false);
                    golem.setHealth(0.0);

                    Bukkit.broadcastMessage(ChatColor.DARK_RED + "[GolemGuard] El gólem Berserker explotó. Reaparecerá en 1 hora sin mejoras.");
                    schedulePlainRespawn(golemType, respawnLoc, ownerStr, ownerName);
                    cancel();
                }
            }
        }.runTaskTimer(this, 20L, 20L);
    }

    private void schedulePlainRespawn(EntityType type, Location respawnLoc, String ownerStr, String ownerName) {
        new BukkitRunnable() {
            @Override
            public void run() {
                if (respawnLoc.getWorld() == null) return;
                Entity respawned = respawnLoc.getWorld().spawnEntity(respawnLoc, type);
                if (respawned instanceof LivingEntity living && ownerStr != null) {
                    initGolem(living, UUID.fromString(ownerStr), ownerName, respawnLoc.clone().add(0, -1, 0));
                }
                Bukkit.broadcastMessage(ChatColor.GREEN + "[GolemGuard] Un gólem ha reaparecido en su base (sin mejoras).");
            }
        }.runTaskLater(this, RESPAWN_COOLDOWN_SECONDS * 20L);
    }

    // =========================================================================
    // 6. SUBMENÚ: BLACKLIST VISUAL CON CABEZAS DE JUGADORES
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
            meta.setLore(List.of(isBlocked ? ChatColor.GRAY + "Clic para quitar." : ChatColor.GRAY + "Clic para añadir."));
            meta.getPersistentDataContainer().set(headUuidKey, PersistentDataType.STRING, targetId.toString());
            head.setItemMeta(meta);
            inv.setItem(slot++, head);
        }

        inv.setItem(49, createItem(Material.ARROW, ChatColor.YELLOW + "Volver al panel"));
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

    // =========================================================================
    // 7. BUCLE DE COMPORTAMIENTO (Seguir / Torreta, Rango, Blacklist, Holograma)
    // =========================================================================

    private void startGolemBehaviorLoop() {
        new BukkitRunnable() {
            @Override
            public void run() {
                for (World world : Bukkit.getWorlds()) {
                    for (Entity entity : world.getEntities()) {
                        if (!(entity instanceof Mob golem)) continue;
                        if (!(golem instanceof IronGolem || golem instanceof Snowman)) continue;
                        PersistentDataContainer pdc = golem.getPersistentDataContainer();
                        if (!pdc.has(ownerKey, PersistentDataType.STRING)) continue;

                        // Mantener holograma sobre la cabeza del gólem
                        UUID holoId = golemHolograms.get(golem.getUniqueId());
                        if (holoId != null) {
                            Entity holo = Bukkit.getEntity(holoId);
                            if (holo != null) {
                                holo.teleport(golem.getLocation().add(0, golem instanceof IronGolem ? 3.1 : 2.3, 0));
                            }
                        }

                        // Modo Seguir al dueño
                        boolean follow = pdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0) == 1;
                        if (follow && !activeBerserkGolems.contains(golem.getUniqueId())) {
                            Player owner = Bukkit.getPlayer(UUID.fromString(pdc.get(ownerKey, PersistentDataType.STRING)));
                            if (owner != null && owner.getWorld().equals(world)) {
                                double distSq = golem.getLocation().distanceSquared(owner.getLocation());
                                if (distSq > 225) {
                                    golem.teleport(owner.getLocation().add(1, 0.1, 1));
                                } else if (distSq > 25 && golem.getTarget() == null) {
                                    golem.getPathfinder().moveTo(owner.getLocation(), 1.15);
                                }
                            }
                        }

                        // Detección por rango (Blacklist o monstruos hostiles)
                        int range = pdc.getOrDefault(rangeKey, PersistentDataType.INTEGER, 12);
                        double rangeSq = range * range;
                        Set<UUID> blacklist = getBlacklist(golem);

                        LivingEntity target = null;
                        double bestDist = rangeSq;

                        if (!blacklist.isEmpty()) {
                            for (Player p : world.getPlayers()) {
                                if (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) continue;
                                if (!blacklist.contains(p.getUniqueId())) continue;
                                double d = p.getLocation().distanceSquared(golem.getLocation());
                                if (d < bestDist) {
                                    bestDist = d;
                                    target = p;
                                }
                            }
                        }
                        if (target == null) {
                            for (Entity near : golem.getNearbyEntities(range, 6, range)) {
                                if (near instanceof Monster m && !m.isDead()) {
                                    double d = m.getLocation().distanceSquared(golem.getLocation());
                                    if (d < bestDist) {
                                        bestDist = d;
                                        target = m;
                                    }
                                }
                            }
                        }
                        if (target != null) {
                            golem.setTarget(target);
                        }
                    }
                }
            }
        }.runTaskTimer(this, 20L, 20L);
    }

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
        UUID holoId = golemHolograms.remove(id);
        if (holoId != null) {
            Entity holo = Bukkit.getEntity(holoId);
            if (holo != null) holo.remove();
        }
    }

    // =========================================================================
    // UTILIDADES
    // =========================================================================

    private boolean isOwnerOrOp(Player player, LivingEntity golem) {
        String ownerStr = golem.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        return ownerStr == null || ownerStr.equals(player.getUniqueId().toString()) || player.isOp();
    }

    private LivingEntity getMenuGolem(Player player) {
        UUID golemId = menuGolem.get(player.getUniqueId());
        if (golemId == null) return null;
        Entity e = Bukkit.getEntity(golemId);
        return (e instanceof LivingEntity living) ? living : null;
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

    private boolean consumeItem(Player player, Material mat, int amount) {
        int total = 0;
        for (ItemStack i : player.getInventory().getContents()) {
            if (i != null && i.getType() == mat) total += i.getAmount();
        }
        if (total < amount) return false;

        int remaining = amount;
        ItemStack[] contents = player.getInventory().getContents();
        for (int i = 0; i < contents.length && remaining > 0; i++) {
            ItemStack item = contents[i];
            if (item == null || item.getType() != mat) continue;
            int take = Math.min(remaining, item.getAmount());
            if (item.getAmount() - take <= 0) player.getInventory().setItem(i, null);
            else item.setAmount(item.getAmount() - take);
            remaining -= take;
        }
        return true;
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

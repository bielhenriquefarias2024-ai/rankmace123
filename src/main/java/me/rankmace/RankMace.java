package me.rankmace;

import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.*;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

public final class RankMace extends JavaPlugin implements Listener {
    private static final int TOPS = 10, MACAS = 4;
    private static final UUID VAZIO = new UUID(0, 0); // posicao sem dono
    private final List<UUID> ranking = new CopyOnWriteArrayList<>();
    private final Map<UUID, Long> cooldown = new HashMap<>();
    private final Set<UUID> pulou = new HashSet<>();
    private final Set<UUID> semQueda = new HashSet<>(); // fez pulo duplo e ainda nao pousou
    private final Set<UUID> segurandoPulo = new HashSet<>();
    private NamespacedKey chaveMaca, chaveVida;
    private File arquivo;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        chaveMaca = new NamespacedKey(this, "maca");
        chaveVida = new NamespacedKey(this, "vida");
        arquivo = new File(getDataFolder(), "ranking.yml");
        for (String id : YamlConfiguration.loadConfiguration(arquivo).getStringList("ranking"))
            ranking.add(UUID.fromString(id));
        while (ranking.size() < TOPS) ranking.add(VAZIO);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, () -> Bukkit.getOnlinePlayers().forEach(this::sincronizar), 20L, 20L);
        // libera o pulo duplo de novo quando o jogador pisa no chao
        getServer().getScheduler().runTaskTimer(this, () -> {
            pulou.removeIf(this::pousou);
            semQueda.removeIf(this::pousou);
        }, 2L, 2L);
    }

    private boolean pousou(UUID id) {
        Player p = Bukkit.getPlayer(id);
        return p == null || p.isOnGround() || p.isInWater();
    }

    /* ---------- ranking ---------- */

    private int posicao(UUID id) { return ranking.indexOf(id) + 1; } // 0 = fora do top

    private void salvar() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("ranking", ranking.stream().map(UUID::toString).toList());
        try { y.save(arquivo); } catch (IOException e) { getLogger().severe("Erro ao salvar ranking: " + e.getMessage()); }
    }

    private void atualizarTodos() {
        salvar();
        Bukkit.getOnlinePlayers().forEach(this::sincronizar);
    }

    private Component prefixo(UUID id) {
        int pos = posicao(id);
        if (pos == 0) return Component.empty();
        NamedTextColor cor = pos == 1 ? NamedTextColor.GOLD : pos <= MACAS ? NamedTextColor.AQUA : NamedTextColor.GRAY;
        return Component.text("[Top " + pos + "] ", cor);
    }

    /** Aplica vida, nome no tab e maca conforme a posicao. */
    private void sincronizar(Player p) {
        if (!p.isOnline() || p.isDead()) return;
        int pos = posicao(p.getUniqueId());

        AttributeInstance vida = p.getAttribute(Attribute.MAX_HEALTH);
        double extra = pos == 0 ? 0 : (TOPS - pos) * getConfig().getDouble("coracoes-por-posicao", 1) * 2;
        AttributeModifier atual = vida.getModifier(chaveVida);
        if ((atual == null ? 0 : atual.getAmount()) != extra) {
            vida.removeModifier(chaveVida);
            if (extra > 0) vida.addModifier(new AttributeModifier(chaveVida, extra,
                    AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY));
            if (p.getHealth() > vida.getValue()) p.setHealth(vida.getValue());
        }

        p.playerListName(prefixo(p.getUniqueId()).append(Component.text(p.getName(), NamedTextColor.WHITE)));

        int direito = pos >= 1 && pos <= MACAS ? pos : 0;
        boolean tem = limpar(p.getInventory(), direito, false);
        Inventory grade = p.getOpenInventory().getTopInventory();
        if (grade.getType() == InventoryType.CRAFTING) tem = limpar(grade, direito, tem);
        ItemStack cursor = p.getItemOnCursor();
        if (deveApagar(cursor, direito, tem)) p.setItemOnCursor(null);
        else if (tipo(cursor) != 0) tem = true;

        if (direito != 0 && !tem) entregar(p, direito);
    }

    private boolean limpar(Inventory inv, int direito, boolean tem) {
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack item = inv.getItem(i);
            if (deveApagar(item, direito, tem)) inv.setItem(i, null);
            else if (tipo(item) != 0) tem = true;
        }
        return tem;
    }

    private boolean deveApagar(ItemStack item, int direito, boolean jaTem) {
        if (item == null || item.getType() != Material.MACE) return false;
        int t = tipo(item);
        if (t == 0) return getConfig().getBoolean("apagar-outras-macas", true);
        return t != direito || jaTem;
    }

    /* ---------- macas ---------- */

    private int tipo(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return 0;
        return item.getItemMeta().getPersistentDataContainer().getOrDefault(chaveMaca, PersistentDataType.INTEGER, 0);
    }

    private boolean especial(ItemStack item) { return tipo(item) != 0; }

    private void entregar(Player p, int pos) {
        ItemStack item = new ItemStack(Material.MACE);
        ItemMeta m = item.getItemMeta();
        m.displayName(Component.text("Maça do Top " + pos, pos == 1 ? NamedTextColor.GOLD : NamedTextColor.AQUA)
                .decoration(TextDecoration.ITALIC, false));
        m.lore(List.of(Component.text("Clique direito: dash", NamedTextColor.GRAY),
                Component.text("Espaço no ar: pulo duplo", NamedTextColor.GRAY)));
        m.setUnbreakable(true);
        m.getPersistentDataContainer().set(chaveMaca, PersistentDataType.INTEGER, pos);
        item.setItemMeta(m);

        PlayerInventory inv = p.getInventory();
        if (inv.firstEmpty() == -1) { // inventario cheio: derruba o item do ultimo slot
            p.getWorld().dropItemNaturally(p.getLocation(), inv.getItem(8));
            inv.setItem(8, item);
        } else {
            inv.addItem(item);
        }
    }

    private void impulso(Player p, Vector v) {
        p.setVelocity(v);
        p.setFallDistance(0);
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_BAT_TAKEOFF, 1f, 1.2f);
    }

    @EventHandler
    public void dash(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || !especial(e.getItem())) return;
        Player p = e.getPlayer();
        if (e.getAction() == Action.RIGHT_CLICK_BLOCK) {
            Material bloco = e.getClickedBlock().getType();
            if (bloco == Material.DECORATED_POT || bloco.name().endsWith("_SHELF")) {
                e.setCancelled(true); // nao deixa guardar a maca no bloco
                return;
            }
            if (bloco.isInteractable() && !p.isSneaking()) return;
        } else if (e.getAction() != Action.RIGHT_CLICK_AIR) return;

        long agora = System.currentTimeMillis();
        long resta = cooldown.getOrDefault(p.getUniqueId(), 0L) - agora;
        if (resta > 0) {
            p.sendActionBar(Component.text("Dash em " + (resta / 1000 + 1) + "s", NamedTextColor.RED));
            return;
        }
        cooldown.put(p.getUniqueId(), agora + getConfig().getLong("dash.cooldown-segundos", 5) * 1000);
        Vector v = p.getLocation().getDirection().multiply(getConfig().getDouble("dash.forca", 1.6));
        v.setY(Math.max(-0.5, Math.min(v.getY(), 0.8)) + 0.2);
        impulso(p, v);
    }

    @EventHandler
    public void puloDuplo(PlayerInputEvent e) {
        Player p = e.getPlayer();
        UUID id = p.getUniqueId();
        if (!e.getInput().isJump()) { segurandoPulo.remove(id); return; }
        if (!segurandoPulo.add(id)) return; // so conta um novo aperto
        if (p.isOnGround() || p.isFlying() || p.isGliding() || p.isInWater() || p.isClimbing()
                || p.isInsideVehicle() || !especial(p.getInventory().getItemInMainHand()) || !pulou.add(id)) return;
        Vector v = p.getVelocity();
        int top = tipo(p.getInventory().getItemInMainHand()); // 4 = menor pulo, 1 = maior
        v.setY(getConfig().getDouble("pulo-duplo.top" + top, 0.7 + (MACAS - top) * 0.15));
        semQueda.add(id);
        v.add(p.getLocation().getDirection().setY(0).multiply(0.3));
        impulso(p, v);
    }

    @EventHandler(ignoreCancelled = true)
    public void queda(EntityDamageEvent e) {
        if (e.getCause() == EntityDamageEvent.DamageCause.FALL && semQueda.remove(e.getEntity().getUniqueId()))
            e.setCancelled(true);
    }

    /* ---------- protecao: as macas nao saem do dono ---------- */

    @EventHandler public void dropar(PlayerDropItemEvent e) {
        if (especial(e.getItemDrop().getItemStack())) e.setCancelled(true);
    }

    @EventHandler public void clicar(InventoryClickEvent e) {
        ItemStack atual = e.getCurrentItem(), cursor = e.getCursor();
        ItemStack tecla = null;
        if (e.getHotbarButton() >= 0) tecla = e.getWhoClicked().getInventory().getItem(e.getHotbarButton());
        if (e.getClick() == ClickType.SWAP_OFFHAND) tecla = e.getWhoClicked().getInventory().getItemInOffHand();
        if (!especial(atual) && !especial(cursor) && !especial(tecla)) return;
        boolean outraTela = e.getView().getTopInventory().getType() != InventoryType.CRAFTING;
        boolean bundle = (atual != null && atual.getType().name().endsWith("BUNDLE"))
                || (cursor != null && cursor.getType().name().endsWith("BUNDLE"));
        if (outraTela || bundle || e.getSlotType() == InventoryType.SlotType.CRAFTING
                || e.getSlotType() == InventoryType.SlotType.OUTSIDE) e.setCancelled(true);
    }

    @EventHandler public void arrastar(InventoryDragEvent e) {
        if (!especial(e.getOldCursor())) return;
        boolean outraTela = e.getView().getTopInventory().getType() != InventoryType.CRAFTING;
        if (outraTela || e.getRawSlots().stream().anyMatch(s -> s < 5)) e.setCancelled(true);
    }

    @EventHandler public void moldura(PlayerInteractEntityEvent e) {
        if (!(e.getRightClicked() instanceof ItemFrame || e.getRightClicked() instanceof Allay)) return;
        if (especial(e.getPlayer().getInventory().getItem(e.getHand()))) e.setCancelled(true);
    }

    @EventHandler public void suporte(PlayerArmorStandManipulateEvent e) {
        if (especial(e.getPlayerItem())) e.setCancelled(true);
    }

    @EventHandler public void craft(PrepareItemCraftEvent e) {
        ItemStack r = e.getInventory().getResult();
        if (r != null && r.getType() == Material.MACE) e.getInventory().setResult(null);
    }

    @EventHandler public void crafter(CrafterCraftEvent e) {
        if (e.getResult().getType() == Material.MACE) e.setCancelled(true);
    }

    /* ---------- jogadores ---------- */

    @EventHandler public void entrar(PlayerJoinEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        if (posicao(id) == 0) {
            List<Integer> livres = new ArrayList<>();
            for (int i = 0; i < TOPS; i++) if (ranking.get(i).equals(VAZIO)) livres.add(i);
            if (!livres.isEmpty()) { // sorteia uma das posicoes livres
                int i = livres.get(new Random().nextInt(livres.size()));
                ranking.set(i, id);
                salvar();
                e.getPlayer().sendMessage(Component.text("Você sorteou o Top " + (i + 1) + "!", NamedTextColor.GOLD));
            }
        }
        sincronizar(e.getPlayer());
    }

    @EventHandler public void sair(PlayerQuitEvent e) {
        segurandoPulo.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void morrer(PlayerDeathEvent e) {
        e.getDrops().removeIf(this::especial);
        Player vitima = e.getEntity(), matador = vitima.getKiller();
        if (matador == null || matador.equals(vitima)) return;
        int pv = posicao(vitima.getUniqueId()), pm = posicao(matador.getUniqueId());
        if (pv == 0 || (pm != 0 && pm < pv)) return; // so sobe quem mata alguem acima
        ranking.set(pv - 1, matador.getUniqueId());
        if (pm != 0) ranking.set(pm - 1, vitima.getUniqueId());
        Bukkit.broadcast(Component.text(matador.getName() + " matou " + vitima.getName()
                + " e agora é o Top " + pv + "!", NamedTextColor.GOLD));
        atualizarTodos();
    }

    @EventHandler public void renascer(PlayerRespawnEvent e) {
        getServer().getScheduler().runTask(this, () -> sincronizar(e.getPlayer()));
    }

    @EventHandler public void chat(AsyncChatEvent e) {
        e.renderer(ChatRenderer.viewerUnaware((p, nome, msg) -> prefixo(p.getUniqueId())
                .append(nome).append(Component.text(": ")).append(msg)));
    }

    /* ---------- comandos ---------- */

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] args) {
        switch (cmd.getName()) {
            case "rank" -> {
                if (!(s instanceof Player p)) return true;
                int pos = posicao(p.getUniqueId());
                s.sendMessage(pos == 0 ? "Você está fora do Top 10." : "Você é o Top " + pos + ".");
            }
            case "top" -> {
                for (int i = 0; i < ranking.size(); i++)
                    s.sendMessage("Top " + (i + 1) + ": " + (ranking.get(i).equals(VAZIO)
                            ? "vago" : Bukkit.getOfflinePlayer(ranking.get(i)).getName()));
            }
            case "rankadmin" -> {
                if (args.length < 2) return false;
                Player alvo = Bukkit.getPlayerExact(args[1]);
                if (alvo == null) { s.sendMessage("Jogador precisa estar online."); return true; }
                UUID id = alvo.getUniqueId();
                if (args[0].equalsIgnoreCase("remover")) {
                    if (posicao(id) != 0) ranking.set(posicao(id) - 1, VAZIO);
                } else if (args[0].equalsIgnoreCase("set") && args.length == 3) {
                    int pos;
                    try { pos = Integer.parseInt(args[2]); } catch (NumberFormatException ex) { return false; }
                    if (pos < 1 || pos > TOPS) return false;
                    int antiga = posicao(id);
                    UUID dono = ranking.get(pos - 1);
                    ranking.set(pos - 1, id);
                    if (antiga != 0 && antiga != pos) ranking.set(antiga - 1, dono); // troca os dois
                    s.sendMessage(alvo.getName() + " agora é o Top " + posicao(id) + ".");
                } else return false;
                atualizarTodos();
            }
            default -> { return false; }
        }
        return true;
    }
}

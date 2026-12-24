package fun.cuzzilla.smp.polish;

import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Chest shops, the core (worker A; docs/CHEST-SHOPS-PLAN.md): registry, files, the transaction, recovery, protection.
 * SKELETON: the API compiles and answers; the transaction lands in the next commits.
 */
final class Shops implements ShopsApi, Listener {
    private final SmpPolish plugin;
    private final List<Consumer<ShopChange>> listeners = new ArrayList<>();
    private Opener opener = (p, s) -> {};
    private SetupStarter starter = (p, b) -> {};

    Shops(SmpPolish plugin) {
        this.plugin = plugin;
    }

    @Override public ShopView at(Block b) { return null; }
    @Override public ShopView view(String shopId) { return null; }
    @Override public List<ShopView> all() { return List.of(); }
    @Override public List<ShopView> of(UUID owner) { return List.of(); }
    @Override public long issueNonce(Player p, String shopId) { return 0; }
    @Override public Result run(Player p, Request r) { return Result.refused("shop-frozen"); }
    @Override public void onChange(Consumer<ShopChange> l) { listeners.add(l); }
    @Override public void setOpener(Opener o) { opener = o; }
    @Override public void setSetupStarter(SetupStarter s) { starter = s; }
    @Override public Result canSetUp(Player p, Block b) { return Result.refused("shop-frozen"); }
    @Override public ItemStack shopSignItem() { return new ItemStack(org.bukkit.Material.OAK_SIGN); }
    @Override public boolean isShopSign(ItemStack s) { return false; }
    @Override public long maxFor(Player p, ShopView shop) { return 0; }
    @Override public boolean isBody(Block b) { return false; }
}

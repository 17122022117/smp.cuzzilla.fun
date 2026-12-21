package fun.cuzzilla.smp.polish;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;

/** smp.cuzzilla.fun colour tokens (same as the teaser site, docs/BRANDING.md). */
final class Brand {
    static final TextColor GLOW = TextColor.color(0x8fd19e);
    static final TextColor DOOM = TextColor.color(0x4f7a52);
    static final TextColor IRON = TextColor.color(0x9aa3a8);
    static final TextColor TEXT = TextColor.color(0xe9ecef);
    static final TextColor EMBER = TextColor.color(0xc8a24a);
    static final TextColor BLOOD = TextColor.color(0xc0504d);
    // Lucky block rarity tiers (owner 2026-12-21, "like CS2 cases"): the one place off the palette, only on tier labels
    // (<tier-...> tags; docs/BRANDING.md). A trap is brand blood.
    static final TextColor TIER_COMMON = TextColor.color(0xb0c3d9);
    static final TextColor TIER_UNCOMMON = TextColor.color(0x4b69ff);
    static final TextColor TIER_RARE = TextColor.color(0x8847ff);
    static final TextColor TIER_EPIC = TextColor.color(0xd32ce6);
    static final TextColor TIER_JACKPOT = TextColor.color(0xffd700);

    static Component tag() {
        return Component.text("[SMP]", GLOW);
    }

    private Brand() {}
}

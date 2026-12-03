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

    static Component tag() {
        return Component.text("[SMP]", GLOW);
    }

    private Brand() {}
}

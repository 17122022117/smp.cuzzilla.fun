package fun.cuzzilla.smp.polish.core;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * What an item looks like, and nothing else: the only thing about an item the floating menu (LiveNet) ever sends to another
 * player. A whitelist by construction: a name, lore, a book's text, a bundle's contents, enchantments or anything a plugin
 * keeps on an item have no field here, so they can't leak.
 *
 * @param key    the item's id without "minecraft:" ("" = an empty slot)
 * @param model  the item_model a special item of ours carries ("" = the item's own)
 * @param wear   used-up durability, 0..254 of 255 (-1 = no bar)
 * @param colour leather dye or potion colour as 0xRRGGBB (-1 = none)
 */
public record LiveLook(String key, int count, String model, boolean glint, int wear, int colour) {
    public static final LiveLook EMPTY = new LiveLook("", 0, "", false, -1, -1);
    private static final int GLINT = 1, MODEL = 2, WEAR = 4, COLOUR = 8;

    public boolean empty() {
        return key.isEmpty();
    }

    /** The same thing whatever the amount and wear: what {@link ItemFlow} counts. */
    public String kind() {
        return key + "|" + model + "|" + colour + "|" + glint;
    }

    public LiveLook times(int n) {
        return new LiveLook(key, Math.max(1, Math.min(127, n)), model, glint, wear, colour);
    }

    public void write(DataOutput o) throws IOException {
        o.writeUTF(key);
        if (key.isEmpty()) return;
        o.writeByte(Math.max(1, Math.min(127, count)));
        o.writeByte((glint ? GLINT : 0) | (model.isEmpty() ? 0 : MODEL) | (wear < 0 ? 0 : WEAR) | (colour < 0 ? 0 : COLOUR));
        if (!model.isEmpty()) o.writeUTF(model);
        if (wear >= 0) o.writeByte(Math.min(254, wear));
        if (colour >= 0) o.writeInt(colour & 0xFFFFFF);
    }

    public static LiveLook read(DataInput in) throws IOException {
        String key = in.readUTF();
        if (key.isEmpty()) return EMPTY;
        int count = in.readUnsignedByte(), f = in.readUnsignedByte();
        String model = (f & MODEL) != 0 ? in.readUTF() : "";
        int wear = (f & WEAR) != 0 ? in.readUnsignedByte() : -1;
        int colour = (f & COLOUR) != 0 ? in.readInt() : -1;
        return new LiveLook(key, count, model, (f & GLINT) != 0, wear, colour);
    }
}

package fun.cuzzilla.smp.polish.core.brawl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PortraitsTest {
    @Test
    void onAPlateItIsThatPlatesFighter() {
        for (int z = -17; z >= -31; z -= 2)
            for (float yaw : new float[]{90, 0, -90, 180}) assertEquals(Arenas.fighterPlate(-7, z), Portraits.at(-6.5, z + 0.5, yaw), z + " " + yaw);
    }

    @Test
    void fromTheMiddleOfTheRoomItIsWhereTheyLook() {
        assertEquals(Fighter.ENDERMAN, Portraits.at(1.5, -23.6 - 0.5, 90));
        assertEquals(Fighter.SKELETON, Portraits.at(1.5, -23.5, 40), "to the south");
        assertEquals(Fighter.WITHER, Portraits.at(1.5, -23.5, 140), "to the north");
    }

    @Test
    void lookingAwayItIsTheNearestAndNeverNobody() {
        assertEquals(Fighter.ZOMBIE, Portraits.at(1.5, -18.5, -90));
        assertEquals(Fighter.WITHER, Portraits.at(1.5, -60, 0));
        assertEquals(Fighter.SKELETON, Portraits.at(1.5, 20, 180));
    }
}

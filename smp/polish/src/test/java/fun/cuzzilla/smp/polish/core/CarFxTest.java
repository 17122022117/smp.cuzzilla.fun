package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class CarFxTest {
    @Test
    void aHitIsHeardAtOnceThenAtMostOnceAWindowTheHardest() {
        CarFx f = new CarFx();
        assertEquals(0, CarFx.offer(f, 1.4, 0), "too soft to hear");
        assertEquals(6.0, CarFx.offer(f, 6.0, 50), "the first hit: at once");
        assertEquals(0, CarFx.offer(f, 4.0, 100), "grinding on: held");
        assertEquals(0, CarFx.offer(f, 9.0, 150));
        assertEquals(0, CarFx.offer(f, 5.0, 250));
        assertEquals(9.0, CarFx.offer(f, 0, 300), "the window is over: the hardest of it");
        assertEquals(0, CarFx.offer(f, 0, 600), "nothing pending: nothing sent");
        assertEquals(4.0, CarFx.offer(f, 4.0, 700));
    }

    @Test
    void aCarCarHitTheServerSentIsNotHeardAgainAsABlockHit() {
        CarFx f = new CarFx();
        CarFx.carHit(f, 1000);                                   // (server.tick, before the car's events)
        assertEquals(0, CarFx.offer(f, 7.0, 1000), "the same hit, through the car's impact");
        assertEquals(0, CarFx.offer(f, 0, 1200));
        assertEquals(0, CarFx.offer(f, 0, 1250), "folded into the car-car sound, not held for later");
        assertEquals(5.0, CarFx.offer(f, 5.0, 1300), "a wall after the window: heard");
    }

    @Test
    void aLongGrindSendsFourASecond() {
        CarFx f = new CarFx();
        int sent = 0;
        for (long t = 0; t < 1000; t += 50) if (CarFx.offer(f, 5.0, t) > 0) sent++;
        assertEquals(4, sent);
    }
}

package fun.cuzzilla.smp.ret;

import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * The redirect to the waiting room must not print Velocity's red "You were kicked from smp: ..." line (a restart and a
 * crash both did): the result keeps its server and carries exactly Component.empty(), the one value Velocity 4.3 treats
 * as "send nothing" (it compares by identity; null would bring the default line back).
 */
class QuietRedirectTest {
    private static RegisteredServer server() {
        return (RegisteredServer) Proxy.newProxyInstance(QuietRedirectTest.class.getClassLoader(),
                new Class<?>[]{RegisteredServer.class}, (p, m, a) -> switch (m.getName()) {
                    case "toString" -> "limbo";
                    case "hashCode" -> 1;
                    case "equals" -> p == a[0];
                    default -> throw new UnsupportedOperationException(m.getName());
                });
    }

    @Test
    void aRedirectKeepsItsServerAndSaysNothing() {
        RegisteredServer limbo = server();
        var quiet = SmpReturn.quietRedirect(KickedFromServerEvent.RedirectPlayer.create(limbo));
        var r = (KickedFromServerEvent.RedirectPlayer) quiet;
        assertSame(limbo, r.getServer());
        assertSame(Component.empty(), r.getMessageComponent(), "anything else and Velocity prints a line");
    }

    @Test
    void aRedirectWithVelocitysKickLineLosesIt() {
        RegisteredServer limbo = server();
        var loud = KickedFromServerEvent.RedirectPlayer.create(limbo, Component.text("You were kicked from smp: Server closed"));
        assertSame(Component.empty(), ((KickedFromServerEvent.RedirectPlayer) SmpReturn.quietRedirect(loud)).getMessageComponent());
    }

    @Test
    void otherResultsAreLeftAlone() {
        var disconnect = KickedFromServerEvent.DisconnectPlayer.create(Component.text("banned"));
        assertSame(disconnect, SmpReturn.quietRedirect(disconnect));
        var notify = KickedFromServerEvent.Notify.create(Component.text("x"));
        assertEquals(notify, SmpReturn.quietRedirect(notify));
    }
}

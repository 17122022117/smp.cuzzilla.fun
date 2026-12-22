package fun.cuzzilla.smp.cars.net;

/**
 * The driver's side while another driver pushes its car (docs/CARS-PLAN.md § Netcode, "Pushing a car whose driver has
 * no pedal down"): from {@code S_PUSHED} until {@code S_DRIVE} or {@code S_RELEASE}. The car is drawn from its
 * snapshots like any other; this only tells the server what the driver does with the wheel, and that a pedal, the
 * brake or the handbrake went down (the server then gives the car back with {@code S_DRIVE}).
 */
public final class Towed {
    public final int car;
    private int sent;
    private boolean any;
    private double sentAt = Double.NEGATIVE_INFINITY;

    public Towed(int car) {
        this.car = car;
    }

    /** Call every frame with the driver's input; returns a WHEEL message to send, or null. {@code now} in seconds. */
    public byte[] poll(double now, int input) {
        if (any && input == sent) {
            return null;
        }
        // a wheel being turned is told 20 times a second; a pedal at once
        if (any && CarInput.idle(input) && now - sentAt < Net.SEND_EVERY * Net.STEP - 1e-9) {
            return null;
        }
        any = true;
        sent = input;
        sentAt = now;
        return CarCodec.wheel(car, input);
    }
}

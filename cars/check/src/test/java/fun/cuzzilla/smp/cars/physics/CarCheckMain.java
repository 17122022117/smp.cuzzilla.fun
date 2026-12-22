package fun.cuzzilla.smp.cars.physics;

import fun.cuzzilla.smp.cars.check.CarCheck;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * The JVM's side of the browser determinism test: the checker's request lines on stdin ("golden i every", "spec id",
 * "drive spechex seed steps every", "pair spechexA spechexB seed steps every"), one answer line out for each. With
 * "realspec file id" it answers the exact bytes of the spec players drive, built from the private geometry file.
 */
public final class CarCheckMain {
    private CarCheckMain() {
    }

    public static void main(String[] args) throws Exception {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        String line;
        while ((line = in.readLine()) != null) {
            line = line.trim();
            String out;
            if (line.startsWith("realspec ")) {
                String[] p = line.split(" ");
                out = CarCheck.hex(real(p[1], p[2]));
            } else {
                out = CarCheck.answer(line);
            }
            System.out.println(out);
            System.out.flush();
        }
    }

    /** The playable spec of a car id from a geometry file (tools/cars_pack.py), as the server builds it. */
    @SuppressWarnings("unchecked")
    static byte[] real(String file, String id) throws Exception {
        Object json = Json.parse(java.nio.file.Files.readString(java.nio.file.Path.of(file)));
        java.util.Map<String, Object> cars = (java.util.Map<String, Object>) ((java.util.Map<String, Object>) json).get("cars");
        return CarGeometry.forCar(id, (java.util.Map<String, ?>) cars.get(id)).encode();
    }
}

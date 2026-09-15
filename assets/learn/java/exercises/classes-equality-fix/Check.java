import java.util.HashSet;
import java.util.Set;

public class Check {
    static String runtime(String s) {
        return new StringBuilder(s).toString();
    }

    public static void main(String[] args) {
        Harness.check("equal by value", () -> {
            Enchantment a = new Enchantment("sharpness", 5), b = new Enchantment(runtime("sharpness"), 5);
            Harness.expect("equals for the same name read at runtime", true, a.equals(b));
            Harness.expect("equals the other way round", true, b.equals(a));
        });
        Harness.check("different values", () -> {
            Enchantment a = new Enchantment("sharpness", 5);
            Harness.expect("equals with a different level", false, a.equals(new Enchantment("sharpness", 4)));
            Harness.expect("equals with a different name", false, a.equals(new Enchantment("smite", 5)));
            Harness.expect("equals(null)", false, a.equals(null));
        });
        Harness.check("hash codes agree", () -> {
            Enchantment a = new Enchantment("looting", 3), b = new Enchantment(runtime("looting"), 3);
            Harness.expect("a.hashCode() == b.hashCode()", true, a.hashCode() == b.hashCode());
            Set<Enchantment> set = new HashSet<>();
            set.add(a);
            set.add(b);
            Harness.expect("size of a set with two equal enchantments", 1, set.size());
        });
        Harness.finish();
    }
}

public class Check {
    public static void main(String[] args) {
        Harness.check("put and get", () -> {
            TypedRegistry r = new TypedRegistry();
            r.put(String.class, "nil");
            r.put(Integer.class, 7);
            String s = r.get(String.class);
            Integer n = r.get(Integer.class);
            Harness.expect("get(String.class)", "nil", s);
            Harness.expect("get(Integer.class)", 7, n);
        });
        Harness.check("separate types", () -> {
            TypedRegistry r = new TypedRegistry();
            r.put(Double.class, 1.5);
            Harness.expect("has(Double.class)", true, r.has(Double.class));
            Harness.expect("has(Float.class)", false, r.has(Float.class));
        });
        Harness.check("missing types", () -> {
            TypedRegistry r = new TypedRegistry();
            Harness.expect("get(Long.class) with nothing stored", null, r.get(Long.class));
            Harness.expect("getOrDefault(Long.class, 5L)", 5L, r.getOrDefault(Long.class, 5L));
        });
        Harness.check("replacing", () -> {
            TypedRegistry r = new TypedRegistry();
            r.put(String.class, "a");
            r.put(String.class, "b");
            Harness.expect("get(String.class) after putting twice", "b", r.get(String.class));
            Harness.expect("getOrDefault(String.class, \"z\")", "b", r.getOrDefault(String.class, "z"));
        });
        Harness.finish();
    }
}

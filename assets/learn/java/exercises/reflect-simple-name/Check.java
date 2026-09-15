public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("short class names", () -> {
            Harness.expect("typeName(\"hi\")", "String", Main.typeName("hi"));
            Harness.expect("typeName(new ArrayList<>())", "ArrayList", Main.typeName(new java.util.ArrayList<>()));
            Harness.expect("typeName(42)", "Integer", Main.typeName(42));
        });
        Harness.finish();
    }
}

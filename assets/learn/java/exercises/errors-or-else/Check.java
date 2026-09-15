public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("name or unknown", () -> {
            Harness.expect("nameOrUnknown(Optional.of(\"Steve\"))", "Steve", Main.nameOrUnknown(java.util.Optional.of("Steve")));
            Harness.expect("nameOrUnknown(Optional.empty())", "unknown", Main.nameOrUnknown(java.util.Optional.empty()));
        });
        Harness.check("length or zero", () -> {
            Harness.expect("lengthOrZero(Optional.of(\"abc\"))", 3, Main.lengthOrZero(java.util.Optional.of("abc")));
            Harness.expect("lengthOrZero(Optional.empty())", 0, Main.lengthOrZero(java.util.Optional.empty()));
        });
        Harness.finish();
    }
}

public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("counts non-blank lines", () -> {
            java.nio.file.Path file = java.nio.file.Files.createTempFile("lines", ".txt");
            try {
                java.nio.file.Files.writeString(file, "aura = on\n\n   \nrange = 4.2\n");
                Harness.expect("countNonBlank(a file with 2 real lines)", 2, Main.countNonBlank(file));
            } finally {
                java.nio.file.Files.deleteIfExists(file);
            }
        });
        Harness.finish();
    }
}
